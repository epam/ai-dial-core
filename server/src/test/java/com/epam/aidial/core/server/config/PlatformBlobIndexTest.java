package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.ref.Reference;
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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
public class PlatformBlobIndexTest {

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
    }

    private static MetadataBase blobOf(ResourceDescriptor folder) {
        return new ResourceItemMetadata(ResourceDescriptorFactory.fromDecoded(
                (ResourceTypes) folder.getType(), ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "blob"));
    }

    @Test
    public void testSameConfigIsScannedOnce() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config merged = new Config();

        Map<String, List<String>> first = index.listBlobPaths(SCHEMA, merged);
        Map<String, List<String>> second = index.listBlobPaths(SCHEMA, merged);

        assertEquals(Map.of("https://dial.example/app", List.of("blob")), first);
        assertSame(first, second);
        assertEquals(1, listings.get());
        assertEquals(1, reads.get());
    }

    @Test
    public void testEachSchemaTypeKeepsItsOwnScan() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config merged = new Config();

        Map<String, List<String>> application = index.listBlobPaths(SCHEMA, merged);
        Map<String, List<String>> catalog = index.listBlobPaths(CATALOG, merged);
        index.listBlobPaths(SCHEMA, merged);
        index.listBlobPaths(CATALOG, merged);

        assertEquals(Map.of("https://dial.example/app", List.of("blob")), application);
        assertEquals(Map.of("https://dial.example/catalog", List.of("blob")), catalog);
        assertEquals(2, listings.get(), "one listing for each type");
    }

    @Test
    public void testWalksThatNeedTheSameScanWaitForOneOfThem() throws Exception {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config merged = new Config();
        holdListing = new CountDownLatch(1);
        int walks = 8;
        ExecutorService executor = Executors.newFixedThreadPool(walks);
        try {
            List<Future<Map<String, List<String>>>> results = new ArrayList<>();
            for (int i = 0; i < walks; i++) {
                results.add(executor.submit(() -> index.listBlobPaths(SCHEMA, merged)));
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

        assertEquals(1, listings.get(), "one scan for all the walks that were waiting");
    }

    @Test
    public void testWalksOfTwoPublicationsKeepTheirOwnScanAndDoNotReplaceEachOther() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config older = new Config();
        Config newer = new Config();

        index.listBlobPaths(SCHEMA, newer);
        index.listBlobPaths(SCHEMA, older);
        index.listBlobPaths(SCHEMA, newer);
        index.listBlobPaths(SCHEMA, older);

        assertEquals(2, listings.get(), "a walk that holds the older Config does not push out the scan of the newer one");
        assertEquals(2, index.countKeptIndexes());
        Reference.reachabilityFence(older);
        Reference.reachabilityFence(newer);
    }

    @Test
    public void testScanOfConfigThatNothingHoldsIsDropped() throws Exception {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config kept = new Config();
        index.listBlobPaths(SCHEMA, kept);
        scanForConfigOfEndedWalk(index);

        for (int i = 0; i < 50 && index.countKeptIndexes() > 1; i++) {
            System.gc();
            Thread.sleep(50);
        }

        assertEquals(1, index.countKeptIndexes(), "only the scan of the Config that is still held is kept");
        Reference.reachabilityFence(kept);
    }

    private void scanForConfigOfEndedWalk(PlatformBlobIndex index) {
        index.listBlobPaths(SCHEMA, new Config());
    }

    @Test
    public void testFailureOfTheScanIsPassedOnAsItIsAndIsNotKept() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config merged = new Config();
        failingListings.set(1);

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> index.listBlobPaths(SCHEMA, merged));

        assertEquals("the storage is down", failure.getMessage());
        assertEquals(Map.of("https://dial.example/app", List.of("blob")), index.listBlobPaths(SCHEMA, merged), "the next walk scans again");
        assertEquals(2, listings.get());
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
    public void testDeploymentTypeIsIndexedByShortNameWhateverFolderItLiesInAndItsBodyIsNotRead() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        listBlobsOf(ResourceTypes.MODEL, "top", "team/m", "team/sub/m");

        Map<String, List<String>> blobPaths = index.listBlobPaths(ResourceTypes.MODEL, new Config());

        assertEquals(List.of("top"), blobPaths.get("top"));
        assertEquals(List.of("team/m", "team/sub/m"), blobPaths.get("m"), "two blobs of one short name are both kept");
        assertEquals(0, reads.get(), "only a schema is read, for its id");
    }

    @Test
    public void testSeededIndexIsAnsweredWithoutScanning() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config merged = new Config();

        index.seed(merged, ResourceTypes.MODEL, Map.of("m", List.of("team/m")));

        assertEquals(Map.of("m", List.of("team/m")), index.listBlobPaths(ResourceTypes.MODEL, merged));
        assertEquals(0, listings.get());
        assertEquals(0, reads.get());
    }

    @Test
    public void testIndexesOfTypesThatPublicationDidNotChangeAreCarriedForward() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config previous = new Config();
        Config next = new Config();
        index.seed(previous, SCHEMA, Map.of("https://dial.example/app", List.of("blob")));
        index.seed(previous, ResourceTypes.MODEL, Map.of("m", List.of("m")));
        listBlobsOf(ResourceTypes.MODEL, "m", "n");

        index.carryForward(previous, next, Set.of(ResourceTypes.MODEL));

        assertEquals(Map.of("https://dial.example/app", List.of("blob")), index.listBlobPaths(SCHEMA, next));
        assertEquals(0, listings.get(), "the index of the schemas is passed on");
        assertEquals(Set.of("m", "n"), index.listBlobPaths(ResourceTypes.MODEL, next).keySet(), "the changed type is scanned again");
        assertEquals(1, listings.get());
        assertEquals(Map.of("m", List.of("m")), index.listBlobPaths(ResourceTypes.MODEL, previous), "the older Config keeps its own index");
    }

    @Test
    public void testNothingIsCarriedForwardFromConfigThatWasNeverIndexed() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        Config next = new Config();

        index.carryForward(new Config(), next, Set.of());
        index.listBlobPaths(SCHEMA, next);

        assertEquals(1, listings.get(), "there was nothing to pass on, so the reader scans");
    }

    @Test
    public void testTypeThatIsNeverStoredInPlatformBucketIsAnEmptyIndexWithoutScanning() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);

        assertEquals(Map.of(), index.listBlobPaths(ResourceTypes.FILE, new Config()));
        assertEquals(0, listings.get());
    }

    @Test
    public void testFolderThatDoesNotExistIsAnEmptyIndex() {
        PlatformBlobIndex index = new PlatformBlobIndex(resourceService);
        lenient().doReturn(null).when(resourceService).getFolderMetadata(any(), any(), anyInt(), eq(true));

        assertEquals(Map.of(), index.listBlobPaths(ResourceTypes.MODEL, new Config()));
    }
}
