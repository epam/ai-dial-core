package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end resolution scenarios: consented grants and denied entries without stopping the origin,
 * content binding on declaration change, the initiator's
 * reach, an interceptor-protected app, and the audit fields. Scenarios run on the chat-completions
 * path; the consented and unconsented flows also on Anthropic Messages (count_tokens
 * included) and the Responses API.
 */
public class ResourceDependencyApiTest extends ResourceBaseTest {

    private static final String PROMPT_BODY =
            "{\"id\":\"prompt-by-app\",\"folderId\":\"dep-smoke/\",\"name\":\"prompt-by-app\",\"content\":\"app content\"}";

    @Test
    @DialConfigLocation("dial-config/ignored-required.json")
    void testConfigFileDependencySpellings() {
        String file = "/v1/files/public/folder/first.txt";
        verify(upload(HttpMethod.PUT, file, null, "file", "authorization", "admin"), 200);
        for (String app : List.of("camel-dependencies", "snake-dependencies")) {
            verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null,
                    "{\"resources\":[{\"url\":\"files/public/folder/\",\"access\":[\"READ\"]}]}", "authorization", "admin"), 200);
            AtomicReference<Response> read = new AtomicReference<>();
            try (TestWebServer server = new TestWebServer(4848, request -> {
                String key = request.getHeader("Api-Key");
                assertNotNull(key);
                assertEquals(Set.of(ResourceAccessType.READ),
                        apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().get("files/public/folder/").permissions());
                read.set(send(HttpMethod.GET, file, null, "", "api-key", key));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            })) {
                verify(send(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
            }
            verify(read.get(), 200, "file");
        }
    }

    @Test
    @DialConfigLocation("dial-config/ignored-required.json")
    void testConfigFileInvalidLinkGrantsNothing() {
        AtomicReference<Response> invocation = new AtomicReference<>();
        AtomicInteger targetHits = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/broken/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
                invocation.set(send(HttpMethod.POST, "/openai/deployments/hidden-model/chat/completions", null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "api-key", key, "Content-Type", "application/json"));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/hidden/chat/completions", request -> {
                targetHits.incrementAndGet();
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/broken-app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }
        verify(invocation.get(), 403);
        assertEquals(0, targetHits.get(), "the individually invalid link never opens the hidden origin");
        assertFalse(invocation.get().body().contains("resource_consent_required"), invocation.get()::body);
    }

    @Test
    void testPlatformDependencyShapeValidation() {
        Response response = putApp("platform/invalid-shape", """
                {"kind":"dial.resourceLink","link_id":"bad","target":{"url":"users/bob/files/f/"},"access":["read"]}""", "authorization", "admin");
        verify(response, 400);
        assertTrue(response.body().startsWith("Invalid resource dependencies"), response::body);
        verify(send(HttpMethod.GET, "/v1/applications/platform/invalid-shape", null, "", "authorization", "admin"), 404);
    }

    @Test
    void testDependencyShapeViolationsOnApplicationAndManifestWrites() {
        JsonObject valid = new JsonObject().put("kind", "dial.resourceLink").put("link_id", "l1")
                .put("target", new JsonObject().put("url", "files/public/f/")).put("access", new JsonArray().add("read"));
        List<JsonArray> invalid = List.of(
                new JsonArray().addNull(),
                new JsonArray().add(valid.copy().put("kind", "dial.resource")),
                new JsonArray().add(valid.copy().put("link_id", "")),
                new JsonArray().add(valid.copy().put("link_id", null)),
                new JsonArray().add(valid.copy()).add(valid.copy()),
                new JsonArray().add(valid.copy().put("target", null)),
                new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", " files/public/f/ "))),
                new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", "users/bob/files/f/"))),
                new JsonArray().add(valid.copy().put("access", new JsonArray())),
                new JsonArray().add(valid.copy().put("access", null)),
                new JsonArray().add(valid.copy().put("access", new JsonArray().add("share"))),
                new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", "applications/public/f/"))
                        .put("access", new JsonArray().add("write"))),
                new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", "toolsets/public/f/"))
                        .put("access", new JsonArray().add("write"))),
                new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", "*")))
                        .add(valid.copy().put("link_id", "l2").put("target", new JsonObject().put("url", "*"))));
        JsonArray tooMany = new JsonArray();
        for (int i = 0; i < 101; i++) {
            tooMany.add(valid.copy().put("link_id", "l" + i));
        }
        List<JsonArray> cases = new ArrayList<>(invalid);
        cases.add(tooMany);
        String authorBucket = bucketOf("admin");
        for (int i = 0; i < cases.size(); i++) {
            JsonObject spec = new JsonObject().put("endpoint", "http://localhost:4849/chat/completions").put("resource_dependencies", cases.get(i));
            for (String application : List.of("applications/" + authorBucket + "/invalid-" + i, "applications/platform/invalid-" + i)) {
                Response write = send(HttpMethod.PUT, "/v1/" + application, null, spec.encode(), "authorization", "admin");
                verify(write, 400);
                assertTrue(write.body().startsWith("Invalid resource dependencies"), write::body);
                verify(send(HttpMethod.GET, "/v1/" + application, null, "", "authorization", "admin"), 404);
            }
            JsonArray manifests = new JsonArray().add(new JsonObject().put("kind", "Application")
                    .put("name", "applications/platform/invalid-manifest-" + i).put("spec", spec));
            for (String path : List.of("/v1/admin/apply", "/v1/admin/validate")) {
                Response response = send(HttpMethod.POST, path, null, new JsonObject().put("precheck", true).put("manifests", manifests).encode(),
                        "authorization", "admin");
                verify(response, 422);
                JsonObject result = new JsonObject(response.body()).getJsonArray("results").getJsonObject(0);
                assertEquals("FAILED", result.getString("status"), response::body);
                assertTrue(result.getString("error").startsWith("Invalid resource dependencies"), response::body);
                verify(send(HttpMethod.GET, "/v1/applications/platform/invalid-manifest-" + i, null, "", "authorization", "admin"), 404);
            }
        }
    }

    private String userBucket() {
        return bucketOf("user");
    }

    private String bucketOf(String authorization) {
        Response response = send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", authorization);
        return new JsonObject(response.body()).getString("bucket");
    }

    private Response putDeclaringApp(String dependenciesJson) {
        return send(HttpMethod.PUT, "/v1/applications/public/dep-e2e-app", null, """
                {
                  "endpoint": "http://localhost:4849/chat/completions",
                  "interfaces": {
                    "anthropicMessages": {"base_url": "http://localhost:4849"},
                    "openaiResponses": {"base_url": "http://localhost:4849"}
                  },
                  "display_name": "Dependency E2E App",
                  "resource_dependencies": [%s]
                }
                """.formatted(dependenciesJson), "authorization", "admin");
    }

    private Response grantConsent() {
        return send(HttpMethod.POST, "/v1/admin-consent/applications/public/dep-e2e-app", null,
                reviewedResources("applications/public/dep-e2e-app"),
                "authorization", "admin");
    }

    /** A chat completion against the declaring app; the upstream exercises the declared target with the app's key. */
    private Response chat(AtomicReference<Integer> targetStatus, String targetPath) {
        try (TestWebServer server = new TestWebServer(4849)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String perRequestKey = request.getHeader("Api-Key");
                assertNotNull(perRequestKey, "the origin is invoked with an issued key");
                Response write = send(HttpMethod.PUT, targetPath, null, PROMPT_BODY, "api-key", perRequestKey);
                targetStatus.set(write.status());
                assertPromptGrant(perRequestKey, targetPath, write.status());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            return send(HttpMethod.POST, "/openai/deployments/applications/public/dep-e2e-app/chat/completions",
                    null, """
                    {"messages":[{"role":"user","content":"how are you?"}]}
                    """, "authorization", "user", "Content-Type", "application/json");
        }
    }

    private static final String REQUIRED_WRITE_PROMPTS = """
            {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
            """;

    private static final String MESSAGES_BODY = """
            {"model": "applications/public/dep-e2e-app", "max_tokens": 10, "messages": [{"role": "user", "content": "hi"}]}""";

    private static final String RESPONSES_BODY = """
            {"model": "applications/public/dep-e2e-app", "input": "hi"}""";

    private static final String COUNT_TOKENS_PATH = "/anthropic/v1/messages/count_tokens";

    private static final List<List<String>> MESSAGES_AND_RESPONSES = List.of(
            List.of("/anthropic/v1/messages", MESSAGES_BODY),
            List.of("/openai/v1/responses", RESPONSES_BODY));

    /** A call to the declaring app through {@code ingressPath}; the upstream exercises the declared target with the app's key. */
    private Response call(String ingressPath, String body, AtomicReference<Integer> targetStatus, String targetPath) {
        return call(ingressPath, body, targetStatus, targetPath, "authorization", "user");
    }

    private Response call(String ingressPath, String body, AtomicReference<Integer> targetStatus, String targetPath, String header, String credential) {
        try (TestWebServer server = new TestWebServer(4849)) {
            server.map(HttpMethod.POST, ingressPath, request -> {
                String key = request.getHeader("Api-Key");
                assertNotNull(key, "each interface invokes the origin with an issued key");
                Response write = send(HttpMethod.PUT, targetPath, null, PROMPT_BODY, "api-key", key);
                targetStatus.set(write.status());
                assertPromptGrant(key, targetPath, write.status());
                String answer = ingressPath.endsWith("count_tokens") ? "{\"input_tokens\":1}"
                        : ingressPath.contains("messages") ? "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
                        + "\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}"
                        : "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"completed\",\"output\":[],"
                        + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
                return TestWebServer.createResponse(200, answer, "Content-Type", "application/json");
            });
            return send(HttpMethod.POST, ingressPath, null, body,
                    header, credential, "Content-Type", "application/json", "anthropic-version", "2023-06-01");
        }
    }

    private void assertPromptGrant(String key, String targetPath, int status) {
        var issued = apiKeyStore.getPerRequestKeyDataOnMaster(key);
        assertNotNull(issued);
        String folder = targetPath.substring("/v1/".length(), targetPath.lastIndexOf('/') + 1);
        if (status == 200) {
            assertEquals(Set.of(ResourceAccessType.WRITE), issued.getPerRequestSharedResources().get(folder).permissions());
        } else {
            assertEquals(403, status, "the resource refusal is not a parsing or server error");
            assertFalse(issued.getPerRequestSharedResources().containsKey(folder), "an uncovered entry is not baked into the key");
        }
    }

    @Test
    void testConsentedFlowOnMessagesAndResponses() {
        verify(putDeclaringApp(REQUIRED_WRITE_PROMPTS), 200);
        verify(grantConsent(), 200);
        String target = "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(userBucket());

        for (List<String> entry : MESSAGES_AND_RESPONSES) {
            AtomicReference<Integer> targetStatus = new AtomicReference<>();
            Response response = call(entry.get(0), entry.get(1), targetStatus, target);
            assertEquals(200, response.status(), () -> entry.get(0) + ": " + response.body());
            assertEquals(200, targetStatus.get(), entry.get(0) + ": the consented target must be writable by the app's key");
        }
    }

    @Test
    void testUnconsentedDependencyLeavesTheKeyWithoutGrantOnMessagesAndResponses() {
        verify(putDeclaringApp(REQUIRED_WRITE_PROMPTS), 200);
        for (String caller : List.of("user", "proxyKey1")) {
            String header = caller.equals("user") ? "authorization" : "api-key";
            String callerBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", header, caller).body()).getString("bucket");
            String target = "/v1/prompts/" + callerBucket + "/dep-smoke/prompt-by-app";
            for (List<String> entry : MESSAGES_AND_RESPONSES) {
                AtomicReference<Integer> targetStatus = new AtomicReference<>();
                Response response = call(entry.get(0), entry.get(1), targetStatus, target, header, caller);
                assertEquals(200, response.status(), () -> entry.get(0) + ": " + response.body());
                assertEquals(403, targetStatus.get(), entry.get(0) + ": the origin runs without the denied grant");
            }
        }
    }

    @Test
    void testCountTokensResolvesLikeMessages() {
        // count_tokens resolves entries like Messages, even though it generates nothing.
        verify(putDeclaringApp(REQUIRED_WRITE_PROMPTS), 200);
        String target = "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(userBucket());

        AtomicReference<Integer> unconsentedStatus = new AtomicReference<>();
        Response unconsented = call(COUNT_TOKENS_PATH, MESSAGES_BODY, unconsentedStatus, target);
        assertEquals(200, unconsented.status(), () -> "Body: " + unconsented.body());
        assertEquals(403, unconsentedStatus.get(), "the origin runs without the unconsented entry");

        verify(grantConsent(), 200);
        AtomicReference<Integer> consentedStatus = new AtomicReference<>();
        Response consented = call(COUNT_TOKENS_PATH, MESSAGES_BODY, consentedStatus, target);
        assertEquals(200, consented.status(), () -> "Body: " + consented.body());
        assertEquals(200, consentedStatus.get(), "the consented target must be writable by the app's key");
    }

    @Test
    void testAdminStandingDoesNotWidenTheReach() {
        // the initiator's reach is their own standing: an admin may write the public bucket, yet the key gets read only
        String adminBucket = bucketOf("admin");
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk_own", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"]},
                {"kind": "dial.resourceLink", "link_id": "lnk_public", "target": {"url": "prompts/public/dep-smoke/"}, "access": ["write"]}
                """), 200);
        verify(grantConsent(), 200);
        String publicTarget = "/v1/prompts/public/dep-smoke/prompt-by-app";
        verify(send(HttpMethod.PUT, publicTarget, null, PROMPT_BODY, "authorization", "admin"), 200);

        AtomicReference<Integer> ownViaApp = new AtomicReference<>();
        AtomicReference<Integer> publicViaApp = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4849)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                ownViaApp.set(send(HttpMethod.PUT, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(adminBucket), null, PROMPT_BODY,
                        "api-key", key).status());
                publicViaApp.set(send(HttpMethod.PUT, publicTarget, null, PROMPT_BODY, "api-key", key).status());
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/applications/public/dep-e2e-app/chat/completions", null, """
                    {"messages":[{"role":"user","content":"how are you?"}]}
                    """, "authorization", "admin", "Content-Type", "application/json"), 200);
        }

        assertEquals(200, ownViaApp.get(), "the admin's own folder must be writable by the app's key");
        assertEquals(403, publicViaApp.get(), "the admin's write access to the public bucket must not reach the app's key");
    }

    @Test
    void testAdministratorReadsThroughAnEntry() {
        // folder rules no one matches hide the folder; the admin's own rights read it, as read only
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"targetFolder": "public/dep-read/", "resources": [], "rules": [{"source": "title", "function": "EQUAL", "targets": ["Nobody"]}]}
                """, "authorization", "admin");
        verify(created, 200);
        verify(send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode(), "authorization", "admin"), 200);
        String file = "/v1/files/public/dep-read/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, file, null, "", "authorization", "user"), 403);
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/dep-read/"}, "access": ["read"]}
                """), 200);
        verify(grantConsent(), 200);

        assertEquals(200, readThroughTheApp("admin", file), "the admin's read reaches the app's key through the entry");
        assertEquals(403, readThroughTheApp("user", file), "a user the rules hide the folder from gets nothing");
        String caller = "applications/public/admin-reader-caller";
        verify(send(HttpMethod.PUT, "/v1/" + caller, null, new JsonObject().put("endpoint", "http://localhost:4853/chat/completions")
                .put("dependencies", List.of("applications/public/dep-e2e-app")).encode(), "authorization", "admin"), 200);
        AtomicReference<Integer> chainedRead = new AtomicReference<>();
        try (TestWebServer origin = new TestWebServer(4853, request -> {
            String key = request.getHeader("Api-Key");
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty());
            chainedRead.set(readThroughTheApp("api-key", key, file));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/" + caller + "/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "admin", "Content-Type", "application/json"), 200);
        }
        assertEquals(200, chainedRead.get(), "B resolves the admin initiator's READ independently of A's key");
    }

    /** A chat completion by {@code authorization}; returns what the upstream got reading {@code path} with the app's key. */
    private int readThroughTheApp(String authorization, String path) {
        return readThroughTheApp("authorization", authorization, path);
    }

    private int readThroughTheApp(String header, String credential, String path) {
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4849)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                Response read = send(HttpMethod.GET, path, null, "", "api-key", key);
                status.set(read.status());
                String target = path.substring("/v1/".length(), path.lastIndexOf('/') + 1);
                if (read.status() == 200) {
                    assertEquals("a", read.body());
                    assertEquals(Set.of(ResourceAccessType.READ), apiKeyStore.getPerRequestKeyDataOnMaster(key)
                            .getPerRequestSharedResources().get(target).permissions());
                } else {
                    assertFalse(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().containsKey(target));
                }
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/applications/public/dep-e2e-app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", header, credential,
                    "Content-Type", "application/json"), 200);
        }
        return status.get();
    }

    @Test
    void testUnconsentedWriteDependencyDoesNotFailTheCall() {
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
                """), 200);
        String bucket = userBucket();

        AtomicReference<Integer> targetStatus = new AtomicReference<>();
        Response completion = chat(targetStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket));

        assertEquals(200, completion.status(), () -> "Body: " + completion.body());
        assertEquals(403, targetStatus.get(), "the origin runs without the unconsented entry");
    }

    @Test
    void testOptionalDependencyWithoutConsentDegradesSilently() {
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": false}
                """), 200);
        String bucket = userBucket();

        AtomicReference<Integer> targetStatus = new AtomicReference<>();
        Response completion = chat(targetStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket));

        assertEquals(200, completion.status(), () -> "Body: " + completion.body());
        assertEquals(403, targetStatus.get(), "the call succeeds, the undeclared-consent target stays off-limits");
    }

    @Test
    void testConsentedDependencyGrantsAndLeavesNoGrantAfterWithdrawal() {
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
                """), 200);
        verify(grantConsent(), 200);
        String bucket = userBucket();

        AtomicReference<Integer> grantedStatus = new AtomicReference<>();
        Response completion = chat(grantedStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket));
        assertEquals(200, completion.status());
        assertEquals(200, grantedStatus.get(), "the consented target must be writable by the app's key");

        verify(send(HttpMethod.DELETE, "/v1/admin-consent/applications/public/dep-e2e-app", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.DELETE, "/v1/admin-consent/applications/public/dep-e2e-app", null, "",
                "authorization", "admin"), 200);

        AtomicReference<Integer> withdrawnStatus = new AtomicReference<>();
        Response afterWithdrawal = chat(withdrawnStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket));
        assertEquals(200, afterWithdrawal.status(), "withdrawal does not prevent the origin from running");
        assertEquals(403, withdrawnStatus.get(), "the withdrawn entry grants nothing");
    }

    @Test
    void testDeclarationChangeInvalidatesTheGrant() {
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
                """), 200);
        verify(grantConsent(), 200);
        // Any declaration change re-requires the grant — content binding.
        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true},
                {"kind": "dial.resourceLink", "link_id": "lnk_extra", "target": {"url": "prompts/{current-user}/other/"}, "access": ["read"]}
                """), 200);
        String bucket = userBucket();

        AtomicReference<Integer> targetStatus = new AtomicReference<>();
        Response completion = chat(targetStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket));

        assertEquals(200, completion.status(), "stale approval does not stop the origin");
        assertEquals(403, targetStatus.get(), "the stale grant must not cover the changed declaration");
        verify(grantConsent(), 200);
        AtomicReference<Integer> approvedStatus = new AtomicReference<>();
        verify(chat(approvedStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket)), 200);
        assertEquals(200, approvedStatus.get(), "approval of the new list restores the grant");
    }

    @Test
    void testPublicTargetGrantFollowsTheUsersOwnReach() {
        // a public target resolves only as far as the user's own publication rules reach — the declaration never widens it
        verify(upload(HttpMethod.PUT, "/v1/files/public/dep-open/some.txt", null, "open", "authorization", "admin"), 200);
        verify(upload(HttpMethod.PUT, "/v1/files/public/dep-restricted/some.txt", null, "restricted", "authorization", "admin"), 200);
        dial.getProxy().getRuleService().storeRules("public/dep-restricted/", rolesRule("admin"));

        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk_open", "target": {"url": "files/public/dep-open/"}, "access": ["read"]},
                {"kind": "dial.resourceLink", "link_id": "lnk_restricted", "target": {"url": "files/public/dep-restricted/"}, "access": ["read"]}
                """), 200);
        verify(grantConsent(), 200);

        AtomicReference<Integer> openViaApp = new AtomicReference<>();
        AtomicReference<Integer> restrictedViaApp = new AtomicReference<>();
        List<String> events = captureAuditEvents("applications/public/dep-e2e-app", () -> {
            try (TestWebServer server = new TestWebServer(4849)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    String key = request.getHeader("Api-Key");
                    openViaApp.set(send(HttpMethod.GET, "/v1/files/public/dep-open/some.txt", null, "", "api-key", key).status());
                    restrictedViaApp.set(send(HttpMethod.GET, "/v1/files/public/dep-restricted/some.txt", null, "", "api-key", key).status());
                    return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/applications/public/dep-e2e-app/chat/completions", null, """
                        {"messages":[{"role":"user","content":"how are you?"}]}
                        """, "authorization", "user", "Content-Type", "application/json"), 200);
            }
        });

        assertEquals(403, send(HttpMethod.GET, "/v1/files/public/dep-restricted/some.txt", null, "", "authorization", "user").status());
        assertEquals(200, openViaApp.get());
        assertEquals(403, restrictedViaApp.get(), "a consented declaration must not widen the user's own reach");
        assertTrue(events.stream().anyMatch(e -> e.startsWith("event=resource_dependency_grant") && e.contains("targets=files/public/dep-open/")),
                events::toString);
        assertTrue(events.stream().anyMatch(e -> e.startsWith("event=resource_dependency_denial") && e.contains("targets=files/public/dep-restricted/")),
                events::toString);
    }

    @Test
    void testPublicFolderTargetNeedsTheRulesOfEveryFolderBelow() {
        verify(upload(HttpMethod.PUT, "/v1/files/public/dep-parent/open/some.txt", null, "open", "authorization", "admin"), 200);
        verify(upload(HttpMethod.PUT, "/v1/files/public/dep-parent/hidden/some.txt", null, "hidden", "authorization", "admin"), 200);
        dial.getProxy().getRuleService().storeRules("public/dep-parent/hidden/", rolesRule("admin"));

        verify(putDeclaringApp("""
                {"kind": "dial.resourceLink", "link_id": "lnk_parent", "target": {"url": "files/public/dep-parent/"}, "access": ["read"]}
                """), 200);
        verify(grantConsent(), 200);

        AtomicReference<Integer> hiddenViaApp = new AtomicReference<>();
        List<String> events = captureAuditEvents("applications/public/dep-e2e-app", () -> {
            try (TestWebServer server = new TestWebServer(4849)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    hiddenViaApp.set(send(HttpMethod.GET, "/v1/files/public/dep-parent/hidden/some.txt", null, "",
                            "api-key", request.getHeader("Api-Key")).status());
                    return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/applications/public/dep-e2e-app/chat/completions", null, """
                        {"messages":[{"role":"user","content":"how are you?"}]}
                        """, "authorization", "user", "Content-Type", "application/json"), 200);
            }
        });

        assertEquals(200, send(HttpMethod.GET, "/v1/files/public/dep-parent/open/some.txt", null, "", "authorization", "user").status());
        assertEquals(403, send(HttpMethod.GET, "/v1/files/public/dep-parent/hidden/some.txt", null, "", "authorization", "user").status());
        assertEquals(403, hiddenViaApp.get(), "the folder hands on a subfolder the rules hide from the user");
        assertTrue(events.stream().anyMatch(e -> e.startsWith("event=resource_dependency_denial") && e.contains("targets=files/public/dep-parent/")),
                events::toString);
    }

    @Test
    void testInterceptorProtectedAppStillResolvesOnTheRootCall() {
        // a root call through an interceptor re-enters the app with the interceptor's per-request key; it must still resolve
        verify(send(HttpMethod.PUT, "/v1/applications/public/dep-e2e-app", null, """
                {
                  "endpoint": "http://localhost:4849/chat/completions",
                  "display_name": "Dependency E2E App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
                  ],
                  "interceptors": ["interceptor1"]
                }
                """, "authorization", "admin"), 200);
        verify(grantConsent(), 200);
        String bucket = userBucket();

        AtomicReference<Integer> targetStatus = new AtomicReference<>();
        try (TestWebServer appServer = new TestWebServer(4849);
                TestWebServer interceptorServer = new TestWebServer(4088)) {
            appServer.map(HttpMethod.POST, "/chat/completions", request -> {
                targetStatus.set(send(HttpMethod.PUT,
                        "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket), null, PROMPT_BODY,
                        "api-key", request.getHeader("Api-Key")).status());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            // the interceptor hands back to Core the way real interceptors do: /openai/deployments/interceptor/…
            interceptorServer.map(HttpMethod.POST, "/api/v1/interceptor/handle", request -> {
                String perRequestKey = request.getHeader("Api-Key");
                Response completion = send(HttpMethod.POST,
                        "/openai/deployments/interceptor/chat/completions", null, """
                        {"messages":[{"role":"user","content":"how are you?"}]}
                        """, "api-key", perRequestKey, "Content-Type", "application/json");
                return TestWebServer.createResponse(completion.status(), completion.body(),
                        "Content-Type", "application/json");
            });

            List<String> events = captureAuditEvents("applications/public/dep-e2e-app", () -> {
                Response completion = send(HttpMethod.POST,
                        "/openai/deployments/applications/public/dep-e2e-app/chat/completions", null, """
                        {"messages":[{"role":"user","content":"how are you?"}]}
                        """, "authorization", "user", "Content-Type", "application/json");
                assertEquals(200, completion.status(), () -> "Body: " + completion.body());
            });
            assertEquals(1, events.size(), () -> "Events: " + events);
            assertTrue(events.get(0).startsWith("event=resource_dependency_grant"), events.get(0));
            assertTrue(events.get(0).contains("source_deployment=interceptor1"), events.get(0));
        }

        assertEquals(200, targetStatus.get(),
                "an interceptor-protected declaring app must resolve its dependencies on a plain root call");
    }

    @Test
    void testAuditEventsCarryTheDesignFields() {
        String bucket = userBucket();
        List<String> events = captureAuditEvents("applications/public/dep-e2e-app", () -> {
            verify(putDeclaringApp("""
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": false}
                    """), 200);

            // optional, unconsented: the call succeeds and the denial is audited
            AtomicReference<Integer> targetStatus = new AtomicReference<>();
            assertEquals(200, chat(targetStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket)).status());

            // Legacy true is ignored: the call still succeeds and the denial is audited.
            verify(putDeclaringApp("""
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "prompts/{current-user}/dep-smoke/"}, "access": ["write"], "required": true}
                    """), 200);
            AtomicReference<Integer> failedStatus = new AtomicReference<>();
            assertEquals(200, chat(failedStatus, "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket)).status());
            assertEquals(403, failedStatus.get());
        });

        String denial = events.stream().filter(e -> e.contains("event=resource_dependency_denial")).findFirst().orElse(null);
        assertNotNull(denial, () -> "Events: " + events);
        assertTrue(denial.contains("targets=prompts/{current-user}/dep-smoke/"), denial);
        assertTrue(denial.contains("access_types=WRITE"), denial);
        assertTrue(denial.contains("user_id=user"), denial);
        assertTrue(denial.contains("trace_id=") && !denial.contains("trace_id=,") && !denial.contains("trace_id=null"), denial);
        assertTrue(denial.contains("source_deployment=root"), denial);

        assertTrue(events.stream().noneMatch(e -> e.startsWith("event=resource_dependency_runtime_fail")), events::toString);

        // consented: the call succeeds and the grant is audited, by content
        verify(grantConsent(), 200);
        List<String> granted = captureAuditEvents("applications/public/dep-e2e-app",
                () -> assertEquals(200, chat(new AtomicReference<>(), "/v1/prompts/%s/dep-smoke/prompt-by-app".formatted(bucket)).status()));
        String grant = granted.stream().filter(e -> e.startsWith("event=resource_dependency_grant")).findFirst().orElse(null);
        assertNotNull(grant, () -> "Events: " + granted);
        assertTrue(grant.contains("targets=prompts/{current-user}/dep-smoke/"), grant);
        assertTrue(grant.contains("access_types=WRITE"), grant);
        assertTrue(grant.contains("user_id=user"), grant);
        assertTrue(grant.contains("source_deployment=root"), grant);
        assertTrue(grant.contains("trace_id=") && !grant.contains("trace_id=null"), grant);
    }

    private static final String LINK = """
            {"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "models/platform/hidden-model"}, "delegate": true, "access": ["read"]}""";

    private Response putApp(String url, String dependenciesJson, String... headers) {
        return send(HttpMethod.PUT, "/v1/applications/" + url, null, """
                {"endpoint": "http://localhost:4849/chat/completions", "display_name": "Linked App", "resource_dependencies": [%s]}
                """.formatted(dependenciesJson), headers);
    }

    private static final String STAR = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";

    @Test
    void testStarStoredAndReturned() {
        verify(putApp(bucket + "/star-app", STAR), 200);

        Response app = send(HttpMethod.GET, "/v1/applications/" + bucket + "/star-app", null, "");
        verify(app, 200);
        JsonObject entry = new JsonObject(app.body()).getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals("*", entry.getJsonObject("target").getString("url"), app.body());
        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(entry.getJsonArray("access").getList()), app.body());
    }

    @Test
    void testSecondStarRefused() {
        Response response = putApp(bucket + "/two-stars-app", STAR + ", " + STAR.replace("\"all\"", "\"all2\""));

        verify(response, 400);
        verify(send(HttpMethod.GET, "/v1/applications/" + bucket + "/two-stars-app", null, ""), 404);
    }

    @Test
    void testDelegatedStarRefused() {
        Response response = putApp("platform/star-link", STAR.replace("\"access\"", "\"delegate\": true, \"access\""),
                "authorization", "admin");

        verify(response, 400);
        assertTrue(response.body().contains("the star is never a delegated link"), response.body());
    }

    @Test
    void testStarIsAnAcceptedTarget() {
        for (String target : List.of("files/public/policies/", "skills/{current-user}/", "projects/{current-user}/",
                "prompts/public/my-prompt", "*")) {
            Response response = putApp(bucket + "/accepted-target-app", """
                    {"kind": "dial.resourceLink", "link_id": "l", "target": {"url": "%s"}, "access": ["read"]}""".formatted(target));
            assertEquals(200, response.status(), () -> target + ": " + response.body());
        }
    }

    @Test
    void delegatedLinkInPublicApplicationRefused() {
        Response response = putApp("public/resource-dependency-app", LINK, "authorization", "admin");

        verify(response, 400);
        assertTrue(response.body().startsWith("Invalid resource dependencies"), response.body());
    }

    @Test
    void entryWithoutDelegateReadAsBefore() {
        verify(putApp("public/resource-dependency-app", """
                {"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "files/public/a/"}, "access": ["read"]},
                {"kind": "dial.resourceLink", "link_id": "l2", "target": {"url": "files/public/b/"}, "delegate": false, "access": ["read"]}""",
                "authorization", "admin"), 200);

        Response app = send(HttpMethod.GET, "/v1/applications/public/resource-dependency-app", null, "", "authorization", "admin");
        verify(app, 200);
        assertEquals(2, new JsonObject(app.body()).getJsonArray("resource_dependencies").size(), app.body());
        assertFalse(app.body().contains("delegate"), app.body());
    }

    @Test
    void platformApplicationKeepsItsDelegatedLink() {
        verify(putApp("platform/linked-plt", LINK, "authorization", "admin"), 200);

        Response app = send(HttpMethod.GET, "/v1/applications/platform/linked-plt", null, "", "authorization", "admin");
        verify(app, 200);
        JsonObject entry = new JsonObject(app.body()).getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals(true, entry.getBoolean("delegate"), app.body());
    }

    @Test
    void entryShapeWithDelegateStoredAndReturned() {
        verify(putApp("platform/linked-plt", LINK, "authorization", "admin"), 200);

        Response app = send(HttpMethod.GET, "/v1/applications/platform/linked-plt", null, "", "authorization", "admin");
        JsonObject entry = new JsonObject(app.body()).getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals(new JsonObject("""
                {"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "models/platform/hidden-model"}, "access": ["READ"], "delegate": true}"""),
                entry);
    }

    @Test
    void delegatedLinkInUserApplicationRefused() {
        verify(putApp(bucket + "/app", LINK), 400);
    }

    @Test
    void platformApplicationLinkThatBreaksTheRulesRefused() {
        List<String> links = List.of(
                LINK.replace("[\"read\"]", "[\"read\", \"write\"]"),
                LINK.replace("models/platform/hidden-model", "files/public/policies/"),
                LINK.replace("models/platform/hidden-model", "toolsets/platform/search"),
                LINK.replace("models/platform/hidden-model", "applications/public/some-app"));
        for (String link : links) {
            Response response = putApp("platform/linked-plt", link, "authorization", "admin");
            assertEquals(400, response.status(), () -> link + ": " + response.body());
        }
    }

    @Test
    void requestAndLinkInOneSection() {
        verify(upload(HttpMethod.PUT, "/v1/files/public/policies/some.txt", null, "policy", "authorization", "admin"), 200);
        verify(putApp("platform/linked-plt", """
                {"kind": "dial.resourceLink", "link_id": "l0", "target": {"url": "files/public/policies/"}, "access": ["read"]},
                """ + LINK, "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/linked-plt", null,
                "{\"resources\": [{\"url\": \"files/public/policies/\", \"access\": [\"READ\"]}]}", "authorization", "admin"), 200);

        AtomicReference<Integer> read = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4849)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                read.set(send(HttpMethod.GET, "/v1/files/public/policies/some.txt", null, "", "api-key", request.getHeader("Api-Key")).status());
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/linked-plt/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }
        assertEquals(200, read.get());
    }

    public static class AdminRulesUnconfigured extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject().put("admin", new JsonObject().put("rules", new JsonArray())));
        }

        @Test
        void testAdministratorReadsThroughAnEntryWithoutAdminRules() {
            String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
            String app = "applications/" + adminBucket + "/no-admin-reader";
            String folder = "files/public/no-admin-read/";
            String file = folder + "a.txt";
            dial.getResourceService().putResource(ResourceDescriptorFactory.fromAnyUrl(file, encryptionService), "hidden", EtagHeader.ANY);
            dial.getProxy().getRuleService().storeRules("public/no-admin-read/", rolesRule("nobody"));
            verify(send(HttpMethod.PUT, "/v1/" + app, null, new JsonObject().put("endpoint", "http://localhost:4849/chat/completions")
                    .put("resource_dependencies", new JsonArray().add(new JsonObject().put("kind", "dial.resourceLink").put("link_id", "read")
                            .put("target", new JsonObject().put("url", folder)).put("access", new JsonArray().add("read")))).encode(),
                    "authorization", "admin"), 200);
            dial.getResourceService().putResource(AdminConsentService.findAdminConsentDescriptor(app),
                    "{\"consent\":{\"resources\":[{\"url\":\"" + folder + "\",\"access\":[\"READ\"]}]},\"grantedBy\":\"admin\",\"grantedAt\":1}", EtagHeader.ANY);
            verify(send(HttpMethod.GET, "/v1/" + file, null, "", "authorization", "admin"), 200, "hidden");
            Response consent = send(HttpMethod.GET, "/v1/consent/" + app, null, "", "authorization", "admin");
            verify(consent, 200);
            assertTrue(new JsonObject(consent.body()).getJsonObject("resourceConsentStatus").getBoolean("adminConsented"), consent::body);
            AtomicReference<Response> read = new AtomicReference<>();
            try (TestWebServer origin = new TestWebServer(4849, request -> {
                String key = request.getHeader("Api-Key");
                assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
                assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty(), "approval cannot create initiator reach");
                read.set(send(HttpMethod.GET, "/v1/" + file, null, "", "api-key", key));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            })) {
                verify(send(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "admin", "Content-Type", "application/json"), 200);
            }
            verify(read.get(), 403);
            assertFalse(read.get().body().contains("resource_consent_required"), read.get()::body);
        }
    }

    /** A global reader's rights never reach an application's key, whatever entry it declares. */
    public static class GlobalReader extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject()
                    .put("admin", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("admin")))))
                    .put("globalReader", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("global-reader"))))));
        }

        @Test
        void testGlobalReaderStandingDoesNotReach() {
            String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
            String file = "/v1/files/%s/gr/a.txt".formatted(adminBucket);
            verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "admin"), 200);
            verify(send(HttpMethod.GET, file, null, "", "authorization", "roles:global-reader"), 200);
            String app = "applications/public/gr-app";
            verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                    {
                      "endpoint": "http://localhost:4849/chat/completions",
                      "display_name": "Global Reader App",
                      "resource_dependencies": [
                        {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/%s/gr/"}, "access": ["read"]}
                      ]
                    }
                    """.formatted(adminBucket), "authorization", "admin"), 200);
            verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

            AtomicReference<Integer> read = new AtomicReference<>();
            try (TestWebServer server = new TestWebServer(4849)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    read.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")).status());
                    return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "roles:global-reader",
                        "Content-Type", "application/json"), 200);
            }
            assertEquals(403, read.get(), "the global reader's read of another user's bucket must not reach the app's key");
        }
    }
}
