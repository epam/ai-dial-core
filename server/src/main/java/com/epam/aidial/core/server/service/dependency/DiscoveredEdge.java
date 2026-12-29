package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import javax.annotation.Nullable;

/**
 * A reference of one resource to another; never holds the raw value. A {@code null} status marks a candidate that the traversal still has
 * to authorize and read.
 *
 * @param pointer RFC 6901 pointer into the body of the resource that holds the reference
 */
record DiscoveredEdge(String pointer, @Nullable EdgeStatus status, @Nullable ResourceDescriptor target) {

    /** Why a reference is not followed; the walk logs every outcome. */
    enum EdgeStatus {
        MISSING, UNSUPPORTED, EXTERNAL, UNRESOLVED_SHORT_NAME, ORIGIN_UNKNOWN
    }
}
