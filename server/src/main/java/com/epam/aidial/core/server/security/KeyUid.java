package com.epam.aidial.core.server.security;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * The uid of an API-managed key: the name-based UUID of its canonical id and its blob's creation time. Blob storage keeps
 * the creation time across updates and sets a new one when the blob is created again, so the uid follows the key's life.
 */
public final class KeyUid {

    private KeyUid() {
    }

    @Nullable
    public static String resolve(String canonicalId, @Nullable Long createdAt) {
        if (createdAt == null) {
            return null;
        }
        return UUID.nameUUIDFromBytes((canonicalId + "\n" + createdAt).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
