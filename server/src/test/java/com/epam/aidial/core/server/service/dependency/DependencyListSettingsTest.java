package com.epam.aidial.core.server.service.dependency;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The reading of {@code dependencyList.maxResources} and {@code dependencyList.maxReferences}. */
class DependencyListSettingsTest {

    @Test
    void testLimitOfWalkIsOneThousandByDefault() {
        assertEquals(1000, DependencyListSettings.from(new JsonObject()).maxResources());
    }

    @Test
    void testLimitOfWalkIsTheOneOfTheSetting() {
        assertEquals(7, DependencyListSettings.from(new JsonObject().put("maxResources", 7)).maxResources());
    }

    @Test
    void testLimitBelowOneIsRefusedAtStart() {
        for (int value : new int[] {0, -5}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> DependencyListSettings.from(new JsonObject().put("maxResources", value)));

            assertTrue(error.getMessage().contains("dependencyList.maxResources"), error.getMessage());
        }
    }

    @Test
    void testLimitOfReferencesIsFiftyThousandByDefault() {
        assertEquals(50_000, DependencyListSettings.from(new JsonObject()).maxReferences());
    }

    @Test
    void testLimitOfReferencesIsTheOneOfTheSetting() {
        assertEquals(9, DependencyListSettings.from(new JsonObject().put("maxReferences", 9)).maxReferences());
    }

    @Test
    void testLimitOfReferencesBelowOneIsRefusedAtStart() {
        for (int value : new int[] {0, -5}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> DependencyListSettings.from(new JsonObject().put("maxReferences", value)));

            assertTrue(error.getMessage().contains("dependencyList.maxReferences"), error.getMessage());
        }
    }
}
