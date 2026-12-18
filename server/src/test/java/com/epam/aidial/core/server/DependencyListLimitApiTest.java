package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The settings {@code dependencyList.maxResources} and {@code dependencyList.maxReferences}, which the controller takes from {@code Proxy}: a walk of
 * exactly that many resources, or of that many references, is answered and one more is a {@code 400}.
 */
public class DependencyListLimitApiTest extends ResourceBaseTest {

    private static final int LIMIT = 3;
    private static final int REFERENCE_LIMIT = 4;

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("dependencyList", new JsonObject().put("maxResources", LIMIT).put("maxReferences", REFERENCE_LIMIT));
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
    void testWalkOfExactlyTheConfiguredLimitIsAnsweredAndOneMoreIsRefused() throws Exception {
        storeApplication("b");
        storeApplication("c");
        storeApplication("d");
        storeApplication("atLimit", "b", "c");
        storeApplication("overLimit", "b", "c", "d");

        Response atLimit = list("atLimit");
        Response overLimit = list("overLimit");

        verify(atLimit, 200);
        assertEquals(LIMIT, ProxyUtil.MAPPER.readTree(atLimit.body()).get("nodes").size(), "the walk of exactly the limit lists that many nodes");
        assertEquals(400, overLimit.status(), "the root and 3 dependencies are one resource more than the limit of " + LIMIT);
        assertTrue(overLimit.body().contains(String.valueOf(LIMIT)), overLimit.body());
        assertFalse(overLimit.body().contains("nodes"), "no partial graph: " + overLimit.body());
    }

    @Test
    void testWalkOfExactlyTheConfiguredReferenceLimitIsAnsweredAndOneMoreIsRefused() throws Exception {
        storeApplication("b");
        storeApplication("atLimit", "b", "b", "b", "b");
        storeApplication("overLimit", "b", "b", "b", "b", "b");

        Response atLimit = list("atLimit");
        Response overLimit = list("overLimit");

        verify(atLimit, 200);
        JsonNode edges = ProxyUtil.MAPPER.readTree(atLimit.body()).get("edges");
        assertEquals(1, edges.size(), "one resource named four times is one edge");
        assertEquals(REFERENCE_LIMIT, edges.get(0).get("pointers").size());
        assertEquals(400, overLimit.status(), "two resources, below the limit of " + LIMIT + ", but five references");
        assertTrue(overLimit.body().contains(String.valueOf(REFERENCE_LIMIT)), overLimit.body());
        assertFalse(overLimit.body().contains("nodes"), "no partial graph: " + overLimit.body());
    }

    @Test
    void testFoldersDoNotCountAgainstTheResourceLimit() throws Exception {
        storeApplication("b");
        storeApplication("c");
        DependencyListApiSupport.storeJson(dial, "platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":["
                + "\"applications/platform/b\",\"applications/platform/c\",\"files/public/f1/\",\"files/public/f2/\"]}");

        Response response = list("root");

        verify(response, 200);
        assertEquals(LIMIT + 2, ProxyUtil.MAPPER.readTree(response.body()).get("nodes").size(),
                "three resources, the limit, and two folders, which are never read");
    }
}
