package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A delegated link with a {@code required} property grants READ on its own target only. */
class DelegatedLinkWithRequiredApiTest extends ResourceDependencyTestSupport {

    private static final String CONFIG = "delegated-link-with-required.json";
    private static final List<String> VALUES = List.of("true", "\"legacy\"");

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkWithRequiredGrantsReadOnItsTarget(int variant) {
        assertHolder("holder-" + variant, true);
        String app = putApplication("platform-holder-" + variant, buildApplication(buildLink(VALUES.get(variant)), false), "admin", "platform");
        JsonObject stored = readApplication(app, "admin");
        assertNoRequired(stored);
        JsonObject link = stored.getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals("models/platform/hidden-model", link.getJsonObject("target").getString("url"));
        assertEquals(List.of("READ"), link.getJsonArray("access").getList());
        assertTrue(link.getBoolean("delegate"));
        assertHolder(app, true);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkOfRouterWithRequiredGrantsReadOnItsTarget(int variant) {
        assertHolder("proxy-" + variant, true);
        String router = "routers/platform/proxy-write-" + variant;
        verify(sendAs(HttpMethod.PUT, "/v1/" + router,
                buildRouter(new JsonArray().add(new JsonObject(buildLink(VALUES.get(variant)))), false), "admin"), 200);
        Response read = sendAs(HttpMethod.GET, "/v1/" + router, "", "admin");
        verify(read, 200);
        JsonObject readRouter = new JsonObject(read.body());
        assertEquals(1, readRouter.getJsonArray("resourceDependencies").size(), read::body);
        assertNoRequired(readRouter);
        assertHolder(router, true);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkOfDisallowedHolderGrantsNothing(int variant) {
        String userBucket = bucketOf("user");
        String link = buildLink(VALUES.get(variant));
        String body = buildApplication(link, false);
        verify(sendAs(HttpMethod.PUT, "/v1/applications/" + userBucket + "/untrusted", body, "user"), 400);
        verify(sendAs(HttpMethod.PUT, "/v1/applications/public/untrusted", body, "admin"), 400);
        String app = putApplication("old-untrusted-" + variant, buildApplication("", false), "user", userBucket);
        JsonObject originalRecord = new JsonObject(readStoredBlob(app));
        originalRecord.put("resource_dependencies", new JsonArray().add(new JsonObject(link)));
        String original = originalRecord.encode();
        dial.getResourceService().putResource(ResourceDescriptorFactory.fromAnyUrl(app, encryptionService), original, EtagHeader.ANY, "user", false);
        assertHolder(app, false);
        assertEquals(original, readStoredBlob(app), "read and call of the stored holder must preserve bytes");
        AtomicInteger routeInvoked = new AtomicInteger();
        HandlerFailures failures = new HandlerFailures();
        try (TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
            routeInvoked.incrementAndGet();
            assertPlain(callTarget("hidden-model", request.getHeader("Api-Key")));
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/v1/collision-" + variant, CHAT, "user"), 200);
        }
        failures.rethrow();
        assertEquals(1, routeInvoked.get(), "a config route with the name of an application cannot impersonate its holder");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkWithRequiredDecisionRouterBoundary(int variant) {
        String router = "routers/platform/decision-" + variant;
        verify(sendAs(HttpMethod.PUT, "/v1/" + router,
                buildRouter(new JsonArray().add(new JsonObject(buildLink(VALUES.get(variant)))), true), "admin"), 200);
        AtomicInteger decisions = new AtomicInteger();
        AtomicInteger targets = new AtomicInteger();
        HandlerFailures failures = new HandlerFailures();
        try (TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
            if (request.getPath().endsWith("/decide")) {
                decisions.incrementAndGet();
                assertPlain(callTarget("hidden-model", request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"candidates\":[\"hidden-model\"]}", "Content-Type", "application/json");
            }
            targets.incrementAndGet();
            assertEquals("/hidden/chat/completions", request.getPath());
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(router) + "/chat/completions", CHAT, "user"), 200);
        }
        failures.rethrow();
        assertEquals(1, decisions.get());
        assertEquals(1, targets.get(), "a decision candidate is reached through its own path");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkWithRequiredExactDeploymentBoundary() {
        String required = VALUES.get(0);
        for (String target : List.of("models/platform/hidden-model", "models/platform/%68idden-model", "models/platform/hidden%2Dmodel")) {
            String link = new JsonObject(buildLink(required)).put("target", new JsonObject().put("url", target)).encode();
            String app = putApplication("encoded-holder", buildApplication(link, false), "admin", "platform");
            assertHolder(app, true);
        }
        for (String target : List.of("applications/platform/hidden-app", "routers/platform/hidden-router", "aliases/platform/hidden-alias")) {
            String link = new JsonObject(buildLink(required)).put("target", new JsonObject().put("url", target)).encode();
            String app = putApplication("group-holder", buildApplication(link, false), "admin", "platform");
            String called = target.substring(target.lastIndexOf('/') + 1);
            AtomicInteger holderInvoked = new AtomicInteger();
            AtomicInteger targetInvoked = new AtomicInteger();
            HandlerFailures failures = new HandlerFailures();
            try (TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
                if (request.getPath().equals("/chat/completions")) {
                    holderInvoked.incrementAndGet();
                    verify(callTarget(called, request.getHeader("Api-Key")), 200);
                    assertPlain(callTarget("hidden-model", request.getHeader("Api-Key")));
                } else {
                    targetInvoked.incrementAndGet();
                }
                return completion();
            }))) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
                assertPlain(sendAs(HttpMethod.POST, "/openai/deployments/" + called + "/chat/completions", CHAT, "user"));
            }
            failures.rethrow();
            assertEquals(1, holderInvoked.get());
            assertEquals(1, targetInvoked.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDelegatedLinkWithRequiredAliasBoundary() {
        String alias = "aliases/public/linked-alias";
        verify(sendAs(HttpMethod.PUT, "/v1/" + alias,
                "{\"userRoles\":[],\"target\":{\"path\":\"applications/hidden-app\"}}", "admin"), 200);
        String link = new JsonObject(buildLink(VALUES.get(1))).put("target", new JsonObject().put("url", alias)).encode();
        String app = putApplication("alias-holder", buildApplication(link, false), "admin", "platform");
        AtomicInteger holderInvoked = new AtomicInteger();
        HandlerFailures failures = new HandlerFailures();
        try (TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
            if (request.getPath().equals("/chat/completions")) {
                holderInvoked.incrementAndGet();
                verify(callTarget(alias, request.getHeader("Api-Key")), 200);
                assertPlain(callTarget("hidden-app", request.getHeader("Api-Key")));
            }
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
        }
        failures.rethrow();
        assertEquals(1, holderInvoked.get());
        verify(sendAs(HttpMethod.PUT, "/v1/" + alias,
                "{\"presentAs\":\"toolset\",\"userRoles\":[],\"target\":{\"path\":\"applications/hidden-app\"}}", "admin"), 200);
        invoke(app, "user", key -> assertPlain(callTarget(alias, key)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @DialConfigLocation(CONFIG)
    void testApprovalOfMixedRequestAndLinkLists(int variant) {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        String required = VALUES.get(variant);
        String request = buildEntry(REPORTS, false, required);
        String app = putApplication("mixed-" + variant, buildApplication(request + "," + buildLink(required), false), "admin", "platform");
        String id = deploymentId(app);
        String reviewed = new JsonObject().put("resources", new JsonArray().add(new JsonObject().put("url", REPORTS)
                .put("access", new JsonArray().add("READ").add("WRITE")))).encode();
        verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + id, reviewed, "admin"), 200);
        assertReportsApproved(statusOf(id, "user").getJsonObject("resourceConsentStatus"));
        AtomicInteger holders = new AtomicInteger();
        AtomicInteger targets = new AtomicInteger();
        HandlerFailures failures = new HandlerFailures();
        try (TestWebServer server = new TestWebServer(PORT, failures.guard(origin -> {
            if (origin.getPath().equals("/hidden/chat/completions")) {
                targets.incrementAndGet();
            } else {
                holders.incrementAndGet();
                String key = origin.getHeader("Api-Key");
                assertReportsGrant(key, userBucket);
                verify(readWithKey(file, key), 200, "original");
                verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
                verify(callTarget("hidden-model", key), 200);
            }
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + id + "/chat/completions", CHAT, "user"), 200);
        }
        failures.rethrow();
        assertEquals(1, holders.get());
        assertEquals(1, targets.get());
        JsonObject changed = new JsonObject(request).put("target", new JsonObject().put("url", "files/{current-user}/changed/"));
        verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(changed.encode() + "," + buildLink(required), false), "admin"), 200);
        assertFalse(statusOf(id, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
        invoke(app, "user", key -> {
            assertNoGrant(key);
            assertCoded(readWithKey(file, key), id);
        });
    }

    private void assertHolder(String app, boolean granted) {
        String file = "/v1/files/" + bucketOf("user") + "/private.txt";
        createFile(file, "user");
        boolean router = dial.getProxy().getConfigStore().get().getRouters().containsKey(app)
                || dial.getProxy().getConfigStore().get().getRouters().containsKey(deploymentId(app));
        JsonObject status = statusOf(app, "user").getJsonObject("resourceConsentStatus");
        if (router) {
            assertNull(status, "a router has no application resource-consent status");
        } else {
            assertNotNull(status, "an application must expose resource-consent status");
            assertFalse(status.getBoolean("adminConsented"));
            assertEquals(0, status.getJsonArray("entries").size(), "link-only holders need no resource consent/approval");
        }
        AtomicInteger holders = new AtomicInteger();
        AtomicInteger targets = new AtomicInteger();
        HandlerFailures failures = new HandlerFailures();
        try (TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
            if (request.getPath().equals("/hidden/chat/completions")) {
                targets.incrementAndGet();
            } else {
                holders.incrementAndGet();
                String key = request.getHeader("Api-Key");
                assertNotNull(key);
                assertEquals(Set.of(), apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().keySet(), "link is not a general resource grant");
                Response called = callTarget("hidden-model", key);
                if (granted) {
                    verify(called, 200);
                } else {
                    assertPlain(called);
                }
                assertPlain(callTarget("other-hidden", key));
                if (router) {
                    assertPlain(readWithKey(file, key));
                } else {
                    assertCoded(readWithKey(file, key), deploymentId(app));
                }
                assertPlain(send(HttpMethod.PUT, "/v1/models/platform/hidden-model", null, "{\"type\":\"chat\",\"endpoint\":\"http://localhost:4893/x\"}", "api-key", key));
                assertPlain(send(HttpMethod.POST, "/v1/ops/resource/share/create", null,
                        "{\"invitationType\":\"link\",\"resources\":[{\"url\":\"files/" + bucketOf("user") + "/private.txt\"}]}", "api-key", key));
            }
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
            assertPlain(sendAs(HttpMethod.POST, "/openai/deployments/hidden-model/chat/completions", CHAT, "user"));
        }
        failures.rethrow();
        assertEquals(1, holders.get(), app);
        assertEquals(granted ? 1 : 0, targets.get(), app + ": exact READ only");
    }

    private void assertReportsGrant(String key, String bucket) {
        ApiKeyData data = apiKeyStore.getPerRequestKeyDataOnMaster(key);
        assertNotNull(data);
        assertNull(data.getInitiatorAccess());
        String target = "files/" + bucket + "/reports/";
        assertEquals(Set.of(target), data.getPerRequestSharedResources().keySet());
        assertEquals(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), data.getPerRequestSharedResources().get(target).permissions());
    }

    private static void assertReportsApproved(JsonObject status) {
        assertTrue(status.getBoolean("adminConsented"));
        JsonArray entries = status.getJsonArray("entries");
        assertEquals(1, entries.size(), status::encode);
        JsonObject entry = entries.getJsonObject(0);
        assertEquals(REPORTS, entry.getString("url"));
        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(entry.getJsonArray("access").getList()));
        assertTrue(entry.getJsonArray("consented").isEmpty(), status::encode);
        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(entry.getJsonArray("covered").getList()));
    }

    private Response callTarget(String target, String key) {
        return send(HttpMethod.POST, "/openai/deployments/" + target + "/chat/completions", null, CHAT, "api-key", key, "Content-Type", "application/json");
    }

    private static String buildLink(String required) {
        return "{\"kind\":\"dial.resourceLink\",\"link_id\":\"link\",\"target\":{\"url\":\"models/platform/hidden-model\"},"
                + "\"delegate\":true,\"access\":[\"read\"],\"required\":" + required + "}";
    }

    private static String buildRouter(JsonArray links, boolean decision) {
        JsonObject router = new JsonObject().put("baseUrl", "http://localhost:" + PORT)
                .put("interfaces", new JsonObject().put("openaiChatCompletions", new JsonObject())).put("resource_dependencies", links);
        if (decision) {
            router.put("mode", "decision");
        }
        return router.encode();
    }
}
