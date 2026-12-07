package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pass serving a deployment with {@code analyticsSecured: true} has its analytics row written without bodies, and so
 * do the passes below it and above it in the trace (spec: analytics-log, "Secured deployments"). The rows are captured
 * before the log writer drops the bodies of a secured row, so the tests assert the row's flag; GfLogStoreTest covers
 * what the writer does with it.
 */
class SecuredDeploymentAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/secured-deployment.json";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String STREAM_BODY = "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
    private static final String CHAT_STREAM = "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\","
            + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"hel\"}}]}\n\n"
            + "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\","
            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"lo\"},\"finish_reason\":\"stop\"}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}\n\n"
            + "data: [DONE]\n\n";

    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
    private static final String MCP_ANSWER = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"tools\":[]}}";

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredModel() {
        try (TestWebServer server = upstream()) {
            verify(chat("sm"), 200);
        }
        AnalyticsLogContext row = awaitRow("sm");
        assertTrue(analyticsStore.isSecured(row));
        assertEquals("sm", row.getDeploymentName());
        assertEquals("p1", row.getProject());
        assertNotNull(row.getTokenUsage());
        assertEquals(2, row.getTokenUsage().getTotalTokens());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMessagesErrorBeforeSecuredModelIsServed() {
        // sm has no anthropicMessages endpoint: the pass fails after finding sm and before it serves it
        verify(send(HttpMethod.POST, "/anthropic/v1/messages", null,
                "{\"model\":\"sm\",\"max_tokens\":1,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                "content-type", "application/json", "api-key", "proxyKey1"), 503);
        awaitCondition(() -> !analyticsRows.isEmpty());
        AnalyticsLogContext row = List.copyOf(analyticsRows).getFirst();
        assertTrue(analyticsStore.isSecured(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStreamedCallToSecuredModel() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/sm/chat/completions", 200, CHAT_STREAM, "Content-Type", "text/event-stream");
            verify(send(HttpMethod.POST, "/openai/deployments/sm/chat/completions", null, STREAM_BODY,
                    "content-type", "application/json", "api-key", "proxyKey1"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredApplicationCallsModel() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/sapp/chat/completions", request -> callBack(request, "m"));
            verify(chat("sapp"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sapp")));
        assertTrue(analyticsStore.isSecured(awaitRow("m")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationCallsSecuredModel() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> callBack(request, "sm"));
            verify(chat("app"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
        AnalyticsLogContext app = awaitRow("app");
        assertTrue(analyticsStore.isSecured(app));
        assertEquals(List.of("app"), app.getExecutionPath());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationCallsSecuredToolset() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/st/mcp", 200, MCP_ANSWER, "Content-Type", "application/json");
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                Response mcp = send(HttpMethod.POST, "/v1/toolset/st/mcp", null, TOOLS_LIST,
                        "content-type", "application/json", "api-key", request.getHeader("Api-Key"));
                verify(mcp, 200);
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });
            verify(chat("app"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("st")));
        // the MCP pass starts its span before it sets its deployment, and still marks the application's span
        assertTrue(analyticsStore.isSecured(awaitRow("app")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTwoLevelsAbove() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/a/chat/completions", request -> callBack(request, "b"));
            server.map(HttpMethod.POST, "/openai/deployments/b/chat/completions", request -> callBack(request, "sm"));
            verify(chat("a"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
        assertTrue(analyticsStore.isSecured(awaitRow("b")));
        assertTrue(analyticsStore.isSecured(awaitRow("a")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSiblingCallAfterTheSecuredOne() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                verify(callBack(request.getHeader("Api-Key"), "sm"), 200);
                return TestWebServer.createResponse(200, callBack(request.getHeader("Api-Key"), "m2").body(), "Content-Type", "application/json");
            });
            verify(chat("app"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
        // app has seen sm's answer when it calls m2
        assertTrue(analyticsStore.isSecured(awaitRow("m2")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSiblingCallBeforeTheSecuredOne() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                verify(callBack(request.getHeader("Api-Key"), "m2"), 200);
                return TestWebServer.createResponse(200, callBack(request.getHeader("Api-Key"), "sm").body(), "Content-Type", "application/json");
            });
            verify(chat("app"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
        assertFalse(analyticsStore.isSecured(awaitRow("m2")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCallOfCallerFurtherUpAfterTheSecuredOne() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/a/chat/completions", request -> {
                verify(callBack(request.getHeader("Api-Key"), "b"), 200);
                return TestWebServer.createResponse(200, callBack(request.getHeader("Api-Key"), "m2").body(), "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/openai/deployments/b/chat/completions", request -> callBack(request, "sm"));
            verify(chat("a"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("b")));
        assertTrue(analyticsStore.isSecured(awaitRow("m2")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBrokenStreamAboveSecuredCall() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                verify(callBack(request.getHeader("Api-Key"), "sm"), 200);
                // the connection drops halfway through the body: Core writes app's error row of a broken stream
                return TestWebServer.createResponse(200, CHAT_STREAM, "Content-Type", "text/event-stream")
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY);
            });
            try {
                send(HttpMethod.POST, "/openai/deployments/app/chat/completions", null, STREAM_BODY,
                        "content-type", "application/json", "api-key", "proxyKey1");
            } catch (Exception e) {
                // Core drops the client's connection too
            }
            AnalyticsLogContext app = awaitRow("app");
            assertTrue(analyticsStore.isSecured(app));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMcpCallAboveSecuredCall() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/t/mcp", request -> {
                verify(callBack(request.getHeader("Api-Key"), "sm"), 200);
                return TestWebServer.createResponse(200, MCP_ANSWER, "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/v1/toolset/t/mcp", null, TOOLS_LIST,
                    "content-type", "application/json", "api-key", "proxyKey1"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sm")));
        assertTrue(analyticsStore.isSecured(awaitRow("t")));
    }

    // an interceptor pass writes no row of its own: the rows are those of the model it fronts and of the model it calls

    @Test
    @DialConfigLocation(CONFIG)
    void testInterceptorOfSecuredModel() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/interceptors/i/chat/completions", this::guardAndPassOn);
            verify(chat("im"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("im")));
        assertTrue(analyticsStore.isSecured(awaitRow("m2")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredInterceptor() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/interceptors/si/chat/completions", this::guardAndPassOn);
            verify(chat("sim1"), 200);
            verify(chat("sim2"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("sim1")));
        assertTrue(analyticsStore.isSecured(awaitRow("sim2")));
        assertTrue(awaitRows("m2", 2).stream().allMatch(analyticsStore::isSecured));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredRouter() {
        try (TestWebServer server = upstream()) {
            verify(chat("sr"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("m")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFallbackAfterSecuredCandidate() {
        try (TestWebServer server = new TestWebServer(4848, request -> {
            if (request.getPath().equals("/r/decide")) {
                return TestWebServer.createResponse(200, "{\"candidates\": [\"sm\", \"m2\"]}", "Content-Type", "application/json");
            }
            if (request.getPath().contains("/sm/")) {
                return TestWebServer.createResponse(503, "{\"error\":{\"message\":\"busy\"}}", "Content-Type", "application/json");
            }
            return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
        })) {
            verify(chat("r"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("m2")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredAlias() {
        try (TestWebServer server = upstream()) {
            verify(chat("sa"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("m", 1).getFirst()));
            verify(chat("m"), 200);
            assertFalse(analyticsStore.isSecured(awaitRows("m", 2).get(1)));
        }
    }

    // spec: deployment-aliases, "Alias in public storage", scenario "Secured stored alias"
    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredStoredAlias() {
        String body = "{\"presentAs\": \"model\", \"target\": {\"path\": \"models/m\"}, \"analyticsSecured\": true}";
        verify(send(HttpMethod.PUT, "/v1/aliases/public/sec-v1", null, body, "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/aliases/platform/sec-plt", null, body, "authorization", "admin"), 200);
        for (String url : List.of("/v1/aliases/public/sec-v1", "/v1/aliases/platform/sec-plt")) {
            Response read = send(HttpMethod.GET, url, null, null, "authorization", "admin");
            assertEquals(200, read.status(), read.body());
            assertTrue(new JsonObject(read.body()).getBoolean("analyticsSecured", false), read.body());
        }
        try (TestWebServer server = upstream()) {
            verify(chat("aliases/public/sec-v1"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("m", 1).getFirst()));
            verify(chat("sec-plt"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("m", 2).get(1)));
            verify(chat("m"), 200);
            assertFalse(analyticsStore.isSecured(awaitRows("m", 3).get(2)));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPublicApplicationSecuredByAdmin() {
        verify(send(HttpMethod.PUT, "/v1/applications/public/conf-app", null, """
                {"endpoint": "http://localhost:4848/openai/deployments/conf-app/chat/completions", "analyticsSecured": true}
                """, "authorization", "admin"), 200);
        try (TestWebServer server = upstream()) {
            verify(chat("applications/public/conf-app"), 200);
        }
        assertTrue(analyticsStore.isSecured(awaitRow("applications/public/conf-app")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFlagTurnedOff() {
        try (TestWebServer server = upstream()) {
            putModel("tm", true);
            verify(chat("tm"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("tm", 1).getFirst()));

            putModel("tm", false);
            verify(chat("tm"), 200);
            assertFalse(analyticsStore.isSecured(awaitRows("tm", 2).get(1)));
        }
    }

    private void putModel(String name, boolean analyticsSecured) {
        String body = "{\"type\": \"chat\", \"endpoint\": \"http://localhost:4848/openai/deployments/m/chat/completions\", "
                + "\"analyticsSecured\": " + analyticsSecured + "}";
        verify(send(HttpMethod.PUT, "/v1/models/platform/" + name, null, body, "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/ops/config/reload", null, null, "authorization", "admin"), 200);
    }

    /**
     * An interceptor that asks model {@code m2} first, then passes the request on to the deployment it fronts.
     */
    private MockResponse guardAndPassOn(RecordedRequest request) {
        String body = request.getBody().readUtf8();
        String key = request.getHeader("Api-Key");
        verify(send(HttpMethod.POST, "/openai/deployments/m2/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", key), 200);
        Response callback = send(HttpMethod.POST, "/openai/deployments/interceptor/chat/completions", null, body,
                "content-type", "application/json", "api-key", key);
        return TestWebServer.createResponse(callback.status(), callback.body(), "Content-Type", "application/json");
    }

    /**
     * Answers with what Core answers to the deployment's call back to {@code target} with the per-request key it got.
     */
    private MockResponse callBack(RecordedRequest request, String target) {
        Response callback = callBack(request.getHeader("Api-Key"), target);
        return TestWebServer.createResponse(callback.status(), callback.body(), "Content-Type", "application/json");
    }

    private Response callBack(String perRequestKey, String target) {
        return send(HttpMethod.POST, "/openai/deployments/" + target + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", perRequestKey);
    }

    private Response chat(String deployment) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", "proxyKey1");
    }

    private AnalyticsLogContext awaitRow(String deployment) {
        return awaitRows(deployment, 1).getFirst();
    }

    private List<AnalyticsLogContext> awaitRows(String deployment, int count) {
        awaitCondition(() -> rowsOf(deployment).size() >= count);
        return rowsOf(deployment);
    }

    private List<AnalyticsLogContext> rowsOf(String deployment) {
        return List.copyOf(analyticsRows).stream()
                .filter(row -> deployment.equals(row.getDeploymentName()) && row.getDecision() == null)
                .toList();
    }

    /**
     * Every model answers {@link #CHAT_ANSWER}, and a decision router's decide request gets model {@code m}.
     */
    private static TestWebServer upstream() {
        return new TestWebServer(4848, request -> request.getPath().endsWith("/decide")
                ? TestWebServer.createResponse(200, "{\"candidates\": [\"m\"]}", "Content-Type", "application/json")
                : TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json"));
    }
}
