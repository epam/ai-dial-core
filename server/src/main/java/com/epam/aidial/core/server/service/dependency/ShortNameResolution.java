package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.storage.resource.ResourceTypes;

import javax.annotation.Nullable;

/**
 * The result of resolving one short name.
 *
 * @param origin   where the effective entity came from; {@code null} when it is not established
 * @param blobPath the path of the platform blob relative to the folder of its type, as the index of the platform blobs holds it, because an
 *                 entity may lie in a folder and its name alone does not give the path; {@code null} unless the origin is {@code PLATFORM}
 */
record ShortNameResolution(Outcome outcome, @Nullable ResourceTypes type, String name, @Nullable Origin origin, @Nullable String blobPath) {

    enum Outcome {
        FOUND, SKIPPED, NOT_FOUND, ORIGIN_UNKNOWN
    }

    enum Origin {
        FILE, PLATFORM
    }
}
