package com.epam.aidial.core.server;

import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The setting {@code dependencyList.maxResources}, which the controller takes from {@code Proxy}: a walk of exactly that many
 * resources is answered and one more is a {@code 400}.
 */
public class DependencyListLimitApiTest extends ResourceBaseTest {

    private static final int LIMIT = 3;

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("dependencyList", new JsonObject().put("maxResources", LIMIT));
    }

    private void storeApplication(String name, String... dependencies) {
        String urls = String.join(",", Arrays.stream(dependencies).map(dependency -> "\"applications/platform/" + dependency + "\"").toList());
        DependencyListApiSupport.storeJson(dial, "platform/applications/" + name,
                "{\"endpoint\":\"http://" + name + ".invalid\",\"dependencies\":[" + urls + "]}");
    }

    private Response list(String root) {
        return send(HttpMethod.POST, DependencyListApiSupport.PATH, null, DependencyListApiSupport.rootsRequest("applications/platform/" + root),
                "authorization", "admin");
    }

    @Test
    void testWalkOfExactlyTheConfiguredLimitIsAnsweredAndOneMoreIsRefused() {
        storeApplication("b");
        storeApplication("c");
        storeApplication("d");
        storeApplication("atLimit", "b", "c");
        storeApplication("overLimit", "b", "c", "d");

        Response atLimit = list("atLimit");
        Response overLimit = list("overLimit");

        verify(atLimit, 200);
        assertEquals(400, overLimit.status(), "the root and 3 dependencies are one resource more than the limit of " + LIMIT);
        assertTrue(overLimit.body().contains(String.valueOf(LIMIT)), overLimit.body());
    }
}
