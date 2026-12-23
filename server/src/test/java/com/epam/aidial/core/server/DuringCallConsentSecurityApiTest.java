package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Security limits of the consent a user gives while an application runs, for dependencies that carry a {@code required} property. */
class DuringCallConsentSecurityApiTest extends ResourceDependencyTestSupport {

    private static final List<String> VALUES = List.of("true", "\"legacy\"");
    private static final List<String> TARGETS = List.of("*", REPORTS);

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void testStarAccessCaps(int variant) {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        String other = putApplication("other", buildApplication("", false), "user", userBucket);
        String toolset = "/v1/toolsets/" + userBucket + "/tools";
        verify(sendAs(HttpMethod.PUT, toolset, TOOLSET_CREATE_REQEUST_BODY, "user"), 200);
        JsonObject entry = new JsonObject(buildEntry("*", false, VALUES.get(variant)));
        entry.put("access", new JsonArray().add("read"));
        String app = putApplication("read-only-" + variant, buildApplication(entry.encode(), false), "user", userBucket);
        consent(app, "*", "[\"read\"]", "user");
        invoke(app, "user", key -> {
            verify(readWithKey(file, key), 200, "original");
            assertPlain(upload(HttpMethod.PUT, file, null, "changed", "api-key", key));
            verify(readWithKey("/v1/" + other, key), 200);
            verify(readWithKey(toolset, key), 200);
            assertPlain(send(HttpMethod.PUT, "/v1/" + other, null, buildApplication("", false), "api-key", key));
            assertPlain(send(HttpMethod.PUT, toolset, null, TOOLSET_CREATE_REQEUST_BODY, "api-key", key));
            assertPlain(send(HttpMethod.POST, "/v1/ops/resource/share/create", null,
                    "{\"invitationType\":\"link\",\"resources\":[{\"url\":\"files/" + userBucket + "/reports/first.txt\"}]}", "api-key", key));
        });
        String rw = putApplication("rw-cap-" + variant, buildApplication(buildEntry("*", false, VALUES.get(variant)), false), "user", userBucket);
        consent(rw, "*", "[\"read\",\"write\"]", "user");
        invoke(rw, "user", key -> {
            verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
            assertPlain(send(HttpMethod.PUT, "/v1/" + other, null, buildApplication("", false), "api-key", key));
            assertPlain(send(HttpMethod.PUT, toolset, null, TOOLSET_CREATE_REQEUST_BODY, "api-key", key));
        });
    }

    @Test
    void testAskabilityFailsClosed() throws Exception {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        String app = putApplication("askability", buildApplication(buildEntry(REPORTS, false, "true"), false), "user", userBucket);
        AccessService original = dial.getProxy().getAccessService();
        AccessService failing = Mockito.spy(original);
        AtomicInteger failures = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            failures.incrementAndGet();
            throw new IllegalStateException("injected askability initiator-lookup failure");
        }).when(failing).lookupInitiatorPermissions(Mockito.anySet(), Mockito.any());
        Field field = Proxy.class.getDeclaredField("accessService");
        field.setAccessible(true);
        invoke(app, "user", key -> {
            assertCoded(readWithKey(file, key), app);
            try {
                field.set(dial.getProxy(), failing);
                assertPlain(readWithKey(file, key));
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            } finally {
                try {
                    field.set(dial.getProxy(), original);
                } catch (IllegalAccessException e) {
                    throw new AssertionError(e);
                }
            }
            assertCoded(readWithKey(file, key), app);
        });
        assertTrue(failures.get() > 0, "the real Resource API must exercise the injected askability failure");
    }

    @Test
    void testApprovalSurvivesRequiredAndBindsToDeclaration() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        String first = buildEntry(REPORTS, false, null);
        String second = new JsonObject(first).put("link_id", "outside").put("target", new JsonObject().put("url", "files/{current-user}/outside/")).encode();
        String app = putApplication("approval", buildApplication(first + "," + second, false), "admin", "public");
        approve(app);
        String withRequired = buildEntry(REPORTS, false, "true");
        verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(withRequired + "," + second, false), "admin"), 200);
        assertTrue(statusOf(app, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
        invoke(app, "user", key -> verify(readWithKey(file, key), 200, "original"));
        List<String> edits = List.of(
                new JsonObject(withRequired).put("target", new JsonObject().put("url", "files/{current-user}/changed/")).encode() + "," + second,
                new JsonObject(withRequired).put("access", new JsonArray().add("read")).encode() + "," + second,
                second + "," + withRequired);
        for (String edit : edits) {
            verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(withRequired + "," + second, false), "admin"), 200);
            approve(app);
            verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(edit, false), "admin"), 200);
            assertFalse(statusOf(app, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
            invoke(app, "user", key -> {
                assertEquals(Set.of(), apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().keySet());
                assertCoded(readWithKey(file, key), app);
            });
        }
    }

    @Test
    void testApiKeyAndProjectOnlyTokenCannotAsk() {
        Mockito.when(validator.extractClaims("project-only")).thenReturn(io.vertx.core.Future.succeededFuture(
                new ExtractedClaims(null, List.of("user"), "project-only", ProxyUtil.MAPPER.createObjectNode(), "project-only", null, null, true)));
        for (String caller : List.of("proxyKey1", "project-only")) {
            String file = "/v1/files/" + bucketOf(caller) + "/reports/first.txt";
            createFile(file, caller);
            for (String target : TARGETS) {
                for (String value : VALUES) {
                    String app = putApplication("no-user-" + caller + "-" + TARGETS.indexOf(target) + "-" + VALUES.indexOf(value),
                            buildApplication(buildEntry(target, false, value), false), "admin", "public");
                    invoke(app, caller, key -> {
                        assertNoGrant(key);
                        assertPlain(readWithKey(file, key));
                        verify(sendAs(HttpMethod.POST, "/v1/consent/" + app, "{\"resourceConsent\":{\"entries\":[{\"url\":\"*\",\"access\":[\"read\"]}]}}", caller), 403);
                    });
                }
            }
        }
    }

    @Test
    void testDeploymentConsentRemainsSeparateStartGate() {
        JsonObject secured = new JsonObject(buildApplication(buildEntry(REPORTS, false, "true"), false)).put("features", new JsonObject().put("consentRequired", true));
        String app = putApplication("deployment-consent", secured.encode(), "admin", "public");
        AtomicInteger invoked = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(PORT, request -> {
            invoked.incrementAndGet();
            return completion();
        })) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", CHAT, "user"), 403);
            assertEquals(0, invoked.get(), "deployment consent is still a separate start gate");
            JsonObject document = statusOf(app, "user").getJsonObject("consent");
            verify(sendAs(HttpMethod.POST, "/v1/consent/" + app, new JsonObject().put("consent", document).encode(), "user"), 200);
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
        }
        assertEquals(1, invoked.get());
    }

    @Test
    void testStableAliasConsentBoundary() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (String target : TARGETS) {
            for (String value : VALUES) {
                String id = TARGETS.indexOf(target) + "-" + VALUES.indexOf(value);
                JsonObject body = new JsonObject(buildApplication(buildEntry(target, false, value), false)).put("userRoles", new JsonArray());
                String app = putApplication("alias-target-" + id, body.encode(), "admin", "platform");
                String alias = "aliases/public/stable-" + id;
                verify(sendAs(HttpMethod.PUT, "/v1/" + alias, "{\"userRoles\":[\"user\"],\"target\":{\"path\":\"" + app + "\"}}", "admin"), 200);
                assertPlain(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"));
                invoke(alias, "user", key -> {
                    var grants = apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources();
                    assertEquals(Set.of(app), grants.keySet(), "alias contributes exactly its target, not a folder/star");
                    assertEquals(Set.of(ResourceAccessType.READ), grants.get(app).permissions());
                    assertCoded(readWithKey(file, key), alias);
                    consent(alias, "*", "[\"read\"]", "user");
                    verify(readWithKey(file, key), 200, "original");
                    verify(sendAs(HttpMethod.DELETE, "/v1/" + alias, "", "admin"), 204);
                    assertPlain(readWithKey(file, key));
                });
            }
        }
    }
}
