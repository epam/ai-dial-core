package com.epam.aidial.core.server;

import com.epam.aidial.core.server.service.dependency.RouterTestBodies;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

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

    @Test
    void testLinksOfRouterCountTowardsTheLimitOfReferences() {
        String link = "models/platform/g";
        DependencyListApiSupport.storeJson(dial, "platform/routers/atLimit", RouterTestBodies.routerBody(link, link, link, link));
        DependencyListApiSupport.storeJson(dial, "platform/routers/overLimit", RouterTestBodies.routerBody(link, link, link, link, link));

        Response atLimit = send(HttpMethod.POST, DependencyListApiSupport.PATH, null, DependencyListApiSupport.rootsRequest("routers/platform/atLimit"),
                "authorization", "admin");
        Response overLimit = send(HttpMethod.POST, DependencyListApiSupport.PATH, null, DependencyListApiSupport.rootsRequest("routers/platform/overLimit"),
                "authorization", "admin");

        assertEquals(200, atLimit.status(), "four links are four references, the limit");
        assertEquals(400, overLimit.status(), "five links are five references, one resource");
        assertTrue(overLimit.body().contains(String.valueOf(REFERENCE_LIMIT)), overLimit.body());
    }

    private Response list(String root) {
        return send(HttpMethod.POST, DependencyListApiSupport.PATH, null, DependencyListApiSupport.rootsRequest("applications/platform/" + root),
                "authorization", "admin");
    }

    @Test
    void testAliasFieldsThatAreNotReferencesDoNotCountTowardTheLimit() throws Exception {
        DependencyListApiSupport.storeJson(dial, "platform/aliases/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"},"
                + "\"dependencies\":[\"d1\",\"d2\",\"d3\",\"d4\",\"d5\"],\"interceptors\":[\"i1\",\"i2\",\"i3\",\"i4\",\"i5\"]}");

        Response response = send(HttpMethod.POST, DependencyListApiSupport.PATH, null,
                DependencyListApiSupport.rootsRequest("aliases/platform/fast"), "authorization", "admin");

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("model:chat-gpt-35-turbo:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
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
}
