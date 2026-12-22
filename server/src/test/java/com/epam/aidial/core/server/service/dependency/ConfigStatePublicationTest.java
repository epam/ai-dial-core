package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.GlobalSettings;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.config.EntityChange;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobPaths;
import com.epam.aidial.core.server.config.PlatformBlobPathsTestSupport;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * What a {@link MergedConfigStore} publishes in its {@link ConfigState}: a full rebuild hands over the platform blobs that it has just read, a
 * write of one entity passes on the paths of the other types and leaves its own to be scanned, a publication of settings keeps the skipped
 * entities, and the three parts of a state are always of one publication.
 */
public class ConfigStatePublicationTest extends MergedConfigStoreTestSupport {

    private static final String SCHEMA_ID = "https://dial.example/schemas/quickapps";
    private static final String MODEL_WITH_MISSING_INTERCEPTOR = "{\"type\":\"chat\",\"endpoint\":\"" + BLOB_ENDPOINT
            + "\",\"interceptors\":[\"missing\"]}";

    private void verifyNoScan() {
        verify(resourceService, never()).getFolderMetadata(any(), any(), anyInt(), anyBoolean());
    }

    private static PlatformBlobPaths pathsOf(MergedConfigStore store) {
        return store.getState().platformBlobPaths();
    }

    @Test
    public void testRebuildSeedsThePathsOfEveryIndexedTypeSoThatNothingIsScanned() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "team/m", modelBody(BLOB_ENDPOINT)),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "arbitrary", "{\"$id\":\"" + SCHEMA_ID + "\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobPaths paths = pathsOf(store);

        assertEquals(Map.of("m", List.of("team/m")), paths.listBlobPaths(ResourceTypes.MODEL));
        assertEquals(Map.of(SCHEMA_ID, List.of("arbitrary")), paths.listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA));
        assertEquals(Map.of(), paths.listBlobPaths(ResourceTypes.TOOL_SET), "a type without blobs has no paths, and is not scanned");
        verifyNoScan();
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"ROUTER", "ALIAS"})
    public void testRebuildSeedsThePathsOfRoutersAndAliases(ResourceTypes type) {
        fileConfigIs(new Config());
        stubBlobs(blob(type, "team/r", bodyOf(type)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        assertEquals(Map.of("r", List.of("team/r")), pathsOf(store).listBlobPaths(type));
        verifyNoScan();
    }

    @Test
    public void testBlobThatDoesNotParseIsStillModelOfPlatformButNotSchemaWithId() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "broken", "{ this is not json "),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "broken-schema", "{ this is not json "));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobPaths paths = pathsOf(store);

        assertEquals(Map.of("broken", List.of("broken")), paths.listBlobPaths(ResourceTypes.MODEL));
        assertEquals(Map.of(), paths.listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA));
    }

    @Test
    public void testWriteOfOneEntityPassesOnThePathsOfOtherTypesAndRescansOnlyItsOwnType() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "s", "{\"$id\":\"" + SCHEMA_ID + "\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        ConfigState before = store.getState();
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            List<MetadataBase> items = List.of(new ResourceItemMetadata(platformDescriptor(ResourceTypes.MODEL, "m")),
                    new ResourceItemMetadata(platformDescriptor(ResourceTypes.MODEL, "n")));
            return new ResourceFolderMetadata(folder, items, null);
        });

        store.applyEntityWrite(ResourceTypes.MODEL, "n", model(BLOB_ENDPOINT));
        ConfigState after = store.getState();

        assertNotSame(before, after);
        assertEquals(Map.of(SCHEMA_ID, List.of("s")), after.platformBlobPaths().listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA),
                "the schemas were not touched");
        verifyNoScan();
        assertEquals(List.of("n"), after.platformBlobPaths().listBlobPaths(ResourceTypes.MODEL).get("n"),
                "the models are scanned for the new state");
        verify(resourceService, times(1)).getFolderMetadata(any(), any(), anyInt(), eq(true));
        assertEquals(Map.of("m", List.of("m")), before.platformBlobPaths().listBlobPaths(ResourceTypes.MODEL),
                "the older state keeps what it saw");
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"ROUTER", "ALIAS"})
    public void testWriteOfRouterOrAliasPassesOnThePathsOfOtherTypesAndRescansOnlyItsType(ResourceTypes type) {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)), blob(type, "r", bodyOf(type)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        ConfigState before = store.getState();
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            List<MetadataBase> items = List.of(new ResourceItemMetadata(platformDescriptor(type, "r")),
                    new ResourceItemMetadata(platformDescriptor(type, "s")));
            return new ResourceFolderMetadata(folder, items, null);
        });

        store.applyEntityWrite(type, "s", entityOf(type));
        ConfigState after = store.getState();

        assertEquals(Map.of("m", List.of("m")), after.platformBlobPaths().listBlobPaths(ResourceTypes.MODEL), "the models were not touched");
        verifyNoScan();
        assertEquals(List.of("s"), after.platformBlobPaths().listBlobPaths(type).get("s"), "the routers are scanned for the new state");
        verify(resourceService, times(1)).getFolderMetadata(any(), any(), anyInt(), eq(true));
        assertEquals(Map.of("r", List.of("r")), before.platformBlobPaths().listBlobPaths(type), "the older state keeps what it saw");
    }

    @ParameterizedTest
    @EnumSource(value = ResourceTypes.class, names = {"ROUTER", "ALIAS"})
    public void testDeleteOfRouterOrAliasRescansOnlyItsType(ResourceTypes type) {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)), blob(type, "r", bodyOf(type)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation ->
                new ResourceFolderMetadata(invocation.getArgument(0), List.<MetadataBase>of(), null));

        store.applyEntityDelete(type, "r");
        PlatformBlobPaths paths = pathsOf(store);

        assertEquals(Map.of("m", List.of("m")), paths.listBlobPaths(ResourceTypes.MODEL), "the models were not touched");
        verifyNoScan();
        assertEquals(Map.of(), paths.listBlobPaths(type), "the deleted Router is no longer indexed");
        verify(resourceService, times(1)).getFolderMetadata(any(), any(), anyInt(), eq(true));
    }

    @Test
    public void testDeleteOfEntityOfTypeThatIsNotIndexedKeepsThePaths() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);

        store.applyEntityDelete(ResourceTypes.ROLE, "nobody");

        assertEquals(Map.of("m", List.of("m")), pathsOf(store).listBlobPaths(ResourceTypes.MODEL));
        verifyNoScan();
    }

    @Test
    public void testPublicationOfSettingsKeepsTheSkippedEntitiesAndThePaths() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", MODEL_WITH_MISSING_INTERCEPTOR));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        ConfigState rebuilt = store.getState();
        assertTrue(rebuilt.invalidEntities().get(ResourceTypes.MODEL).containsKey("models/platform/m"), "precondition: the model is skipped");

        store.applySettingsWrite(new GlobalSettings());
        ConfigState written = store.getState();
        store.applySettingsDelete();
        ConfigState deleted = store.getState();

        for (ConfigState state : List.of(written, deleted)) {
            assertNotSame(rebuilt, state, "the configuration of the publication is the new one");
            assertSame(rebuilt.invalidEntities(), state.invalidEntities(), "a publication of settings does not touch the skipped entities");
            assertEquals(Map.of("m", List.of("m")), state.platformBlobPaths().listBlobPaths(ResourceTypes.MODEL));
        }
        assertTrue(store.getInvalidEntities().get(ResourceTypes.MODEL).containsKey("models/platform/m"));
    }


    @Test
    public void testEveryTypeThatTheWalkExaminesIsIndexed() {
        PlatformBlobPaths paths = PlatformBlobPathsTestSupport.createScanning(resourceService);

        for (ResourceTypes type : DependencyTypePolicy.listExaminedTypes()) {
            paths.listBlobPaths(type);
        }

        // a type that is not indexed answers "no blob" without a scan, which would let a name of such a type resolve to nothing, silently
        verify(resourceService, times(DependencyTypePolicy.listExaminedTypes().size())).getFolderMetadata(any(), any(), anyInt(), eq(true));
    }

    /** Scenario: Configuration publication in progress. The publication lock of the store is the one that every publication holds. */
    @Test
    public void testSnapshotDoesNotWaitForPublicationThatHoldsTheLock() throws Exception {
        fileConfigIs(new Config());
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread publication = new Thread(() -> {
            mutationLock.lock();
            try {
                held.countDown();
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                mutationLock.unlock();
            }
        });
        publication.start();
        try {
            assertTrue(held.await(10, TimeUnit.SECONDS));

            ConfigState snapshot = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> store.getState());

            assertNotNull(snapshot.config());
        } finally {
            release.countDown();
            publication.join(10_000);
        }
    }

    /**
     * Scenario: One publication. Every round publishes, in one batch, a valid Model and a Model that is skipped, so that both the configuration
     * and the skipped entities change together: a reader that took the configuration of one publication and the skipped entities of another
     * would count a different number of the two.
     */
    @Test
    public void testSnapshotNeverPairsConfigurationOfOnePublicationWithSkippedEntitiesOfAnother() throws Exception {
        fileConfigIs(new Config());
        stubBlobs();
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        int rounds = 300;
        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicInteger torn = new AtomicInteger();
        AtomicInteger observed = new AtomicInteger();
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                while (writing.get()) {
                    ConfigState snapshot = store.getState();
                    long valid = snapshot.config().getModels().keySet().stream().filter(name -> name.startsWith("valid")).count();
                    long skipped = snapshot.invalidEntities().getOrDefault(ResourceTypes.MODEL, Map.of()).size();
                    observed.incrementAndGet();
                    if (valid != skipped) {
                        torn.incrementAndGet();
                    }
                }
            } catch (Throwable failure) {
                readerFailure.set(failure); // a thread that dies on its own would leave the test green with fewer observations
            }
        });
        reader.start();
        try {
            for (int round = 1; round <= rounds; round++) {
                Model skipped = model(BLOB_ENDPOINT);
                skipped.setInterceptors(List.of("missing"));
                store.applyBatch(List.of(new EntityChange(ResourceTypes.MODEL, "valid" + round, model(BLOB_ENDPOINT)),
                        new EntityChange(ResourceTypes.MODEL, "skipped" + round, skipped)));
            }
        } finally {
            writing.set(false);
            reader.join(30_000);
        }

        assertFalse(reader.isAlive(), "the reader stopped once the writer was done");
        assertNull(readerFailure.get(), () -> "the reader failed: " + readerFailure.get());
        ConfigState last = store.getState();
        assertEquals(rounds, last.config().getModels().keySet().stream().filter(name -> name.startsWith("valid")).count(),
                "precondition: every valid Model is effective");
        assertEquals(rounds, last.invalidEntities().get(ResourceTypes.MODEL).size(), "precondition: every skipped Model is recorded");
        assertTrue(observed.get() > 0, "the reader read while the writer wrote");
        assertEquals(0, torn.get(), "a snapshot paired the configuration and the skipped entities of two publications");
    }

    @Test
    public void testStateBeforeTheFirstRebuildHasNoConfigurationAndKnowsNoBlob() {
        MergedConfigStore store = newUninitializedStore(MergedConfigStore.MODE_SKIP);

        ConfigState state = store.getState();

        assertNotNull(state);
        assertNull(state.config());
        assertNull(state.fileConfig());
        assertNull(store.get());
        assertEquals(Map.of(), state.invalidEntities());
        assertEquals(Map.of(), state.platformBlobPaths().listBlobPaths(ResourceTypes.MODEL));
        verifyNoScan();
    }

    @Test
    public void testSnapshotHoldsTheFileConfigurationThatTheMergedOneWasBuiltFromNotTheLiveOne() {
        Config before = fileConfig(model(FILE_ENDPOINT), "m");
        Config reloaded = fileConfig(model("http://reloaded.example/v1"), "m");
        fileConfigIs(before);
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        assertSame(before, store.getState().fileConfig(), "the rebuild has merged this file configuration");

        fileConfigIs(reloaded); // the file store has reloaded and the debounced rebuild has not run yet

        ConfigState beforeRebuild = store.getState();
        assertSame(before, beforeRebuild.fileConfig(), "the file configuration still pairs with the merged one that came from it");
        assertEquals(FILE_ENDPOINT, beforeRebuild.config().getModels().get("m").getEndpoint());
        assertSame(reloaded, store.getFileSourcedConfig(), "the inspection of the file configuration stays live");

        store.rebuildNow();

        ConfigState afterRebuild = store.getState();
        assertSame(reloaded, afterRebuild.fileConfig());
        assertEquals("http://reloaded.example/v1", afterRebuild.config().getModels().get("m").getEndpoint());
    }

    @Test
    public void testEveryPublicationExceptFullRebuildPassesOnTheFileOfTheLastRebuild() {
        Config file = fileConfig(model(FILE_ENDPOINT), "m");
        fileConfigIs(file);
        stubBlobs(blob(ResourceTypes.MODEL, "n", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        fileConfigIs(fileConfig(model("http://reloaded.example/v1"), "m")); // a reload that no rebuild has followed

        store.applyEntityWrite(ResourceTypes.MODEL, "n", model(BLOB_ENDPOINT));
        assertSame(file, store.getState().fileConfig(), "a write of one entity");

        store.applyBatch(List.of(new EntityChange(ResourceTypes.MODEL, "o", model(BLOB_ENDPOINT))));
        assertSame(file, store.getState().fileConfig(), "a batch");

        store.applySettingsWrite(new GlobalSettings());
        assertSame(file, store.getState().fileConfig(), "a write of the settings");

        store.applySettingsDelete();
        assertSame(file, store.getState().fileConfig(), "a reset of the settings, which reads the live file for the settings only");
        assertEquals(FILE_ENDPOINT, store.getState().config().getModels().get("m").getEndpoint(), "and leaves the entities as they were merged");

        store.applyEntityDelete(ResourceTypes.MODEL, "n");
        assertSame(file, store.getState().fileConfig(), "a delete of one entity");
    }
}
