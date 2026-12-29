package com.epam.aidial.core.server.config;

import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

public final class PlatformBlobPathsTestSupport {

    private PlatformBlobPathsTestSupport() {
    }

    /** Every type is scanned when it is asked for first, as after a write of all of them: what a reader sees when the blobs changed under the store. */
    public static PlatformBlobPaths createScanning(ResourceService resourceService) {
        givenListedBlobsExist(resourceService);
        return PlatformBlobPaths.createEmpty(resourceService).deriveForPublication(EnumSet.allOf(ResourceTypes.class));
    }

    /** The paths that a rebuild has read: no scan, whatever the storage holds. */
    public static PlatformBlobPaths createSeeded(ResourceService resourceService, Map<ResourceTypes, Map<String, List<String>>> blobPathsByType) {
        return PlatformBlobPaths.createSeeded(resourceService, blobPathsByType);
    }

    /** A scan asks which of the listed blobs exist; by default all of them do, as in a storage that holds no deleted blob. */
    public static void givenListedBlobsExist(ResourceService resourceService) {
        lenient().when(resourceService.loadMetadata(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }
}
