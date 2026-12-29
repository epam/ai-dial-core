package com.epam.aidial.core.server.security;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class KeyUidTest {

    @Test
    void testSameIdAndCreationTimeGiveTheSameUid() {
        String uid = KeyUid.resolve("keys/platform/k1", 1_700_000_000_000L);

        assertEquals(uid, KeyUid.resolve("keys/platform/k1", 1_700_000_000_000L));
        assertEquals(uid, UUID.fromString(uid).toString());
    }

    @Test
    void testAnotherCreationTimeGivesAnotherUid() {
        assertNotEquals(KeyUid.resolve("keys/platform/k1", 1_700_000_000_000L), KeyUid.resolve("keys/platform/k1", 1_700_000_000_001L));
    }

    @Test
    void testAnotherIdGivesAnotherUid() {
        assertNotEquals(KeyUid.resolve("keys/platform/k1", 1_700_000_000_000L), KeyUid.resolve("keys/platform/k2", 1_700_000_000_000L));
    }

    @Test
    void testNoCreationTimeGivesNone() {
        assertNull(KeyUid.resolve("keys/platform/k1", null));
    }
}
