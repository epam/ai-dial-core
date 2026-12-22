package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ProxyUtil;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each ingress invokes an origin; every resource probe uses its live, actually issued key. */
class ResourceDependencyLegacyRuntimeApiTest extends ResourceDependencyLegacySupport {

    private record Ingress(String path, String body, String response) {
    }

    private static List<Ingress> ingresses(String app) {
        String chat = new JsonObject(CHAT).put("model", app).encode();
        String responses = "{\"id\":\"resp_legacy\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
        String messages = "{\"id\":\"msg_legacy\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[],"
                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
        String responseBody = new JsonObject().put("model", app).put("input", "hi").encode();
        String messageBody = new JsonObject(chat).put("max_tokens", 10).encode();
        return List.of(
                new Ingress("/openai/deployments/" + app + "/chat/completions", CHAT, COMPLETION),
                new Ingress("/openai/deployments/" + app + "/completions", "{\"prompt\":\"hi\",\"max_tokens\":10}",
                        "{\"id\":\"cmpl_legacy\",\"object\":\"text_completion\",\"choices\":[],\"usage\":{\"total_tokens\":2}}"),
                new Ingress("/openai/deployments/" + app + "/embeddings", "{\"input\":\"hi\"}",
                        "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[0.1]}],\"usage\":{\"total_tokens\":1}}"),
                new Ingress("/openai/v1/chat/completions", chat, COMPLETION),
                new Ingress("/openai/v1/responses", responseBody, responses),
                new Ingress("/openai/responses", responseBody, responses),
                new Ingress("/anthropic/v1/messages", messageBody, messages),
                new Ingress("/anthropic/v1/messages/count_tokens", messageBody, "{\"input_tokens\":1}"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testLegacyConfigFileDependencyRuntimeParity() {
        for (Row row : rows()) {
            for (String spelling : List.of("snake", "camel")) {
                String app = spelling + "-" + row.id();
                Response configured = sendAs(HttpMethod.GET, "/v1/admin/config/file/applications/" + app, "", "admin");
                verify(configured, 200);
                assertDiscarded(new JsonObject(configured.body()), row);
                verify(sendAs(HttpMethod.GET, "/v1/applications/platform/" + app, "", "admin"), 404);
                for (String caller : List.of("user", "proxyKey1")) {
                    String callerBucket = bucketOf(caller);
                    String file = "/v1/files/" + callerBucket + "/reports/first.txt";
                    createFile(file, caller);
                    for (boolean covered : List.of(false, true)) {
                        if (covered) {
                            verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + app,
                                    new JsonObject().put("resources", new JsonArray().add(new JsonObject()
                                            .put("url", row.target()).put("access", new JsonArray().add("READ").add("WRITE")))).encode(), "admin"), 200);
                        } else {
                            verify(sendAs(HttpMethod.DELETE, "/v1/admin-consent/" + app, "", "admin"), 200);
                        }
                        invoke(app, caller, key -> probeGrantAndBoundaries(key, row, caller, callerBucket, file,
                                covered ? Coverage.ADMIN : Coverage.NONE));
                    }
                }
            }
        }
    }

    @Test
    void testLegacyDependencyInvocationParity() {
        for (Row row : rows()) {
            for (String caller : List.of("user", "proxyKey1")) {
                String callerBucket = bucketOf(caller);
                String file = "/v1/files/" + callerBucket + "/reports/first.txt";
                createFile(file, caller);
                for (String coverage : caller.equals("user") ? List.of("none", "admin", "user") : List.of("none", "admin")) {
                    boolean covered = !coverage.equals("none");
                    Coverage expectedCoverage = coverage.equals("admin") ? Coverage.ADMIN : coverage.equals("user") ? Coverage.USER : Coverage.NONE;
                    String app = putApplication("ingress-" + row.id() + "-" + caller + "-" + coverage,
                            buildApplication(row.buildEntry(false), false), "admin", "public");
                    if (coverage.equals("admin")) {
                        approve(app);
                    } else if (coverage.equals("user")) {
                        consent(app, row.target(), "[\"read\",\"write\"]", "user");
                    }
                    for (Ingress ingress : ingresses(app)) {
                        AtomicInteger invoked = new AtomicInteger();
                        try (TestWebServer server = new TestWebServer(PORT, request -> {
                            invoked.incrementAndGet();
                            assertEquals("POST", request.getMethod());
                            String key = request.getHeader("Api-Key");
                            assertNotNull(key, ingress.path());
                            probeGrantAndBoundaries(key, row, caller, callerBucket, file, expectedCoverage);
                            return TestWebServer.createResponse(200, ingress.response(), "Content-Type", "application/json");
                        })) {
                            Response response = sendAs(HttpMethod.POST, ingress.path(), ingress.body(), caller);
                            verify(response, 200);
                            assertFalse(response.body().contains("resource_consent_required"));
                        }
                        assertEquals(1, invoked.get(), row.id() + " " + ingress.path() + " " + caller + " covered=" + covered);
                    }
                    assertDiscarded(readApplication(app, "admin"), row);
                    assertStatus(statusOf(app, "user").getJsonObject("resourceConsentStatus"), row, coverage.equals("admin"),
                            coverage.equals("user") ? Set.of("READ", "WRITE") : Set.of(),
                            covered ? Set.of("READ", "WRITE") : Set.of());
                }
            }
        }
    }

    @Test
    void testLegacyMcpDependencyParity() {
        for (Row row : rows()) {
            for (String caller : List.of("user", "proxyKey1")) {
                String callerBucket = bucketOf(caller);
                String file = "/v1/files/" + callerBucket + "/reports/first.txt";
                createFile(file, caller);
                for (String coverage : caller.equals("user") ? List.of("none", "admin", "user") : List.of("none", "admin")) {
                    boolean covered = !coverage.equals("none");
                    Coverage expectedCoverage = coverage.equals("admin") ? Coverage.ADMIN : coverage.equals("user") ? Coverage.USER : Coverage.NONE;
                    String app = putApplication("mcp-" + row.id() + "-" + caller + "-" + coverage,
                            buildApplication(row.buildEntry(false), false), "admin", "public");
                    if (coverage.equals("admin")) {
                        approve(app);
                    } else if (coverage.equals("user")) {
                        consent(app, row.target(), "[\"read\",\"write\"]", "user");
                    }
                    AtomicInteger invoked = new AtomicInteger();
                    AtomicReference<String> firstKey = new AtomicReference<>();
                    try (TestWebServer server = new TestWebServer(PORT, request -> {
                        String key = request.getHeader("Api-Key");
                        assertNotNull(key);
                        probeGrantAndBoundaries(key, row, caller, callerBucket, file, expectedCoverage);
                        if (invoked.getAndIncrement() == 0) {
                            firstKey.set(key);
                            assertEquals("/mcp", request.getPath());
                            return TestWebServer.createResponse(307, "", "Location", "http://localhost:" + PORT + "/mcp/");
                        }
                        assertEquals("/mcp/", request.getPath());
                        assertEquals(firstKey.get(), key, "redirect must retain the exact running key");
                        return TestWebServer.createResponse(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", "Content-Type", "application/json");
                    })) {
                        verify(sendAs(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", caller), 200);
                    }
                    assertEquals(2, invoked.get(), row.id() + " " + caller + " " + covered);
                }
            }
        }
    }

    @Test
    void testMcpWithoutForwardingHasNoKey() {
        for (Row row : rows()) {
            for (String caller : List.of("user", "proxyKey1")) {
                for (boolean covered : List.of(false, true)) {
                    JsonObject body = new JsonObject(buildApplication(row.buildEntry(false), false));
                    body.getJsonObject("mcp").put("forwardPerRequestKey", false);
                    String app = putApplication("no-key-" + row.id() + "-" + caller + "-" + covered, body.encode(), "admin", "public");
                    if (covered) {
                        approve(app);
                    }
                    AtomicInteger invoked = new AtomicInteger();
                    try (TestWebServer server = new TestWebServer(PORT, request -> {
                        invoked.incrementAndGet();
                        assertNull(request.getHeader("Api-Key"), "no fabricated key/grants/resource probe for forwarding-off");
                        return TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json");
                    })) {
                        verify(sendAs(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", "{\"payload\":\"hi\"}", caller), 200);
                    }
                    assertEquals(1, invoked.get(), row.id());
                }
            }
        }
    }

    @Test
    void testMcpNonObjectJsonSkipsResolution() {
        for (String body : List.of("null", "[]", "[{}]", "true", "1", "\"text\"")) {
            Row row = rows().get(10);
            String app = putApplication("mcp-non-object", buildApplication(row.buildEntry(false), false), "admin", "public");
            approve(app);
            AtomicInteger invoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                invoked.incrementAndGet();
                String key = request.getHeader("Api-Key");
                assertNotNull(key);
                assertGrant(key, row, bucketOf("user"), Coverage.NONE);
                return TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json");
            })) {
                verify(sendAs(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", body, "user"), 200);
            }
            assertEquals(1, invoked.get());
        }
    }

    @Test
    void testMcpNonJsonSkipsResolutionAndMalformedJsonStillFails() {
        for (Row row : rows()) {
            String app = putApplication("mcp-body-" + row.id(), buildApplication(row.buildEntry(false), false), "admin", "public");
            approve(app);
            AtomicInteger invoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(PORT, request -> {
                invoked.incrementAndGet();
                String key = request.getHeader("Api-Key");
                assertNotNull(key);
                assertGrant(key, row, bucketOf("user"), Coverage.NONE);
                assertEquals("plain body", request.getBody().readUtf8());
                return TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json");
            })) {
                verify(send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "plain body",
                        "authorization", "user", "Content-Type", "text/plain"), 200);
                verify(sendAs(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", "{", "user"), 400);
            }
            assertEquals(1, invoked.get(), "malformed JSON must not invoke the origin; non-JSON must");
        }
    }

    @Test
    void testLegacyDependencyConsentStatusParity() {
        String userBucket = bucketOf("user");
        for (Row row : rows()) {
            String app = putApplication("status-" + row.id(), buildApplication(row.buildEntry(false), false), "admin", "public");
            String alias = "aliases/public/status-" + row.id();
            putAlias(alias, app, "user");
            String chain = putApplication("status-chain-" + row.id(), new JsonObject(buildApplication("", false))
                    .put("dependencies", new JsonArray().add(alias)).encode(), "user", userBucket);
            JsonObject absentStatus = null;
            for (int phase = 0; phase < 4; phase++) {
                if (phase == 1) {
                    approve(app);
                } else if (phase == 2) {
                    verify(sendAs(HttpMethod.DELETE, "/v1/admin-consent/" + app, "", "admin"), 200);
                    consent(app, row.target(), "[\"read\",\"write\"]", "user");
                } else if (phase == 3) {
                    approve(app);
                }
                Set<String> consented = phase < 2 ? Set.of() : Set.of("READ", "WRITE");
                Set<String> covered = phase == 0 ? Set.of() : Set.of("READ", "WRITE");
                JsonObject direct = statusOf(app, "user");
                assertTrue(direct.getBoolean("accepted"));
                assertEquals(row.target(), direct.getJsonObject("consent").getJsonArray("resources").getJsonObject(0).getString("url"));
                JsonObject own = direct.getJsonObject("resourceConsentStatus");
                assertStatus(own, row, phase == 1 || phase == 3, consented, covered);
                if (phase == 0) {
                    absentStatus = own.copy();
                }
                JsonObject aliased = statusOf(alias, "user").getJsonObject("resourceConsentStatus");
                assertStatus(aliased, row, phase == 1 || phase == 3, consented, covered);
                JsonObject dependency = statusOf(chain, "user").getJsonObject("dependencyResourceConsentStatus").getJsonObject(alias);
                assertNotNull(dependency);
                assertEquals(app, dependency.remove("application"));
                assertEquals(aliased, dependency, "chain status preserves alias key and target identity");
            }
            assertNotNull(absentStatus);
            assertDiscarded(readApplication(app, "admin"), row);
        }
    }

    @Test
    void testLegacyDependencyResourceAccessParity() {
        String userBucket = bucketOf("user");
        String direct = "/v1/files/" + userBucket + "/reports/first.txt";
        String nested = "/v1/files/" + userBucket + "/reports/current/first.txt";
        String project = "/v2/projects/" + userBucket + "/first-project/files/readme.md";
        createFile(direct, "user");
        createFile(nested, "user");
        createFile("/v2/projects/" + userBucket + "/first-project", "user");
        createFile("/v1/projects/" + userBucket + "/first-project/files/readme.md", "user");
        verify(sendAs(HttpMethod.GET, project, "", "user"), 200, "original");
        String foreign = "/v1/files/" + bucketOf("admin") + "/private.txt";
        createFile(foreign, "admin");
        for (Row row : rows()) {
            String app = putApplication("resource-" + row.id(), buildApplication(row.buildEntry(false), false), "user", userBucket);
            invoke(app, "user", key -> {
                assertGrant(key, row, userBucket, Coverage.NONE);
                assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).isPendingStar());
                for (String file : List.of(direct, nested, project)) {
                    assertCoded(readWithKey(file, key), app);
                }
                assertPlain(readWithKey(foreign, key));
                assertStatus(statusOf(app, "user").getJsonObject("resourceConsentStatus"), row, false, Set.of(), Set.of());
                consent(app, "*", "[\"read\",\"write\"]", "user");
                for (String file : List.of(direct, nested, project)) {
                    verify(readWithKey(file, key), 200, "original");
                    String writePath = file.equals(project) ? "/v1/projects/" + userBucket + "/first-project/files/readme.md" : file;
                    verify(upload(HttpMethod.PUT, writePath, null, "original", "api-key", key), 200);
                }
                assertPlain(readWithKey(foreign, key));
                assertGrant(key, row, userBucket, Coverage.NONE); // consent changed after issue; no grant is baked retroactively
                JsonArray entries = statusOf(app, "user").getJsonObject("resourceConsentStatus").getJsonArray("entries");
                JsonObject star = entries.stream().map(JsonObject.class::cast).filter(entry -> "*".equals(entry.getString("url"))).findFirst().orElseThrow();
                assertEquals(Set.of("READ", "WRITE"), Set.copyOf(star.getJsonArray("consented").getList()));
                assertEquals(Set.of("READ", "WRITE"), Set.copyOf(star.getJsonArray("covered").getList()));
            });
        }
        JsonObject noList = new JsonObject(buildApplication("", false));
        noList.remove("resource_dependencies");
        String plain = putApplication("no-list-project", noList.encode(), "user", userBucket);
        assertFalse(statusOf(plain, "user").getJsonObject("consent").containsKey("resources"));
        invoke(plain, "user", key -> {
            assertCoded(readWithKey(project, key), plain);
            consent(plain, "*", "[\"read\"]", "user");
            verify(readWithKey(project, key), 200, "original");
        });
    }

    @Test
    void testChainedUnreachableEntryCannotInheritCallerGrant() {
        String target = "files/" + bucketOf("admin") + "/secret.txt";
        createFile("/v1/" + target, "admin");
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (String caller : List.of("user", "proxyKey1")) {
                for (boolean mcp : List.of(false, true)) {
                    String suffix = variant + "-" + caller + "-" + mcp;
                    String entry = new JsonObject(new Row(9, REPORTS, variant).buildEntry(false))
                            .put("target", new JsonObject().put("url", target)).encode();
                    String callee = putApplication("unreachable-b-" + suffix, buildApplication(entry, false), "admin", "public");
                    approve(callee);
                    JsonObject firstBody = new JsonObject(buildApplication("", false));
                    firstBody.getJsonObject("interfaces").getJsonObject("openaiChatCompletions").getJsonObject("overridePaths")
                            .put("postAzureOpenaiChatCompletions", "/first/chat/completions");
                    firstBody.put("dependencies", new JsonArray().add(callee));
                    String first = putApplication("unreachable-a-" + suffix, firstBody.encode(), "admin", "public");
                    AtomicInteger firstInvoked = new AtomicInteger();
                    AtomicInteger calleeInvoked = new AtomicInteger();
                    try (TestWebServer server = new TestWebServer(PORT)) {
                        server.map(HttpMethod.POST, "/first/chat/completions", request -> {
                            firstInvoked.incrementAndGet();
                            String key = request.getHeader("Api-Key");
                            // Instrument the genuine A key, not a fabricated root call; B must judge the original initiator.
                            apiKeyStore.updatePerRequestApiKey(key, json -> {
                                ApiKeyData data = ProxyUtil.convertToObject(json, ApiKeyData.class);
                                data.grant(target, READ_WRITE);
                                return ProxyUtil.convertToString(data);
                            });
                            verify(readWithKey("/v1/" + target, key), 200, "original");
                            String path = mcp ? "/v1/deployments/" + callee + "/mcp" : "/openai/deployments/" + callee + "/chat/completions";
                            verify(send(HttpMethod.POST, path, null, CHAT, "api-key", key, "Content-Type", "application/json"), 200);
                            return completion();
                        });
                        server.map(HttpMethod.POST, mcp ? "/mcp" : "/chat/completions", request -> {
                            calleeInvoked.incrementAndGet();
                            String key = request.getHeader("Api-Key");
                            assertEquals(Set.of(), apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().keySet());
                            assertPlain(readWithKey("/v1/" + target, key));
                            assertPlain(upload(HttpMethod.PUT, "/v1/" + target, null, "changed", "api-key", key));
                            if (caller.equals("user")) {
                                consent(callee, "*", "[\"read\",\"write\"]", "user");
                                assertPlain(readWithKey("/v1/" + target, key));
                            }
                            return mcp ? TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json") : completion();
                        });
                        verify(sendAs(HttpMethod.POST, "/openai/deployments/" + first + "/chat/completions", CHAT, caller), 200);
                    }
                    assertEquals(1, firstInvoked.get());
                    assertEquals(1, calleeInvoked.get());
                }
            }
        }
    }

    @Test
    void testWiderConsentDuringCall() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (Row row : rows()) {
            String app = putApplication("wider-" + row.id(), buildApplication(row.buildEntry(false), false), "user", userBucket);
            consent(app, "*", "[\"read\"]", "user");
            invoke(app, "user", key -> {
                assertGrant(key, row, userBucket, Coverage.NONE);
                verify(readWithKey(file, key), 200, "original");
                assertCoded(upload(HttpMethod.PUT, file, null, "original", "api-key", key), app);
                consent(app, "*", "[\"read\",\"write\"]", "user");
                verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
                verify(readWithKey(file, key), 200, "original");
                assertGrant(key, row, userBucket, Coverage.NONE);
            });
        }
    }

    @Test
    void testLegacyChainedDependencyParity() {
        for (Row row : rows()) {
            for (String caller : List.of("user", "proxyKey1")) {
                String callerBucket = bucketOf(caller);
                String file = "/v1/files/" + callerBucket + "/reports/first.txt";
                createFile(file, caller);
                for (boolean mcp : List.of(false, true)) {
                    for (boolean covered : List.of(false, true)) {
                        String suffix = row.id() + "-" + caller + "-" + covered + "-" + mcp;
                        String callee = putApplication("callee-" + suffix, buildApplication(row.buildEntry(false), false), "admin", "public");
                        JsonObject firstBody = new JsonObject(buildApplication(new Row(1, "*", 0).buildEntry(false), false));
                        firstBody.put("endpoint", "http://localhost:" + PORT + "/first/chat/completions");
                        firstBody.getJsonObject("interfaces").getJsonObject("openaiChatCompletions").getJsonObject("overridePaths")
                                .put("postAzureOpenaiChatCompletions", "/first/chat/completions");
                        firstBody.put("dependencies", new JsonArray().add(callee));
                        String first = putApplication("first-" + suffix, firstBody.encode(), "admin", "public");
                        approve(first);
                        if (covered) {
                            approve(callee);
                        }
                        AtomicInteger firstInvoked = new AtomicInteger();
                        AtomicInteger calleeInvoked = new AtomicInteger();
                        AtomicReference<String> outerKey = new AtomicReference<>();
                        try (TestWebServer server = new TestWebServer(PORT)) {
                            server.map(HttpMethod.POST, "/first/chat/completions", request -> {
                                firstInvoked.incrementAndGet();
                                outerKey.set(request.getHeader("Api-Key"));
                                verify(readWithKey(file, outerKey.get()), 200, "original");
                                String path = mcp ? "/v1/deployments/" + callee + "/mcp" : "/openai/deployments/" + callee + "/chat/completions";
                                String body = mcp ? "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}" : CHAT;
                                verify(send(HttpMethod.POST, path, null, body, "api-key", outerKey.get(), "Content-Type", "application/json"), 200);
                                return completion();
                            });
                            server.map(HttpMethod.POST, mcp ? "/mcp" : "/chat/completions", request -> {
                                calleeInvoked.incrementAndGet();
                                String key = request.getHeader("Api-Key");
                                assertNotNull(key);
                                assertFalse(key.equals(outerKey.get()), "B must get its own resolved key");
                                probeGrantAndBoundaries(key, row, caller, callerBucket, file, covered ? Coverage.ADMIN : Coverage.NONE);
                                if (!covered && caller.equals("user")) {
                                    consent(first, "*", "[\"read\",\"write\"]", "user");
                                    assertCoded(readWithKey(file, key), callee); // A's consent cannot cover B
                                    consent(callee, "*", "[\"read\",\"write\"]", "user");
                                    verify(readWithKey(file, key), 200, "original");
                                }
                                return mcp ? TestWebServer.createResponse(200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
                                        "Content-Type", "application/json") : completion();
                            });
                            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + first + "/chat/completions", CHAT, caller), 200);
                        }
                        assertEquals(1, firstInvoked.get());
                        assertEquals(1, calleeInvoked.get(), "denial must not become A's propagated grant");
                    }
                }
            }
        }
    }

    void putAlias(String alias, String app, String role) {
        verify(sendAs(HttpMethod.PUT, "/v1/" + alias, new JsonObject().put("userRoles", new JsonArray().add(role))
                .put("target", new JsonObject().put("path", app)).encode(), "admin"), 200);
    }

    private void probeGrantAndBoundaries(String key, Row row, String caller, String callerBucket, String file, Coverage coverage) {
        assertGrant(key, row, callerBucket, coverage);
        boolean covered = coverage != Coverage.NONE;
        Response read = readWithKey(file, key);
        Response write = upload(HttpMethod.PUT, file, null, "original", "api-key", key);
        if (covered) {
            verify(read, 200, "original");
            verify(write, 200);
        } else if (caller.equals("user")) {
            assertCoded(read, apiKeyStore.getPerRequestKeyDataOnMaster(key).getSourceDeployment());
            verify(write, 403);
        } else {
            assertPlain(read);
            assertPlain(write);
        }
        String outside = "/v1/files/" + callerBucket + "/outside.txt";
        createFile(outside, caller);
        if (covered && row.isStar()) {
            verify(readWithKey(outside, key), 200, "original");
        } else {
            verify(readWithKey(outside, key), 403);
        }
        String foreign = "/v1/files/" + bucketOf("admin") + "/private.txt";
        createFile(foreign, "admin");
        assertPlain(readWithKey(foreign, key));
    }
}
