package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A call proceeds whatever the {@code required} property of the dependencies of an application was: nothing on a deployment
 * route answers the coded refusal of a resource consent.
 */
public class IgnoredRequiredPropertyCallApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/ignored-required.json";
    private static final String CODE = "resource_consent_required";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String TEXT_COMPLETION = "{\"id\":\"cmpl-1\",\"object\":\"text_completion\",\"choices\":[],\"usage\":{\"total_tokens\":2}}";
    private static final String EMBEDDINGS_BODY = "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[0.1]}],"
            + "\"usage\":{\"total_tokens\":1}}";
    private static final String RESPONSES_BODY = "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],"
            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
    private static final String MESSAGES_BODY = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
            + "\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";

    private String userBucket;

    @BeforeEach
    void userBucket() {
        userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCallProceedsWithUncoveredStar() {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        String file = uploadUsersFile();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issued = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issued));
            read.set(send(HttpMethod.GET, file, null, "", "api-key", issued));
            return completion();
        })) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertNotNull(read.get(), "the application is called");
        assertCoded(read.get(), "star-app");
        assertTrue(key.get().isPendingStar(), "the star is decided on use");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApiKeyCallProceedsWithoutStarGrant() {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        String projectBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", "proxyKey1").body()).getString("bucket");
        String file = "/v1/files/" + projectBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "project", "api-key", "proxyKey1"), 200);
        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issued = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issued));
            read.set(send(HttpMethod.GET, file, null, "", "api-key", issued));
            return completion();
        })) {
            verify(chatWith("star-app", "api-key", "proxyKey1"), 200);
        }

        assertNotNull(key.get(), "the application is called");
        assertTrue(key.get().getPerRequestSharedResources().isEmpty(), "the uncovered star grants nothing");
        verify(read.get(), 403);
        assertFalse(read.get().body().contains(CODE), read.get()::body);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testConsentedStarGivesRead() {
        verify(send(HttpMethod.POST, "/v1/consent/star-app", null, "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}",
                "authorization", "user"), 200);
        AtomicReference<Response> read = new AtomicReference<>();
        String file = uploadUsersFile();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            read.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")));
            return completion();
        })) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertEquals(200, read.get().status(), "the star the user consented to gives the read");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testConsentDuringTheCall() {
        String file = uploadUsersFile();
        AtomicReference<Response> before = new AtomicReference<>();
        AtomicReference<Response> consent = new AtomicReference<>();
        AtomicReference<Response> after = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String key = request.getHeader("Api-Key");
            before.set(send(HttpMethod.GET, file, null, "", "api-key", key));
            consent.set(send(HttpMethod.POST, "/v1/consent/star-app", null, """
                    {"resourceConsent":{"entries":[{"url":"*","access":["read"]}]}}""",
                    "authorization", "user"));
            after.set(send(HttpMethod.GET, file, null, "", "api-key", key));
            return completion();
        })) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertNotNull(before.get(), "the application is called");
        assertCoded(before.get(), "star-app");
        verify(consent.get(), 200);
        verify(after.get(), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStarOfDeclaredDependencyIsDecidedOnUse() {
        AtomicReference<Response> read = new AtomicReference<>();
        AtomicReference<Integer> calledByCaller = new AtomicReference<>();
        String file = uploadUsersFile();

        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/deployments/star-caller/chat/completions", request -> {
                calledByCaller.set(send(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", null, CHAT_BODY,
                        "api-key", request.getHeader("Api-Key"), "Content-Type", "application/json").status());
                return completion();
            });
            server.map(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", request -> {
                read.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")));
                return completion();
            });
            verify(chatWith("star-caller", "authorization", "user"), 200);
        }

        assertEquals(200, calledByCaller.get(), "the dependency is called");
        assertNotNull(read.get(), "the star application is called");
        assertCoded(read.get(), "star-app");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCallGoesOnWhenDependenciesAreMissingHiddenOrDangling() {
        AtomicInteger invocations = new AtomicInteger();
        AtomicReference<ApiKeyData> key = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            invocations.incrementAndGet();
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
            return completion();
        })) {
            verify(chatWith("dangling-holder", "authorization", "user"), 200);
        }

        assertEquals(1, invocations.get(), "the origin is called exactly once");
        assertNotNull(key.get(), "the origin receives a per-request key");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoRefusalAudit() {
        List<String> events = captureAuditEvents("star-app", () -> {
            try (TestWebServer server = new TestWebServer(4848, request -> completion())) {
                verify(chatWith("star-app", "authorization", "user"), 200);
            }
        });

        assertTrue(events.stream().noneMatch(event -> event.startsWith("event=resource_dependency_consent_required")), () -> "Events: " + events);
        assertTrue(events.stream().anyMatch(event -> event.startsWith("event=resource_dependency_denial")), () -> "Events: " + events);
    }

    @ParameterizedTest
    @CsvSource({"reports-app,no-subject", "reports-app,user", "mixed-app,no-subject"})
    @DialConfigLocation(CONFIG)
    void testUncoveredEntryRuns(String app, String authorization) {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        String path = "/v1/files/" + userBucket + "/reports/first.txt";
        verify(upload(HttpMethod.PUT, path, null, "report", "authorization", "user"), 200);
        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issuedKey = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issuedKey));
            read.set(send(HttpMethod.GET, path, null, "", "api-key", issuedKey));
            return completion();
        })) {
            verify(chatWith(app, "authorization", authorization), 200);
        }

        assertNotNull(key.get(), "the origin receives a real key");
        assertTrue(key.get().getPerRequestSharedResources().isEmpty(), "the denied entry gives no grant");
        verify(read.get(), 403);
        if (authorization.equals("user")) {
            assertCoded(read.get(), app);
        } else {
            assertFalse(read.get().body().contains(CODE), read.get().body());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoRefusalOnTheDeploymentRoutes() {
        List<String> paths = new CopyOnWriteArrayList<>();
        List<Response> responses;

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String path = request.getPath();
            paths.add(path);
            return TestWebServer.createResponse(200, originBody(path), "Content-Type", "application/json");
        })) {
            String app = "multi-star-app";
            responses = List.of(
                    chatWith(app, "authorization", "user"),
                    post("/openai/deployments/" + app + "/completions", "{\"prompt\":\"hi\",\"max_tokens\":10}"),
                    post("/openai/deployments/" + app + "/embeddings", "{\"input\":\"hi\"}"),
                    post("/openai/v1/chat/completions", "{\"model\":\"" + app + "\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                    post("/openai/v1/responses", "{\"model\":\"" + app + "\",\"input\":\"hi\"}"),
                    post("/openai/responses", "{\"model\":\"" + app + "\",\"input\":\"hi\"}"),
                    post("/anthropic/v1/messages", "{\"model\":\"" + app + "\",\"max_tokens\":10,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                    post("/anthropic/v1/messages/count_tokens",
                            "{\"model\":\"" + app + "\",\"max_tokens\":10,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                    post("/v1/deployments/mcp-star-app/mcp", "{\"payload\":\"foo\"}"));
        }

        for (Response response : responses) {
            verify(response, 200);
            assertFalse(response.body().contains(CODE), response.body());
        }
        assertEquals(responses.size(), paths.size(), () -> "The upstream is called on each route: " + paths);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMcpNonJsonBodySkipsResolutionAndMalformedJsonFails() {
        String app = "mcp-reports-app";
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null,
                "{\"resources\":[{\"url\":\"files/{current-user}/reports/\",\"access\":[\"read\"]}]}", "authorization", "admin"), 200);
        AtomicReference<String> received = new AtomicReference<>();
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<ApiKeyData> jsonKey = new AtomicReference<>();

        List<String> events = captureAuditEvents(app, () -> {
            try (TestWebServer server = new TestWebServer(4848, request -> {
                key.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
                received.set(request.getBody().readUtf8());
                return TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json");
            })) {
                verify(send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "plain body",
                        "authorization", "user", "Content-Type", "text/plain"), 200);
            }
        });

        assertNotNull(key.get(), "the origin receives a key");
        assertEquals("plain body", received.get(), "non-JSON must invoke the origin");
        assertNull(key.get().getInitiatorAccess());
        assertTrue(key.get().getPerRequestSharedResources().isEmpty(), "a skipped resolution grants nothing, though the entry is approved");
        assertEquals(List.of(), events, "a skipped resolution writes neither a grant nor a denial");

        try (TestWebServer server = new TestWebServer(4848, request -> {
            jsonKey.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
            return TestWebServer.createResponse(200, "{\"result\":{}}", "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "{\"payload\":\"foo\"}",
                    "authorization", "user", "Content-Type", "application/json"), 200);
            verify(send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "{",
                    "authorization", "user", "Content-Type", "application/json"), 400);
        }
        assertFalse(jsonKey.get().getPerRequestSharedResources().isEmpty(), "the same entry grants for a JSON body");
    }

    private String uploadUsersFile() {
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
        return file;
    }

    private Response chatWith(String id, String header, String credential) {
        return send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(id), null, CHAT_BODY,
                header, credential, "Content-Type", "application/json");
    }

    private Response post(String path, String body) {
        return send(HttpMethod.POST, path, null, body, "authorization", "user", "Content-Type", "application/json",
                "anthropic-version", "2023-06-01");
    }

    private static String originBody(String path) {
        if (path.contains("embeddings")) {
            return EMBEDDINGS_BODY;
        } else if (path.contains("count_tokens")) {
            return "{\"input_tokens\":1}";
        } else if (path.contains("responses")) {
            return RESPONSES_BODY;
        } else if (path.contains("messages")) {
            return MESSAGES_BODY;
        } else if (path.endsWith("/mcp")) {
            return "{\"result\":\"ok\"}";
        } else if (path.contains("chat")) {
            return COMPLETION;
        }
        return TEXT_COMPLETION;
    }

    private static void assertCoded(Response response, String application) {
        verify(response, 403);
        JsonObject error = new JsonObject(response.body()).getJsonObject("error");
        assertEquals(CODE, error.getString("code"), response.body());
        assertEquals(List.of(application), error.getJsonArray("applications").getList(), response.body());
    }

    private static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }
}
