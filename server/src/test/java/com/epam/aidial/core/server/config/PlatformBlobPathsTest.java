package com.epam.aidial.core.server.config;

import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
public class PlatformBlobPathsTest {

    private static final ResourceTypes SCHEMA = ResourceTypes.APP_TYPE_SCHEMA;
    private static final ResourceTypes CATALOG = ResourceTypes.CATALOG_SCHEMA;

    @Mock
    private ResourceService resourceService;

    private final AtomicInteger listings = new AtomicInteger();
    private final AtomicInteger reads = new AtomicInteger();
    private final Map<ResourceTypes, String> schemaIdOfType = Map.of(SCHEMA, "https://dial.example/app", CATALOG, "https://dial.example/catalog");
    private volatile CountDownLatch holdListing = new CountDownLatch(0);
    private final AtomicInteger failingListings = new AtomicInteger();

    @BeforeEach
    void setUp() {
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            listings.incrementAndGet();
            holdListing.await(10, TimeUnit.SECONDS);
            if (failingListings.getAndDecrement() > 0) {
                throw new IllegalStateException("the storage is down");
            }
            ResourceDescriptor folder = invocation.getArgument(0);
            return new ResourceFolderMetadata(folder, List.<MetadataBase>of(blobOf(folder)), null);
        });
        lenient().when(resourceService.getResource(any(ResourceDescriptor.class))).thenAnswer(invocation -> {
            reads.incrementAndGet();
            ResourceDescriptor blob = invocation.getArgument(0);
            return "{\"$id\":\"" + schemaIdOfType.get((ResourceTypes) blob.getType()) + "\"}";
        });
        PlatformBlobPathsTestSupport.givenListedBlobsExist(resourceService);
    }

    private static MetadataBase blobOf(ResourceDescriptor folder) {
        return new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(
                (ResourceTypes) folder.getType(), ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "blob"));
    }

    private void listBlobsOf(ResourceTypes type, String... blobPaths) {
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            listings.incrementAndGet();
            ResourceDescriptor folder = invocation.getArgument(0);
            List<MetadataBase> items = new ArrayList<>();
            for (String blobPath : blobPaths) {
                items.add(new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(
                        type, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, blobPath)));
            }
            return new ResourceFolderMetadata(folder, items, null);
        });
    }

    @Test
    public void testTypeIsScannedOnce() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);

        Map<String, List<String>> first = paths.listBlobPaths(SCHEMA);
        Map<String, List<String>> second = paths.listBlobPaths(SCHEMA);

        assertEquals(Map.of("https://dial.example/app", List.of("blob")), first);
        assertSame(first, second);
        assertEquals(1, listings.get());
        assertEquals(1, reads.get());
    }

    @Test
    public void testEachSchemaTypeKeepsItsOwnScan() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);

        Map<String, List<String>> application = paths.listBlobPaths(SCHEMA);
        Map<String, List<String>> catalog = paths.listBlobPaths(CATALOG);
        paths.listBlobPaths(SCHEMA);
        paths.listBlobPaths(CATALOG);

        assertEquals(Map.of("https://dial.example/app", List.of("blob")), application);
        assertEquals(Map.of("https://dial.example/catalog", List.of("blob")), catalog);
        assertEquals(2, listings.get(), "one listing for each type");
    }

    @Test
    public void testReadersThatNeedTheSameScanWaitForOneOfThem() throws Exception {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        holdListing = new CountDownLatch(1);
        int readers = 8;
        ExecutorService executor = Executors.newFixedThreadPool(readers);
        try {
            List<Future<Map<String, List<String>>>> results = new ArrayList<>();
            for (int i = 0; i < readers; i++) {
                results.add(executor.submit(() -> paths.listBlobPaths(SCHEMA)));
            }
            while (listings.get() == 0) {
                Thread.sleep(5);
            }
            Thread.sleep(100);
            holdListing.countDown();

            Map<String, List<String>> first = results.get(0).get(10, TimeUnit.SECONDS);
            for (Future<Map<String, List<String>>> result : results) {
                assertSame(first, result.get(10, TimeUnit.SECONDS));
            }
        } finally {
            holdListing.countDown();
            executor.shutdownNow();
        }

        assertEquals(1, listings.get(), "one scan for all the readers that were waiting");
    }

    @Test
    public void testFailureOfTheScanIsPassedOnAsItIsAndIsNotKept() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        failingListings.set(1);

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> paths.listBlobPaths(SCHEMA));

        assertEquals("the storage is down", failure.getMessage());
        assertEquals(Map.of("https://dial.example/app", List.of("blob")), paths.listBlobPaths(SCHEMA), "the next reader scans again");
        assertEquals(2, listings.get());
    }

    @Test
    public void testDeploymentTypeIsIndexedByShortNameWhateverFolderItLiesInAndItsBodyIsNotRead() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        listBlobsOf(ResourceTypes.MODEL, "top", "team/m", "team/sub/m");

        Map<String, List<String>> blobPaths = paths.listBlobPaths(ResourceTypes.MODEL);

        assertEquals(List.of("top"), blobPaths.get("top"));
        assertEquals(List.of("team/m", "team/sub/m"), blobPaths.get("m"), "two blobs of one short name are both kept");
        assertEquals(0, reads.get(), "only a schema is read, for its id");
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"ROUTER", "ALIAS"})
    public void testRouterAndAliasAreIndexedByShortNameWhateverFolderTheyLieIn(ResourceTypes type) {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        listBlobsOf(type, "top", "team/r");

        Map<String, List<String>> blobPaths = paths.listBlobPaths(type);

        assertEquals(List.of("top"), blobPaths.get("top"));
        assertEquals(List.of("team/r"), blobPaths.get("r"));
        assertEquals(0, reads.get(), "only a schema is read, for its id");
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"ROUTER", "ALIAS"})
    public void testPublicationThatChangesRoutersOrAliasesScansThemOnceAndPassesOnTheOtherTypes(ResourceTypes type) {
        PlatformBlobPaths before = PlatformBlobPaths.createSeeded(resourceService, Map.of(
                ResourceTypes.MODEL, Map.of("m", List.of("m")),
                type, Map.of("r", List.of("r"))));
        listBlobsOf(type, "r", "s");

        PlatformBlobPaths after = before.deriveForPublication(Set.of(type));

        assertSame(before.listBlobPaths(ResourceTypes.MODEL), after.listBlobPaths(ResourceTypes.MODEL), "the paths of the Models are passed on");
        assertEquals(0, listings.get());
        assertEquals(Set.of("r", "s"), after.listBlobPaths(type).keySet(), "the changed type is scanned for the new state");
        assertEquals(1, listings.get());
        assertEquals(Map.of("r", List.of("r")), before.listBlobPaths(type), "the older state keeps what it saw");
    }

    @Test
    public void testDeploymentBlobThatIsListedButWhoseResourceIsGoneIsNotIndexed() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        listBlobsOf(ResourceTypes.MODEL, "kept", "team/gone");
        onlyExist("kept");

        Map<String, List<String>> blobPaths = paths.listBlobPaths(ResourceTypes.MODEL);

        assertEquals(Map.of("kept", List.of("kept")), blobPaths, "a rebuild does not see the blob of a deleted resource either");
        assertEquals(0, reads.get(), "existence is asked for without reading the bodies");
    }

    @Test
    public void testExistingBlobsAreMatchedByPathNotByPositionInTheAnswer() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        listBlobsOf(ResourceTypes.MODEL, "x", "y", "team/z");
        onlyExist("team/z", "x"); // the answer is not in the order of the listing

        assertEquals(Map.of("x", List.of("x"), "z", List.of("team/z")), paths.listBlobPaths(ResourceTypes.MODEL));
    }

    @Test
    public void testExistenceIsAskedForEachPageOfTheListing() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "");
        MetadataBase first = new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "a"));
        MetadataBase second = new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "b"));
        lenient().when(resourceService.getFolderMetadata(any(), isNull(), anyInt(), eq(true)))
                .thenReturn(new ResourceFolderMetadata(folder, List.of(first), "next"));
        lenient().when(resourceService.getFolderMetadata(any(), eq("next"), anyInt(), eq(true)))
                .thenReturn(new ResourceFolderMetadata(folder, List.of(second), null));
        onlyExist("b");

        assertEquals(Map.of("b", List.of("b")), paths.listBlobPaths(ResourceTypes.MODEL));
        verify(resourceService, times(2)).loadMetadata(any());
    }

    @Test
    public void testSchemaIsNotAskedAboutExistenceAndDeletedOneGivesNoId() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);
        lenient().when(resourceService.getResource(any(ResourceDescriptor.class))).thenReturn(null); // the body of a deleted resource

        assertEquals(Map.of(), paths.listBlobPaths(SCHEMA));
        verify(resourceService, never()).loadMetadata(any());
    }

    /** Makes {@code loadMetadata} answer with these blobs only, whatever it is asked about, in the order given. */
    private void onlyExist(String... blobPaths) {
        lenient().when(resourceService.loadMetadata(any())).thenAnswer(invocation -> {
            List<ResourceItemMetadata> asked = invocation.getArgument(0);
            List<ResourceItemMetadata> existing = new ArrayList<>();
            for (String blobPath : blobPaths) {
                asked.stream().filter(item -> blobPathOf(item).equals(blobPath)).forEach(existing::add);
            }
            return existing;
        });
    }

    private static String blobPathOf(ResourceItemMetadata item) {
        return item.getParentPath() == null ? item.getName() : item.getParentPath() + "/" + item.getName();
    }

    @Test
    public void testTypeThatIsNotIndexedIsRefusedInsteadOfAnsweredWithNoBlob() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);

        assertThrows(IllegalArgumentException.class, () -> paths.listBlobPaths(ResourceTypes.ROLE));
        assertEquals(0, listings.get());
    }

    @Test
    public void testSeededPathsAreAnsweredWithoutScanning() {
        PlatformBlobPaths paths = PlatformBlobPaths.createSeeded(resourceService, Map.of(ResourceTypes.MODEL, Map.of("m", List.of("team/m"))));

        assertEquals(Map.of("m", List.of("team/m")), paths.listBlobPaths(ResourceTypes.MODEL));
        assertEquals(Map.of(), paths.listBlobPaths(SCHEMA), "a type that the rebuild saw nothing of has no blob, and is not scanned");
        assertEquals(0, listings.get());
        assertEquals(0, reads.get());
    }

    @Test
    public void testEmptyPathsKnowNoBlobAndScanNothing() {
        PlatformBlobPaths paths = PlatformBlobPaths.createEmpty(resourceService);

        for (ResourceTypes type : List.of(ResourceTypes.MODEL, ResourceTypes.APPLICATION, ResourceTypes.INTERCEPTOR, ResourceTypes.TOOL_SET,
                SCHEMA, CATALOG)) {
            assertEquals(Map.of(), paths.listBlobPaths(type));
        }
        assertEquals(0, listings.get());
    }

    @Test
    public void testWithoutSharesThePathsOfUnchangedTypesAndScansTheChangedOnes() {
        PlatformBlobPaths before = PlatformBlobPaths.createSeeded(resourceService, Map.of(
                SCHEMA, Map.of("https://dial.example/app", List.of("blob")),
                ResourceTypes.MODEL, Map.of("m", List.of("m"))));
        listBlobsOf(ResourceTypes.MODEL, "m", "n");

        PlatformBlobPaths after = before.deriveForPublication(Set.of(ResourceTypes.MODEL));

        assertSame(before.listBlobPaths(SCHEMA), after.listBlobPaths(SCHEMA), "the paths of the schemas are passed on");
        assertEquals(0, listings.get());
        assertEquals(Set.of("m", "n"), after.listBlobPaths(ResourceTypes.MODEL).keySet(), "the changed type is scanned for the new state");
        assertEquals(1, listings.get());
        assertEquals(Map.of("m", List.of("m")), before.listBlobPaths(ResourceTypes.MODEL), "the older state keeps what it saw");
    }

    @Test
    public void testPathsDoNotHoldTheStatesThatTheyWereDerivedFrom() throws Exception {
        assumeTrue(isExplicitGarbageCollectionEffective(), "System.gc() does not collect here");
        List<WeakReference<PlatformBlobPaths>> earlier = new ArrayList<>();
        PlatformBlobPaths latest = deriveChainOfThree(earlier);

        collectUntilCleared(earlier);

        for (WeakReference<PlatformBlobPaths> reference : earlier) {
            assertNull(reference.get(), "a state that nothing holds is collected, though a later one was derived from it");
        }
        Reference.reachabilityFence(latest);
    }

    /** Whether a collection that is asked for happens at all: with {@code -XX:+DisableExplicitGC} a test that waits for it would only time out. */
    private static boolean isExplicitGarbageCollectionEffective() throws InterruptedException {
        WeakReference<Object> canary = new WeakReference<>(new Object());
        collectUntilCleared(List.of(canary));
        return canary.get() == null;
    }

    private static void collectUntilCleared(List<? extends WeakReference<?>> references) throws InterruptedException {
        for (int i = 0; i < 50 && references.stream().anyMatch(reference -> reference.get() != null); i++) {
            System.gc();
            Thread.sleep(50);
        }
    }

    /** Returns only the last of three states, so that the first two are reachable from it or from nowhere. */
    private PlatformBlobPaths deriveChainOfThree(List<WeakReference<PlatformBlobPaths>> earlier) {
        PlatformBlobPaths first = PlatformBlobPaths.createSeeded(resourceService, Map.of());
        PlatformBlobPaths second = first.deriveForPublication(Set.of(ResourceTypes.MODEL));
        PlatformBlobPaths third = second.deriveForPublication(Set.of(ResourceTypes.APPLICATION));
        earlier.add(new WeakReference<>(first));
        earlier.add(new WeakReference<>(second));
        return third;
    }
}
