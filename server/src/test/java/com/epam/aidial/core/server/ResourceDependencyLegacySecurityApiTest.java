package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.config.FileConfigStore;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Independent security expectations for D3/D4 and S1-S6, beyond value equality. */
class ResourceDependencyLegacySecurityApiTest extends ResourceDependencyLegacySupport {

    @TempDir
    Path configDirectory;

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkReadByHolderAuthority() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            assertHolder("holder-" + variant, true);
            String app = putApplication("platform-holder-" + variant,
                    buildApplication(buildLink(variant), false), "admin", "platform");
            JsonObject stored = readApplication(app, "admin");
            assertFalse(stored.encode().contains("\"required\""));
            JsonObject link = stored.getJsonArray("resource_dependencies").getJsonObject(0);
            assertEquals("models/platform/hidden-model", link.getJsonObject("target").getString("url"));
            assertEquals(List.of("READ"), link.getJsonArray("access").getList());
            assertTrue(link.getBoolean("delegate"));
            assertHolder(app, true);
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testAuthenticationDoesNotAuthorizeLegacyHolders() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            AtomicInteger invoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                invoked.incrementAndGet();
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/holder-" + variant + "/chat/completions", CHAT, "invalid-token"), 401);
                verify(send(HttpMethod.POST, "/openai/deployments/holder-" + variant + "/chat/completions", null, CHAT,
                        "api-key", "unknown-api-key", "Content-Type", "application/json"), 401);
                verify(sendAs(HttpMethod.PUT, "/v1/applications/platform/unauthorized", buildApplication(buildLink(variant), false), "user"), 403);
            }
            assertEquals(0, invoked.get(), "legacy input cannot change authentication or grant admin write access");
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkReadByProxyHolderAuthority() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            assertHolder("proxy-" + variant, true);
            String router = "routers/platform/proxy-write-" + variant;
            verify(sendAs(HttpMethod.PUT, "/v1/" + router,
                    buildRouter(new JsonArray().add(new JsonObject(buildLink(variant))), false), "admin"), 200);
            Response read = sendAs(HttpMethod.GET, "/v1/" + router, "", "admin");
            verify(read, 200);
            assertFalse(read.body().contains("\"required\""));
            assertHolder(router, true);
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyDuplicateLinkIdConfigFileRuntimeParity() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            assertHolder("duplicate-" + variant, true); // D4 preserves the individual matching-link READ baseline
            JsonArray duplicate = new JsonArray().add(new JsonObject(buildLink(variant))).add(new JsonObject(buildLink(variant)));
            verify(sendAs(HttpMethod.PUT, "/v1/applications/platform/duplicate",
                    buildApplication(buildLink(variant) + "," + buildLink(variant), false), "admin"), 400);
            Response rejected = sendAs(HttpMethod.PUT, "/v1/routers/platform/duplicate", buildRouter(duplicate, false), "admin");
            verify(rejected, 422);
            assertTrue(new JsonObject(rejected.body()).getJsonArray("validationWarnings").getJsonObject(0)
                    .getString("message").contains("duplicate linkId 'link'"), rejected::body);
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyInvalidLinkGrantsNothing() throws Exception {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            assertHolder("broken-" + variant, false); // individually invalid READ+WRITE, not a duplicate-list guard
            for (JsonArray links : buildInvalidLinks(variant)) {
                String entries = links.encode();
                String body = buildApplication(entries.substring(1, entries.length() - 1), false);
                verify(sendAs(HttpMethod.PUT, "/v1/applications/platform/broken", body, "admin"), 400);
                for (boolean precheck : List.of(true, false)) {
                    Response applied = sendAs(HttpMethod.POST, "/v1/admin/apply",
                            ResourceDependencyLegacyWriteApiTest.buildManifest("applications/platform/broken", body, precheck), "admin");
                    verify(applied, precheck ? 422 : 200);
                    assertEquals("FAILED", new JsonObject(applied.body()).getJsonArray("results").getJsonObject(0).getString("status"));
                }
                Response rejected = sendAs(HttpMethod.PUT, "/v1/routers/platform/broken", buildRouter(links, false), "admin");
                boolean malformed = entries.contains("\"bogus\"") || entries.contains("\"delegate\":\"invalid\"");
                verify(rejected, malformed ? 400 : 422);
                if (malformed) {
                    assertTrue(rejected.body().contains("Failed to parse Router"), rejected::body);
                } else {
                    assertTrue(new JsonObject(rejected.body()).getJsonArray("validationWarnings").stream().map(JsonObject.class::cast)
                            .anyMatch(warning -> "resourceDependencies".equals(warning.getString("field"))
                                    && warning.getString("message").contains("Invalid resource dependencies")), rejected::body);
                }
                assertInvalidRouterConfig(links);
            }
        }
    }

    @Test
    void testIndividuallyInvalidOriginalLinksGrantNothing() throws Exception {
        JsonObject applications = new JsonObject();
        List<String> names = new ArrayList<>();
        int index = 0;
        for (int variant = 0; variant < VALUES.size(); variant++) {
            List<JsonArray> originalEntries = new ArrayList<>(buildInvalidLinks(variant));
            originalEntries.addAll(buildUndelegatedRequests(variant));
            for (JsonArray links : originalEntries) {
                if (links.size() != 1) {
                    continue; // list-level uniqueness/cap are not config-file application runtime guards (D4)
                }
                String name = "invalid-original-" + index++;
                String entries = links.encode();
                JsonObject body = new JsonObject(buildApplication(entries.substring(1, entries.length() - 1), false));
                String original = buildOriginalConfig(new JsonObject().put(name, body));
                if (entries.contains("bogus") || entries.contains("\"delegate\":\"invalid\"")) {
                    assertThrows(Exception.class, () -> loadOriginalConfig(original));
                } else {
                    applications.put(name, body);
                    names.add(name);
                }
            }
        }
        loadOriginalConfig(buildOriginalConfig(applications));
        AtomicInteger targets = new AtomicInteger();
        for (String name : names) {
            AtomicInteger invoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                if (request.getPath().equals("/hidden/chat/completions")) {
                    targets.incrementAndGet();
                } else {
                    invoked.incrementAndGet();
                    String key = request.getHeader("Api-Key");
                    assertNotNull(key);
                    assertEquals(Set.of(), apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().keySet());
                    assertPlain(callTarget("hidden-model", key));
                }
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + name + "/chat/completions", CHAT, "user"), 200);
            }
            assertEquals(1, invoked.get(), name + ": individually invalid entry never stops the origin");
        }
        assertEquals(0, targets.get(), "no individually invalid link can invoke its deployment");
    }

    @Test
    void testMissingDelegateIsRequestOnlyInApplications() throws Exception {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (JsonArray entries : buildUndelegatedRequests(variant)) {
                String entry = entries.getJsonObject(0).encode();
                String app = "applications/platform/normal-request-" + variant;
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(entry, false), "admin"), 200);
                JsonObject storedEntry = new JsonObject(readStoredBlob(app)).getJsonArray("resource_dependencies").getJsonObject(0);
                assertFalse(storedEntry.containsKey("required"));
                assertFalse(storedEntry.getBoolean("delegate", false));
                assertEquals("files/public/policies/", storedEntry.getJsonObject("target").getString("url"));
                assertEquals(List.of("READ"), storedEntry.getJsonArray("access").getList());
                Response rejected = sendAs(HttpMethod.PUT, "/v1/routers/platform/missing-delegate",
                        buildRouter(entries, false), "admin");
                verify(rejected, 422);
                assertTrue(new JsonObject(rejected.body()).getJsonArray("validationWarnings").stream().map(JsonObject.class::cast)
                        .anyMatch(warning -> "resourceDependencies".equals(warning.getString("field"))
                                && warning.getString("message").contains("a router declares delegated links only")), rejected::body);
                assertInvalidRouterConfig(entries);
            }
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkDisallowedHolderGrantsNothing() {
        String userBucket = bucketOf("user");
        for (int variant = 0; variant < VALUES.size(); variant++) {
            String body = buildApplication(buildLink(variant), false);
            verify(sendAs(HttpMethod.PUT, "/v1/applications/" + userBucket + "/untrusted", body, "user"), 400);
            verify(sendAs(HttpMethod.PUT, "/v1/applications/public/untrusted", body, "admin"), 400);
            String app = putApplication("old-untrusted-" + variant, buildApplication("", false), "user", userBucket);
            JsonObject originalRecord = new JsonObject(readStoredBlob(app));
            assertEquals(app, originalRecord.getString("name"));
            assertNotNull(originalRecord.getString("reference"));
            originalRecord.put("resource_dependencies", new JsonArray().add(new JsonObject(buildLink(variant))));
            String original = originalRecord.encode();
            dial.getResourceService().putResource(ResourceDescriptorFactory.fromAnyUrl(app, encryptionService), original, EtagHeader.ANY, "user", false);
            assertHolder(app, false);
            assertEquals(original, readStoredBlob(app), "read/call of old untrusted holder must preserve bytes");
            AtomicInteger routeInvoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                routeInvoked.incrementAndGet();
                assertPlain(callTarget("hidden-model", request.getHeader("Api-Key")));
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/v1/legacy-collision-" + variant, CHAT, "user"), 200);
            }
            assertEquals(1, routeInvoked.get(), "same-named config route cannot impersonate an application holder");
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkDecisionRouterBoundary() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            String router = "routers/platform/decision-" + variant;
            verify(sendAs(HttpMethod.PUT, "/v1/" + router,
                    buildRouter(new JsonArray().add(new JsonObject(buildLink(variant))), true), "admin"), 200);
            AtomicInteger decisions = new AtomicInteger();
            AtomicInteger targets = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                if (request.getPath().endsWith("/decide")) {
                    decisions.incrementAndGet();
                    assertPlain(callTarget("hidden-model", request.getHeader("Api-Key"))); // not the proxy holder-key path
                    return TestWebServer.createResponse(200, "{\"candidates\":[\"hidden-model\"]}", "Content-Type", "application/json");
                }
                targets.incrementAndGet();
                assertEquals("/hidden/chat/completions", request.getPath());
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(router) + "/chat/completions", CHAT, "user"), 200);
            }
            assertEquals(1, decisions.get());
            assertEquals(1, targets.get(), "decision candidate link success remains a separate path");
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkExactDeploymentBoundary() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (String target : List.of("models/platform/hidden-model", "models/platform/%68idden-model", "models/platform/hidden%2Dmodel")) {
                String link = new JsonObject(buildLink(variant)).put("target", new JsonObject().put("url", target)).encode();
                String app = putApplication("encoded-holder-" + variant, buildApplication(link, false), "admin", "platform");
                assertHolder(app, true);
            }
            for (String target : List.of("applications/platform/hidden-app", "routers/platform/hidden-router", "aliases/platform/hidden-alias")) {
                String link = new JsonObject(buildLink(variant)).put("target", new JsonObject().put("url", target)).encode();
                String app = putApplication("group-holder-" + variant, buildApplication(link, false), "admin", "platform");
                String called = target.substring(target.lastIndexOf('/') + 1);
                AtomicInteger holderInvoked = new AtomicInteger();
                AtomicInteger targetInvoked = new AtomicInteger();
                try (TestWebServer server = new TestWebServer(PORT, request -> {
                    if (request.getPath().equals("/chat/completions")) {
                        holderInvoked.incrementAndGet();
                        verify(callTarget(called, request.getHeader("Api-Key")), 200);
                        assertPlain(callTarget("hidden-model", request.getHeader("Api-Key")));
                    } else {
                        targetInvoked.incrementAndGet();
                    }
                    return completion();
                })) {
                    verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
                    assertPlain(sendAs(HttpMethod.POST, "/openai/deployments/" + called + "/chat/completions", CHAT, "user"));
                }
                assertEquals(1, holderInvoked.get());
                assertEquals(1, targetInvoked.get());
            }
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testLegacyLinkAliasBoundary() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            String alias = "aliases/public/linked-alias";
            verify(sendAs(HttpMethod.PUT, "/v1/" + alias,
                    "{\"userRoles\":[],\"target\":{\"path\":\"applications/hidden-app\"}}", "admin"), 200);
            String link = new JsonObject(buildLink(variant)).put("target", new JsonObject().put("url", alias)).encode();
            String app = putApplication("alias-holder-" + variant, buildApplication(link, false), "admin", "platform");
            AtomicInteger holderInvoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                if (request.getPath().equals("/chat/completions")) {
                    holderInvoked.incrementAndGet();
                    verify(callTarget(alias, request.getHeader("Api-Key")), 200);
                    assertPlain(callTarget("hidden-app", request.getHeader("Api-Key")));
                }
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
            }
            assertEquals(1, holderInvoked.get());
            verify(sendAs(HttpMethod.PUT, "/v1/" + alias,
                    "{\"presentAs\":\"toolset\",\"userRoles\":[],\"target\":{\"path\":\"applications/hidden-app\"}}", "admin"), 200);
            invoke(app, "user", key -> assertPlain(callTarget(alias, key)));
        }
    }

    @Test
    void testStarAccessCaps() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        String other = putApplication("other", buildApplication("", false), "user", userBucket);
        String toolset = "/v1/toolsets/" + userBucket + "/tools";
        verify(sendAs(HttpMethod.PUT, toolset, TOOLSET_CREATE_REQEUST_BODY, "user"), 200);
        for (int variant = 0; variant < VALUES.size(); variant++) {
            JsonObject entry = new JsonObject(new Row(1, "*", variant).buildEntry(false));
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
            String rw = putApplication("rw-cap-" + variant, buildApplication(new Row(1, "*", variant).buildEntry(false), false), "user", userBucket);
            consent(rw, "*", "[\"read\",\"write\"]", "user");
            invoke(rw, "user", key -> {
                verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
                assertPlain(send(HttpMethod.PUT, "/v1/" + other, null, buildApplication("", false), "api-key", key));
                assertPlain(send(HttpMethod.PUT, toolset, null, TOOLSET_CREATE_REQEUST_BODY, "api-key", key));
            });
        }
    }

    @Test
    void testAskabilityFailsClosed() throws Exception {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        Row row = rows().get(10);
        String app = putApplication("askability", buildApplication(row.buildEntry(false), false), "user", userBucket);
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
    void testApprovalBindingAfterLegacyPropertyDiscard() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (int variant = 0; variant < VALUES.size(); variant++) {
            String first = new Row(9, REPORTS, 0).buildEntry(false);
            String second = new JsonObject(first).put("link_id", "outside").put("target", new JsonObject().put("url", "files/{current-user}/outside/")).encode();
            String app = putApplication("approval-" + variant, buildApplication(first + "," + second, false), "admin", "public");
            approve(app);
            String legacy = new Row(9, REPORTS, variant).buildEntry(false);
            verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(legacy + "," + second, false), "admin"), 200);
            assertTrue(statusOf(app, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
            invoke(app, "user", key -> verify(readWithKey(file, key), 200, "original"));
            List<String> edits = List.of(
                    new JsonObject(legacy).put("target", new JsonObject().put("url", "files/{current-user}/changed/")).encode() + "," + second,
                    new JsonObject(legacy).put("access", new JsonArray().add("read")).encode() + "," + second,
                    second + "," + legacy);
            for (String edit : edits) {
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(legacy + "," + second, false), "admin"), 200);
                approve(app);
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(edit, false), "admin"), 200);
                assertFalse(statusOf(app, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
                invoke(app, "user", key -> {
                    assertEquals(Set.of(), apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().keySet());
                    assertCoded(readWithKey(file, key), app);
                });
            }
        }
    }

    @Test
    @DialConfigLocation(LINKS)
    void testApprovalOfMixedRequestAndLinkLists() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (int variant = 0; variant < VALUES.size(); variant++) {
            Row row = new Row(9 + variant, REPORTS, variant);
            String app = putApplication("mixed-" + variant, buildApplication(row.buildEntry(false) + "," + buildLink(variant), false), "admin", "platform");
            String id = deploymentId(app);
            String reviewed = new JsonObject().put("resources", new JsonArray().add(new JsonObject().put("url", REPORTS)
                    .put("access", new JsonArray().add("READ").add("WRITE")))).encode();
            verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + id, reviewed, "admin"), 200);
            assertStatus(statusOf(id, "user").getJsonObject("resourceConsentStatus"), row, true, Set.of(), Set.of("READ", "WRITE"));
            AtomicInteger holders = new AtomicInteger();
            AtomicInteger targets = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                if (request.getPath().equals("/hidden/chat/completions")) {
                    targets.incrementAndGet();
                } else {
                    holders.incrementAndGet();
                    String key = request.getHeader("Api-Key");
                    assertGrant(key, row, userBucket, Coverage.ADMIN);
                    verify(readWithKey(file, key), 200, "original");
                    verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
                    verify(callTarget("hidden-model", key), 200);
                }
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + id + "/chat/completions", CHAT, "user"), 200);
            }
            assertEquals(1, holders.get());
            assertEquals(1, targets.get());
            JsonObject changed = new JsonObject(row.buildEntry(false)).put("target", new JsonObject().put("url", "files/{current-user}/changed/"));
            verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(changed.encode() + "," + buildLink(variant), false), "admin"), 200);
            assertFalse(statusOf(id, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
            invoke(app, "user", key -> {
                assertGrant(key, row, userBucket, Coverage.NONE);
                assertCoded(readWithKey(file, key), id);
            });
        }
    }

    @Test
    void testConsentIdentityBinding() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (Row row : rows()) {
            time += 1000;
            String app = putApplication("identity-" + row.id(), buildApplication(row.buildEntry(false), false), "user", userBucket);
            String other = putApplication("other-identity-" + row.id(), buildApplication(row.buildEntry(false), false), "user", userBucket);
            consent(app, "*", "[\"read\"]", "user");
            invoke(app, "user", key -> verify(readWithKey(file, key), 200, "original"));
            invoke(other, "user", key -> assertCoded(readWithKey(file, key), other));
            verify(sendAs(HttpMethod.DELETE, "/v1/" + app, "", "user"), 200);
            time += 1000;
            putApplication("identity-" + row.id(), buildApplication(row.buildEntry(false), false), "user", userBucket);
            invoke(app, "user", key -> assertCoded(readWithKey(file, key), app));
        }
    }

    @Test
    void testPendingStarRevocationAndCallRights() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (Row row : rows()) {
            String app = putApplication("revoke-" + row.id(), buildApplication(row.buildEntry(false), false), "admin", "platform");
            String id = deploymentId(app);
            consent(id, "*", "[\"read\"]", "user");
            invoke(app, "user", key -> {
                assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).isPendingStar());
                assertFalse(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().containsKey("*"));
                verify(readWithKey(file, key), 200, "original");
                verify(sendAs(HttpMethod.DELETE, "/v1/consent/" + id, "", "user"), 200);
                assertCoded(readWithKey(file, key), id);
                consent(id, "*", "[\"read\"]", "user");
                verify(readWithKey(file, key), 200, "original");
                JsonObject restricted = new JsonObject(buildApplication(row.buildEntry(false), false)).put("userRoles", new JsonArray());
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, restricted.encode(), "admin"), 200);
                assertPlain(readWithKey(file, key));
            });
        }
    }

    @Test
    void testNoUserCannotAskAndDeploymentConsentRemainsSeparate() {
        Mockito.when(validator.extractClaims("project-only")).thenReturn(io.vertx.core.Future.succeededFuture(
                new ExtractedClaims(null, List.of("user"), "project-only", ProxyUtil.MAPPER.createObjectNode(), "project-only", null, null, true)));
        for (String caller : List.of("proxyKey1", "project-only")) {
            String callerBucket = bucketOf(caller);
            String file = "/v1/files/" + callerBucket + "/reports/first.txt";
            createFile(file, caller);
            for (Row row : rows()) {
                String app = putApplication("no-user-" + caller + "-" + row.id(), buildApplication(row.buildEntry(false), false), "admin", "public");
                invoke(app, caller, key -> {
                    assertGrant(key, row, callerBucket, Coverage.NONE);
                    assertPlain(readWithKey(file, key));
                    verify(sendAs(HttpMethod.POST, "/v1/consent/" + app, "{\"resourceConsent\":{\"entries\":[{\"url\":\"*\",\"access\":[\"read\"]}]}}", caller), 403);
                });
            }
        }
        Row row = rows().get(10);
        JsonObject secured = new JsonObject(buildApplication(row.buildEntry(false), false)).put("features", new JsonObject().put("consentRequired", true));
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
        for (Row row : rows()) {
            JsonObject body = new JsonObject(buildApplication(row.buildEntry(false), false)).put("userRoles", new JsonArray());
            String app = putApplication("alias-target-" + row.id(), body.encode(), "admin", "platform");
            String alias = "aliases/public/stable-" + row.id();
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
        try (TestWebServer server = new TestWebServer(PORT, request -> {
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
        })) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, "user"), 200);
            assertPlain(sendAs(HttpMethod.POST, "/openai/deployments/hidden-model/chat/completions", CHAT, "user"));
        }
        assertEquals(1, holders.get(), app);
        assertEquals(granted ? 1 : 0, targets.get(), app + ": exact READ only");
    }

    private Response callTarget(String target, String key) {
        return send(HttpMethod.POST, "/openai/deployments/" + target + "/chat/completions", null, CHAT, "api-key", key, "Content-Type", "application/json");
    }

    private static String buildLink(int variant) {
        return "{\"kind\":\"dial.resourceLink\",\"link_id\":\"link\",\"target\":{\"url\":\"models/platform/hidden-model\"},"
                + "\"delegate\":true,\"access\":[\"read\"]" + buildLegacyProperty(variant) + "}";
    }

    private static String buildRouter(JsonArray links, boolean decision) {
        JsonObject router = new JsonObject().put("baseUrl", "http://localhost:" + PORT)
                .put("interfaces", new JsonObject().put("openaiChatCompletions", new JsonObject())).put("resource_dependencies", links);
        if (decision) {
            router.put("mode", "decision");
        }
        return router.encode();
    }

    private static List<JsonArray> buildInvalidLinks(int variant) {
        JsonObject valid = new JsonObject(buildLink(variant));
        List<JsonArray> invalid = new ArrayList<>();
        for (String target : List.of("*", "files/public/policies/", "models/platform/hidden-model/child", "models/{current-user}/hidden-model",
                "models/public/hidden-model", "models/platform/%GG", " models/platform/hidden-model", "models/platform/hidden-model ",
                "toolsets/platform/search", "applications/public/some-app", "aliases/platform/")) {
            invalid.add(new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", target))));
        }
        for (JsonArray access : List.of(new JsonArray(), new JsonArray().add("write"), new JsonArray().add("share"),
                new JsonArray().add("read").add("write"), new JsonArray().add("bogus"))) {
            invalid.add(new JsonArray().add(valid.copy().put("access", access)));
        }
        JsonObject missingTarget = valid.copy();
        missingTarget.remove("target");
        invalid.add(new JsonArray().add(missingTarget));
        invalid.add(new JsonArray().add(valid.copy().putNull("target")));
        // Without delegate, the model target is still invalid as an ordinary resource request.
        JsonObject missingDelegate = valid.copy();
        missingDelegate.remove("delegate");
        invalid.add(new JsonArray().add(missingDelegate));
        invalid.add(new JsonArray().add(valid.copy().putNull("delegate")));
        invalid.add(new JsonArray().add(valid.copy().putNull("access")));
        invalid.add(new JsonArray().add(valid.copy().putNull("kind")));
        invalid.add(new JsonArray().add(valid.copy().put("kind", "wrong")));
        invalid.add(new JsonArray().add(valid.copy().putNull("link_id")));
        invalid.add(new JsonArray().add(valid.copy().put("link_id", " ")));
        invalid.add(new JsonArray().add(valid.copy().put("delegate", false)));
        invalid.add(new JsonArray().add(valid.copy().put("delegate", "invalid")));
        invalid.add(new JsonArray().add(valid.copy()).add(valid.copy()));
        invalid.add(new JsonArray().addNull());
        JsonArray tooMany = new JsonArray();
        for (int i = 0; i < 101; i++) {
            tooMany.add(valid.copy().put("link_id", "link-" + i));
        }
        invalid.add(tooMany);
        return invalid;
    }

    private static List<JsonArray> buildUndelegatedRequests(int variant) {
        JsonObject request = new JsonObject(buildLink(variant))
                .put("target", new JsonObject().put("url", "files/public/policies/"));
        request.remove("delegate");
        return List.of(new JsonArray().add(request), new JsonArray().add(request.copy().putNull("delegate")));
    }

    private void assertInvalidRouterConfig(JsonArray links) throws Exception {
        Path file = configDirectory.resolve("legacy-dependency-removal-invalid-router.json");
        Files.writeString(file, "{\"routers\":{\"invalid\":" + buildRouter(links, false) + "}}");
        JsonObject settings = new JsonObject().put("files", new JsonArray().add(file.toString())).put("reload", 60000L);
        Exception error = assertThrows(Exception.class, () -> new FileConfigStore(dial.getProxy().getVertx(), settings, null,
                PluginRegistry.EMPTY, List.of()).get());
        String message = error.toString();
        for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
            message += " " + cause;
        }
        assertTrue(message.contains("Invalid resource dependencies") || message.contains("Cannot deserialize"), message);
    }
}
