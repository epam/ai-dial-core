package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.config.PlatformBlobIndex;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * What a {@link MergedConfigStore} does with the {@link PlatformBlobIndex} that it owns: a full rebuild hands it the blobs that it has just
 * read, and a write of one entity passes on the indexes of the other types and leaves its own to be scanned.
 */
public class PlatformBlobIndexSeedingTest extends MergedConfigStoreTestSupport {

    private static final String SCHEMA_ID = "https://dial.example/schemas/quickapps";

    private void verifyNoScan() {
        verify(resourceService, never()).getFolderMetadata(any(), any(), anyInt(), anyBoolean());
    }

    @Test
    public void testRebuildSeedsTheIndexOfEveryIndexedTypeSoThatNothingIsScanned() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "team/m", modelBody(BLOB_ENDPOINT)),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "arbitrary", "{\"$id\":\"" + SCHEMA_ID + "\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobIndex index = store.getPlatformBlobIndex();

        assertEquals(Map.of("m", List.of("team/m")), index.listBlobPaths(ResourceTypes.MODEL, store.get()));
        assertEquals(Map.of(SCHEMA_ID, List.of("arbitrary")), index.listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA, store.get()));
        assertEquals(Map.of(), index.listBlobPaths(ResourceTypes.TOOL_SET, store.get()), "a type without blobs is an empty index, not a scan");
        verifyNoScan();
    }

    @Test
    public void testBlobThatDoesNotParseIsStillModelOfPlatformButNotSchemaWithId() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "broken", "{ this is not json "),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "broken-schema", "{ this is not json "));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobIndex index = store.getPlatformBlobIndex();

        assertEquals(Map.of("broken", List.of("broken")), index.listBlobPaths(ResourceTypes.MODEL, store.get()));
        assertEquals(Map.of(), index.listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA, store.get()));
    }

    @Test
    public void testWriteOfOneEntityPassesOnTheOtherIndexesAndRescansOnlyItsOwnType() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)),
                blob(ResourceTypes.APP_TYPE_SCHEMA, "s", "{\"$id\":\"" + SCHEMA_ID + "\"}"));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobIndex index = store.getPlatformBlobIndex();
        Config before = store.get();
        lenient().when(resourceService.getFolderMetadata(any(), any(), anyInt(), eq(true))).thenAnswer(invocation -> {
            ResourceDescriptor folder = invocation.getArgument(0);
            List<MetadataBase> items = List.of(new ResourceItemMetadata(platformDescriptor(ResourceTypes.MODEL, "m")),
                    new ResourceItemMetadata(platformDescriptor(ResourceTypes.MODEL, "n")));
            return new ResourceFolderMetadata(folder, items, null);
        });

        store.applyEntityWrite(ResourceTypes.MODEL, "n", model(BLOB_ENDPOINT));
        Config after = store.get();

        assertNotSame(before, after);
        assertEquals(Map.of(SCHEMA_ID, List.of("s")), index.listBlobPaths(ResourceTypes.APP_TYPE_SCHEMA, after), "the schemas were not touched");
        verifyNoScan();
        assertEquals(List.of("n"), index.listBlobPaths(ResourceTypes.MODEL, after).get("n"), "the models are scanned for the new Config");
        verify(resourceService, times(1)).getFolderMetadata(any(), any(), anyInt(), eq(true));
        assertEquals(Map.of("m", List.of("m")), index.listBlobPaths(ResourceTypes.MODEL, before), "the older Config keeps what it saw");
    }

    @Test
    public void testWriteOfOneEntityDoesNotLoseTheIndexesWhenItsTypeIsNotIndexed() {
        fileConfigIs(new Config());
        stubBlobs(blob(ResourceTypes.MODEL, "m", modelBody(BLOB_ENDPOINT)));
        MergedConfigStore store = newStore(MergedConfigStore.MODE_SKIP);
        PlatformBlobIndex index = store.getPlatformBlobIndex();

        store.applyEntityDelete(ResourceTypes.ROLE, "nobody");

        assertEquals(Map.of("m", List.of("m")), index.listBlobPaths(ResourceTypes.MODEL, store.get()));
        verifyNoScan();
    }
}
