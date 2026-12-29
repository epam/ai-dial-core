package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.KeyBudget;
import com.epam.aidial.core.config.SpendingLimitMode;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The unbound keys a rebuild finds, and what each mode does about them (spec: key-budget-binding).
 */
class UnboundKeysGuardTest {

    @Test
    void testUnboundKeysAreNamedWithoutTheirSecret() {
        Map<String, Key> keys = new LinkedHashMap<>();
        keys.put("keys/platform/bound", key("bound-secret", "keys/platform/bound", true));
        keys.put("keys/platform/edu-app", key("edu-secret", "keys/platform/edu-app", false));
        keys.put("file-secret", key("file-secret", null, false));

        List<String> unbound = KeyValidator.findUnboundKeys(keys);

        assertEquals(List.of("a file key of project P", "keys/platform/edu-app"), unbound);
        assertFalse(unbound.toString().contains("secret"));
    }

    @Test
    void testMigratedFileKeyIsNotCounted() {
        Map<String, Key> keys = new LinkedHashMap<>();
        keys.put("keys/platform/imf-app", key("imf-secret", "keys/platform/imf-app", true));
        // the rebuild left the file key without its id, which the API's key now holds
        keys.put("imf-secret", key("imf-secret", null, false));

        assertTrue(KeyValidator.findUnboundKeys(keys).isEmpty());
    }

    @Test
    void testMigratedFileKeyWithoutSecretFieldIsNotCounted() {
        Map<String, Key> keys = new LinkedHashMap<>();
        keys.put("keys/platform/imf-app", key("imf-secret", "keys/platform/imf-app", true));
        // a file key is declared by its secret as the map key; its own secret field is filled only after this check
        keys.put("imf-secret", key(null, null, false));

        assertTrue(KeyValidator.findUnboundKeys(keys).isEmpty());
    }

    @Test
    void testFileKeyWithoutSecretFieldAndNoApiKeyIsCounted() {
        Map<String, Key> keys = new LinkedHashMap<>();
        keys.put("keys/platform/imf-app", key("imf-secret", "keys/platform/imf-app", true));
        keys.put("other-secret", key(null, null, false));

        assertEquals(List.of("a file key of project P"), KeyValidator.findUnboundKeys(keys));
    }

    @Test
    void testEnforceRefusesConfigWithUnboundKey() {
        Exception error = assertThrows(IllegalStateException.class,
                () -> MergedConfigStore.checkUnboundKeys(config(SpendingLimitMode.ENFORCE)));
        assertTrue(error.getMessage().contains("keys/platform/edu-app"), error.getMessage());
    }

    @Test
    void testShadowAndOffTakeTheConfig() {
        assertDoesNotThrow(() -> MergedConfigStore.checkUnboundKeys(config(SpendingLimitMode.SHADOW)));
        assertDoesNotThrow(() -> MergedConfigStore.checkUnboundKeys(config(SpendingLimitMode.OFF)));
    }

    private static Config config(SpendingLimitMode mode) {
        Config config = new Config();
        config.getSpendingLimits().setMode(mode);
        config.setKeys(Map.of("keys/platform/edu-app", key("edu-secret", "keys/platform/edu-app", false)));
        return config;
    }

    private static Key key(String secret, String id, boolean isBound) {
        Key key = new Key();
        key.setKey(secret);
        key.setId(id);
        key.setProject("P");
        key.setRole("apps");
        if (isBound) {
            KeyBudget budget = new KeyBudget();
            budget.setPolicy("P/apps");
            budget.setCostObject("P");
            key.setBudget(budget);
        }
        return key;
    }
}
