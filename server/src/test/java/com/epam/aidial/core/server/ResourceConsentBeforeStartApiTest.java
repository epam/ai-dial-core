package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The user's own call asks for the {@code required} star of the application it calls, and of the applications that one
 * declares in {@code dependencies}, before the application starts.
 */
public class ResourceConsentBeforeStartApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/consent-before-start.json";
    private static final String ROUTER_CONFIG = "dial-config/consent-before-start-router.json";
    private static final String STAR = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]%s}""";
    private static final String REQUIRED_STAR = STAR.formatted(", \"required\": true");
    private static final String REQUIRED_REPORTS = """
            {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"], "required": true}""";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String NOT_ACCESSIBLE = "Required resource dependencies are not accessible: ";
    private static final String B = "applications/public/b";

    private String userBucket;

    @BeforeEach
    void userBucket() {
        userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
    }

    // ---- Consent asked before the start ----

    @Test
    void testRequiredStarOfTheCalledApplication() {
        String a = putApp("a", 4860, resources(REQUIRED_STAR));
        AtomicReference<ApiKeyData> keyOfA = new AtomicReference<>();

        try (TestWebServer server = upstream(4860, keyOfA)) {
            assertConsentRequired(send(HttpMethod.POST, "/openai/v1/chat/completions", null,
                    "{\"model\":\"%s\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}".formatted(a),
                    "authorization", "user", "Content-Type", "application/json"), a);
        }

        assertNull(keyOfA.get(), "the application is not called");
    }

    @Test
    void testCallAfterTheConsent() {
        String a = putApp("a", 4860, resources(REQUIRED_STAR));
        consentToTheStar(a);
        AtomicReference<Integer> readOfA = new AtomicReference<>();

        try (TestWebServer server = upstreamReadingTheUsersFile(4860, readOfA)) {
            verify(chat(a), 200);
        }

        assertEquals(200, readOfA.get(), "the star the user consented to gives the read");
    }

    @Test
    void testRequiredStarOfDeclaredDependency() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B));
        AtomicReference<ApiKeyData> keyOfA = new AtomicReference<>();

        try (TestWebServer server = upstream(4860, keyOfA)) {
            assertConsentRequired(chat(a), B);
        }

        assertNull(keyOfA.get(), "the application is not called");
    }

    @Test
    void testDependencyAfterTheConsent() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B));
        consentToTheStar(B);
        AtomicReference<Integer> readOfB = new AtomicReference<>();
        AtomicReference<Response> answerOfB = new AtomicReference<>();

        try (TestWebServer b = upstreamReadingTheUsersFile(4861, readOfB); TestWebServer server = callingFrom(4860, "/chat/completions", B, answerOfB)) {
            verify(chat(a), 200);
        }

        verify(answerOfB.get(), 200);
        assertEquals(200, readOfB.get(), "the star the user consented to gives the read");
    }

    @Test
    void testRootAndDependencyTogether() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B), resources(REQUIRED_STAR));

        assertConsentRequired(chat(a), a, B);
    }

    @Test
    void testAnotherRequiredEntryFails() {
        String a = putApp("a", 4860, resources(REQUIRED_REPORTS, REQUIRED_STAR));

        verify(chat(a), 403, NOT_ACCESSIBLE + "files/{current-user}/reports/, *");
    }

    @Test
    void testServingApplicationFailsOtherwise() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B), resources(REQUIRED_REPORTS));

        verify(chat(a), 403, NOT_ACCESSIBLE + "files/{current-user}/reports/");
    }

    @Test
    void testOptionalOrApprovedStarOfDependency() {
        putPublicApp("b-optional", 4861, resources(STAR.formatted("")));
        String approved = putPublicApp("b-approved", 4862, resources(REQUIRED_STAR));
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + approved, null, reviewedResources(approved), "authorization", "admin"), 200);
        String a = putApp("a", 4860, dependencies("applications/public/b-optional", approved));
        AtomicReference<ApiKeyData> keyOfA = new AtomicReference<>();

        try (TestWebServer server = upstream(4860, keyOfA)) {
            verify(chat(a), 200);
        }

        assertNotNull(keyOfA.get(), "the application is called");
    }

    @Test
    void testComponentTheChainDoesNotDeclare() {
        putPublicApp("c", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860);
        AtomicReference<Response> answerOfC = new AtomicReference<>();

        try (TestWebServer server = callingFrom(4860, "/chat/completions", "applications/public/c", answerOfC)) {
            verify(chat(a), 200);
        }

        verify(answerOfC.get(), 403, NOT_ACCESSIBLE + "*");
    }

    // ---- The user's own call ----

    @Test
    void testThroughAnAlias() {
        putPublicApp("p", 4861, resources(REQUIRED_STAR));
        verify(send(HttpMethod.PUT, "/v1/aliases/public/x", null, "{\"target\": {\"path\": \"applications/public/p\"}}",
                "authorization", "admin"), 200);

        assertConsentRequired(chat("aliases/public/x"), "aliases/public/x");
    }

    @Test
    void testDependencyDeclaredByItsNameAndThroughAnAlias() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}", "authorization", "admin"), 200);
        String a = putApp("a", 4860, dependencies("aliases/public/bx", B));

        assertConsentRequired(chat(a), "aliases/public/bx");
    }

    @Test
    void testDependencyDeclaredByItsNameThenThroughAnAlias() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}", "authorization", "admin"), 200);
        String a = putApp("a", 4860, dependencies(B, "aliases/public/bx"));

        assertConsentRequired(chat(a), B);
    }

    @Test
    void testAliasTheUserCalledDeclaredByItsTarget() {
        String y = "aliases/public/y";
        String a = putPublicApp("a", 4860, resources(REQUIRED_STAR));
        verify(send(HttpMethod.PUT, "/v1/" + y, null, "{\"target\": {\"path\": \"" + a + "\"}}", "authorization", "admin"), 200);
        putPublicApp("a", 4860, resources(REQUIRED_STAR), dependencies(y));

        assertConsentRequired(chat(y), y);
    }

    @Test
    void testMcp() {
        String app = "applications/public/mcp-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"display_name": "mcp", "mcp": {"endpoint": "http://localhost:4842/mcp", "transport": "HTTP", "forwardPerRequestKey": true},
                 "resource_dependencies": [%s]}""".formatted(REQUIRED_STAR), "authorization", "admin"), 200);

        Response response = send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "{\"payload\":\"foo\"}",
                "authorization", "user", "Content-Type", "application/json");

        assertConsentRequired(response, app);
    }

    @Test
    void testBehindAnInterceptor() {
        String a = putPublicApp("a", 4849, resources(REQUIRED_STAR), "\"interceptors\": [\"interceptor1\"]");

        try (TestWebServer interceptor = new TestWebServer(4088)) {
            interceptor.map(HttpMethod.POST, "/api/v1/interceptor/handle", request -> {
                Response relayed = chatWith("interceptor", "api-key", request.getHeader("Api-Key"));
                return TestWebServer.createResponse(relayed.status(), relayed.body(), "Content-Type", "application/json");
            });

            assertConsentRequired(chat(a), a);
        }
    }

    @Test
    @DialConfigLocation("dial-config/router-decision.json")
    void testRouterCandidate() {
        String a = putApp("a", 4848, resources(REQUIRED_STAR));
        AtomicReference<String> verdict = new AtomicReference<>("{\"candidates\": [\"%s\", \"gpt-4\"]}".formatted(a));
        List<String> paths = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            paths.add(request.getPath());
            return TestWebServer.createResponse(200, request.getPath().endsWith("/decide") ? verdict.get() : COMPLETION,
                    "Content-Type", "application/json");
        })) {
            assertConsentRequired(chat("r1"), a);
            assertFalse(paths.stream().anyMatch(path -> path.contains("gpt-4")), "no fallback to the next candidate");

            consentToTheStar(a);
            verify(chat("r1"), 200);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAliasOfDecisionRouterWithoutGlobalInterceptors() {
        try (TestWebServer server = routerServer("{\"candidates\": [\"star-app\"]}", null)) {
            assertConsentRequired(chat("to-r-plain"), "star-app");

            consentToTheStar("star-app");
            verify(chat("to-r-plain"), 200);
        }
    }

    @Test
    @DialConfigLocation(ROUTER_CONFIG)
    void testRouterCandidateBehindGlobalInterceptor() {
        try (TestWebServer server = routerServer("{\"candidates\": [\"star-app\"]}", null)) {
            assertConsentRequired(chat("r1"), "star-app");

            consentToTheStar("star-app");
            verify(chat("r1"), 200);
        }
    }

    @Test
    @DialConfigLocation(ROUTER_CONFIG)
    void testRouterCandidateWithOwnInterceptor() {
        try (TestWebServer server = routerServer("{\"candidates\": [\"star-i2\"]}", null)) {
            assertConsentRequired(chat("r1"), "star-i2");
        }
    }

    @Test
    @DialConfigLocation(ROUTER_CONFIG)
    void testAliasOfDecisionRouterBehindGlobalInterceptor() {
        try (TestWebServer server = routerServer("{\"candidates\": [\"star-app\"]}", null)) {
            assertConsentRequired(chat("to-r1"), "star-app");
        }
    }

    @Test
    @DialConfigLocation(ROUTER_CONFIG)
    void testRouterCandidateAlias() {
        try (TestWebServer server = routerServer("{\"candidates\": [\"to-star\"]}", null)) {
            assertConsentRequired(chat("r1"), "to-star");
        }
    }

    @Test
    @DialConfigLocation(ROUTER_CONFIG)
    void testApplicationCallingTheRouterStaysPlain() {
        AtomicReference<Response> answerOfRouter = new AtomicReference<>();
        try (TestWebServer server = routerServer("{\"candidates\": [\"star-app\"]}", answerOfRouter)) {
            verify(chat("caller-app"), 200);
        }

        verify(answerOfRouter.get(), 403, NOT_ACCESSIBLE + "*");
    }

    @Test
    void testApiKey() {
        String p = putPublicApp("p", 4861, resources(REQUIRED_STAR));

        verify(chatWith(p, "api-key", "proxyKey1"), 403, NOT_ACCESSIBLE + "*");
    }

    // ---- When a consent would fix the call ----

    @Test
    @DialConfigLocation(CONFIG)
    void testDependencyTheUserMayNotCall() {
        AtomicReference<Response> hiddenAnswer = new AtomicReference<>();

        try (TestWebServer server = callingFrom(4848, "/openai/deployments/holder/chat/completions", "hidden-star-app", hiddenAnswer)) {
            verify(chatWith("holder", "authorization", "roles:default-user"), 200);
        }

        verify(hiddenAnswer.get(), 403, NOT_ACCESSIBLE + "*");
    }

    @Test
    void testDependencyWithAnotherRequiredEntry() {
        putPublicApp("b", 4861, resources(REQUIRED_REPORTS, REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B));
        AtomicReference<Response> answerOfB = new AtomicReference<>();

        try (TestWebServer server = callingFrom(4860, "/chat/completions", B, answerOfB)) {
            verify(chat(a), 200);
        }

        verify(answerOfB.get(), 403, NOT_ACCESSIBLE + "files/{current-user}/reports/, *");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRouterCandidateBehindTheRoutersLink() {
        try (TestWebServer server = new TestWebServer(4848, request -> TestWebServer.createResponse(
                request.getPath().endsWith("/decide") ? 200 : 500, "{\"candidates\": [\"hidden-star-app\"]}", "Content-Type", "application/json"))) {
            verify(chatWith("r-link", "authorization", "roles:default-user"), 403, NOT_ACCESSIBLE + "*");
        }
    }

    @Test
    void testMcpApplicationWithoutKeyForwarding() {
        verify(send(HttpMethod.PUT, "/v1/applications/public/mcp-app", null, """
                {"display_name": "mcp", "mcp": {"endpoint": "http://localhost:4842/mcp", "transport": "HTTP", "forwardPerRequestKey": false},
                 "resource_dependencies": [%s]}""".formatted(REQUIRED_STAR), "authorization", "admin"), 200);

        Response response = send(HttpMethod.POST, "/v1/deployments/applications/public/mcp-app/mcp", null, "{\"payload\":\"foo\"}",
                "authorization", "user", "Content-Type", "application/json");

        verify(response, 403, NOT_ACCESSIBLE + "* — dependency grants cannot be delivered to this application");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTokenWithoutUserId() {
        verify(chatWith("star-app", "authorization", "no-subject"), 403, NOT_ACCESSIBLE + "*");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTokenWithoutUserIdAndCurrentUserEntry() {
        verify(chatWith("reports-app", "authorization", "no-subject"), 403, NOT_ACCESSIBLE + "files/{current-user}/reports/");
    }

    @Test
    void testMissingDependency() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B));
        verify(send(HttpMethod.DELETE, "/v1/" + B, null, "", "authorization", "admin"), 200);
        AtomicReference<ApiKeyData> keyOfA = new AtomicReference<>();

        try (TestWebServer server = upstream(4860, keyOfA)) {
            verify(chat(a), 200);
        }

        assertNotNull(keyOfA.get(), "the application is called");
    }

    // ---- The coded refusal ----

    @Test
    void testMessages() {
        String a = putApp("a", 4860, interfaces(), resources(REQUIRED_STAR));

        Response response = send(HttpMethod.POST, "/anthropic/v1/messages", null,
                "{\"model\": \"%s\", \"max_tokens\": 10, \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}".formatted(a),
                "authorization", "user", "Content-Type", "application/json", "anthropic-version", "2023-06-01");

        verify(response, 403);
        assertEquals("application/json", contentType(response));
        assertEquals(new JsonObject().put("type", "error").put("error", error(a).put("message", message(a))), new JsonObject(response.body()));
    }

    @Test
    void testResponses() {
        String a = putApp("a", 4860, interfaces(), resources(REQUIRED_STAR));

        assertConsentRequired(send(HttpMethod.POST, "/openai/v1/responses", null, "{\"model\": \"%s\", \"input\": \"hi\"}".formatted(a),
                "authorization", "user", "Content-Type", "application/json"), a);
    }

    @Test
    void testDeploymentRoute() {
        String a = putApp("a", 4860, resources(REQUIRED_STAR));

        assertConsentRequired(chat(a), a);
    }

    @Test
    void testAuditEvent() {
        putPublicApp("b", 4861, resources(REQUIRED_STAR));
        String a = putApp("a", 4860, dependencies(B), resources(REQUIRED_STAR));

        List<String> events = captureAuditEvents(a, () -> assertConsentRequired(chat(a), a, B));

        List<String> required = events.stream().filter(event -> event.startsWith("event=resource_dependency_consent_required")).toList();
        assertEquals(1, required.size(), () -> "Events: " + events);
        assertTrue(required.getFirst().contains("outcome=CONSENT_REQUIRED"), required.getFirst());
        assertTrue(required.getFirst().contains("user_id=user"), required.getFirst());
        assertTrue(required.getFirst().contains("source_deployment=root"), required.getFirst());
        assertTrue(required.getFirst().contains("applications=" + a + "," + B + " "), required.getFirst());
        assertTrue(events.stream().noneMatch(event -> event.startsWith("event=resource_dependency_runtime_fail")), () -> "Events: " + events);
    }

    // ---- helpers ----

    private void assertConsentRequired(Response response, String... applications) {
        verify(response, 403);
        assertEquals("application/json", contentType(response));
        assertEquals(new JsonObject().put("error", error(applications).put("message", message(applications))), new JsonObject(response.body()));
    }

    private static String message(String... applications) {
        return "The user's resource consent is required: " + String.join(", ", applications);
    }

    private static JsonObject error(String... applications) {
        return new JsonObject().put("type", "permission_error").put("code", "resource_consent_required")
                .put("applications", new JsonArray(List.of(applications)));
    }

    private static String contentType(Response response) {
        return response.headers().entrySet().stream().filter(header -> header.getKey().equalsIgnoreCase("Content-Type"))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    private void consentToTheStar(String id) {
        verify(send(HttpMethod.POST, "/v1/consent/" + id, null, "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}",
                "authorization", "user"), 200);
    }

    private static String resources(String... entries) {
        return "\"resource_dependencies\": [" + String.join(", ", entries) + "]";
    }

    private static String dependencies(String... ids) {
        return "\"dependencies\": [" + String.join(", ", Arrays.stream(ids).map(id -> "\"" + id + "\"").toList()) + "]";
    }

    private static String interfaces() {
        return """
                "interfaces": {"anthropicMessages": {"base_url": "http://localhost:4860"}, "openaiResponses": {"base_url": "http://localhost:4860"}}""";
    }

    /** Creates {@code applications/<user bucket>/<name>} as the user, with the members of the JSON object given. */
    private String putApp(String name, int port, String... members) {
        String url = "applications/" + userBucket + "/" + name;
        verify(send(HttpMethod.PUT, "/v1/" + url, null, body(name, port, members), "authorization", "user"), 200);
        return url;
    }

    /** Creates {@code applications/public/<name>} as the administrator. */
    private String putPublicApp(String name, int port, String... members) {
        String url = "applications/public/" + name;
        verify(send(HttpMethod.PUT, "/v1/" + url, null, body(name, port, members), "authorization", "admin"), 200);
        return url;
    }

    private static String body(String name, int port, String... members) {
        String extra = members.length == 0 ? "" : ", " + String.join(", ", members);
        return "{\"endpoint\": \"http://localhost:%d/chat/completions\", \"display_name\": \"%s\"%s}".formatted(port, name, extra);
    }

    private Response chat(String id) {
        return chatWith(id, "authorization", "user");
    }

    private Response chatWith(String id, String header, String credential) {
        return send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(id), null, CHAT_BODY,
                header, credential, "Content-Type", "application/json");
    }

    /** Answers chat completions and keeps the key data of the last one. */
    private TestWebServer upstream(int port, AtomicReference<ApiKeyData> key) {
        TestWebServer server = new TestWebServer(port);
        server.map(HttpMethod.POST, "/chat/completions", request -> {
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
            return completion();
        });
        return server;
    }

    /** Reads the user's file with the key it received, and keeps the status. */
    private TestWebServer upstreamReadingTheUsersFile(int port, AtomicReference<Integer> status) {
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
        TestWebServer server = new TestWebServer(port);
        server.map(HttpMethod.POST, "/chat/completions", request -> {
            status.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")).status());
            return completion();
        });
        return server;
    }

    /** Calls {@code target} with the key it received, keeps the answer, and answers 200. */
    private TestWebServer callingFrom(int port, String path, String target, AtomicReference<Response> answer) {
        TestWebServer server = new TestWebServer(port);
        server.map(HttpMethod.POST, path, request -> {
            answer.set(chatWith(target, "api-key", request.getHeader("Api-Key")));
            return completion();
        });
        return server;
    }

    /**
     * Plays the router's decide endpoint, the interceptors, which call Core back with the key they got, and the
     * application {@code caller-app}, which calls {@code r1} and keeps the answer; any other call is a completion.
     */
    private TestWebServer routerServer(String verdict, AtomicReference<Response> answerOfCaller) {
        return new TestWebServer(4848, request -> {
            String path = request.getPath();
            if (path.endsWith("/decide")) {
                return TestWebServer.createResponse(200, verdict, "Content-Type", "application/json");
            }
            if (path.contains("/deployments/i1/") || path.contains("/deployments/i2/")) {
                Response back = send(HttpMethod.POST, "/openai/deployments/interceptor/chat/completions", null, request.getBody().readUtf8(),
                        "api-key", request.getHeader("Api-Key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(back.status(), back.body(), "Content-Type", "application/json");
            }
            if (path.contains("/deployments/caller-app/")) {
                answerOfCaller.set(chatWith("r1", "api-key", request.getHeader("Api-Key")));
            }
            return completion();
        });
    }

    private static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }
}
