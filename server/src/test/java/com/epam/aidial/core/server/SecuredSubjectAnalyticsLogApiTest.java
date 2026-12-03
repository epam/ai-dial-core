package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.ToolTrace;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A caller matching {@code analytics.securedSubject} has its analytics rows written without bodies (spec: analytics-log,
 * "Secured callers"). The rows are captured before the log store drops the bodies of a secured row, so the tests ask
 * the store whether it secures the row; GfLogStoreTest covers what it then writes. The config's subject is: role
 * {@code legal}, OR claim {@code user_name} equal to {@code test-user}, OR an entry of claim {@code groups} containing
 * {@code secure}, OR claim {@code c-level-management} equal to {@code "true"}, OR email {@code boss@example.com}.
 */
class SecuredSubjectAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/secured-subject.json";
    private static final String MODEL_PATH = "/openai/deployments/m/chat/completions";
    private static final String APP_PATH = "/openai/deployments/app/chat/completions";
    private static final String TOOLSET_PATH = "/v1/toolset/t/mcp";
    private static final String SETTINGS_URL = "/v1/settings/platform/global";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";
    private static final String TOOL_CALL = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"search\",\"arguments\":{\"q\":\"board minutes\"}}}";
    private static final String TOOL_ANSWER = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"found\"}]}}";

    @Test
    @DialConfigLocation(CONFIG)
    void testRoleRule() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "roles:legal")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testEmailRuleIgnoresCase() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "email:Boss@example.com")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testEmailRuleOtherAddress() {
        assertFalse(analyticsStore.isSecured(callModel("authorization", "email:dev@example.com")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoRuleMatches() {
        assertFalse(analyticsStore.isSecured(callModel("authorization", "roles:dev")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testClaimRuleIgnoresCase() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "claims:{\"user_name\":\"TEST-USER\"}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testClaimRuleOtherValue() {
        assertFalse(analyticsStore.isSecured(callModel("authorization", "claims:{\"user_name\":\"someone\"}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testContainRuleOnArrayClaim() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "claims:{\"groups\":[\"dev\",\"Team-Secure-Ops\"]}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testContainRuleNoEntryContainsTheTarget() {
        assertFalse(analyticsStore.isSecured(callModel("authorization", "claims:{\"groups\":[\"dev\",\"ops\"]}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testOneRuleOfSeveral() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "roles:dev,legal")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStringClaimTrue() {
        assertTrue(analyticsStore.isSecured(callModel("authorization", "claims:{\"c-level-management\":\"true\"}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBooleanClaimNotMatched() {
        assertFalse(analyticsStore.isSecured(callModel("authorization", "claims:{\"c-level-management\":true}")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApiKeyWithMatchingRole() {
        assertTrue(analyticsStore.isSecured(callModel("api-key", "legalKey")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApiKeyWithoutMatchingRole() {
        assertFalse(analyticsStore.isSecured(callModel("api-key", "devKey")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationCalledBySecuredUser() {
        AtomicReference<Response> inner = new AtomicReference<>();
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, APP_PATH, request -> {
                inner.set(send(HttpMethod.POST, MODEL_PATH, null, CHAT_BODY,
                        "content-type", "application/json", "api-key", request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });

            verify(send(HttpMethod.POST, APP_PATH, null, CHAT_BODY,
                    "content-type", "application/json", "authorization", "roles:legal"), 200);
            verify(inner.get(), 200);

            assertTrue(analyticsStore.isSecured(awaitRows("app", 1).getFirst()));
            assertTrue(analyticsStore.isSecured(awaitRows("m", 1).getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testToolsetCalledBySecuredUser() {
        try (TestWebServer server = upstream()) {
            verify(callTool("authorization", "roles:legal"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("t", 1).getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testToolsetCalledByUserNotSecured() {
        try (TestWebServer server = upstream()) {
            verify(callTool("authorization", "roles:dev"), 200);
            assertFalse(analyticsStore.isSecured(awaitRows("t", 1).getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationOfSecuredUserCallsToolset() {
        AtomicReference<Response> inner = new AtomicReference<>();
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, APP_PATH, request -> {
                inner.set(callTool("api-key", request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });

            verify(send(HttpMethod.POST, APP_PATH, null, CHAT_BODY,
                    "content-type", "application/json", "authorization", "roles:legal"), 200);
            verify(inner.get(), 200);

            assertTrue(analyticsStore.isSecured(awaitRows("t", 1).getFirst()));
            assertTrue(analyticsStore.isSecured(awaitRows("app", 1).getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testErrorRowOfSecuredUser() {
        // a 400 Core answers itself keeps its request body for a caller that is not secured, see ErrorRowsApiTest
        verify(send(HttpMethod.POST, MODEL_PATH, null, "{not json",
                "content-type", "application/json", "authorization", "roles:legal"), 400);

        AnalyticsLogContext row = awaitRows("m", 1).getFirst();
        assertEquals(400, row.getResponseStatusCode());
        assertTrue(analyticsStore.isSecured(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredToolCallThatSucceeds() {
        AnalyticsLogContext row = callToolAnswered(200, TOOL_ANSWER, "application/json");
        assertTrue(analyticsStore.isSecured(row));
        assertEquals(new ToolTrace.Mcp("tools/call", "search", "success", null), ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredToolCallWithToolError() {
        AnalyticsLogContext row = callToolAnswered(200,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"no access\"}]}}",
                "application/json");
        assertEquals(new ToolTrace.Mcp("tools/call", "search", "tool_error", null), ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredToolCallWithJsonRpcError() {
        AnalyticsLogContext row = callToolAnswered(200,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"Unknown tool: search\"}}", "application/json");
        assertEquals(new ToolTrace.Mcp("tools/call", "search", "error", -32602L), ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredToolCallAnsweredAsEventStream() {
        String stream = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progress\":1}}\n\n"
                + "event: message\ndata: " + TOOL_ANSWER + "\n\n";
        AnalyticsLogContext row = callToolAnswered(200, stream, "text/event-stream");
        assertEquals(new ToolTrace.Mcp("tools/call", "search", "success", null), ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredMcpCallThatIsNotToolCall() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/t/mcp", 200, "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"tools\":[]}}",
                    "Content-Type", "application/json");
            verify(send(HttpMethod.POST, TOOLSET_PATH, null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}",
                    "content-type", "application/json", "accept", "application/json, text/event-stream",
                    "authorization", "roles:legal"), 200);
            assertEquals(new ToolTrace.Mcp("tools/list", null, "success", null), ToolTrace.mcp(awaitRows("t", 1).getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredToolCallRefusedByTheToolsetOrigin() {
        AnalyticsLogContext row = callToolAnswered(500, "{\"detail\":\"failed\"}", "application/json");
        assertEquals(500, row.getResponseStatusCode());
        assertEquals(new ToolTrace.Mcp("tools/call", "search", null, null), ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testToolCallRowThatKeepsItsBodies() {
        try (TestWebServer server = upstream()) {
            verify(callTool("authorization", "roles:dev"), 200);
            AnalyticsLogContext row = awaitRows("t", 1).getFirst();
            assertFalse(analyticsStore.isSecured(row));
            assertEquals(TOOL_CALL, row.getRequestBody().toString());
            assertEquals(new ToolTrace.Mcp("tools/call", "search", "success", null), ToolTrace.mcp(row));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredChatCompletionThatCallsTools() {
        AnalyticsLogContext row = callModelAnswered(CHAT_BODY, toolCallAnswer("search", "lookup"), "application/json");
        assertTrue(analyticsStore.isSecured(row));
        assertEquals(List.of("search", "lookup"), ToolTrace.toolCalls(row));
        assertNull(ToolTrace.mcp(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredStreamedChatCompletionThatCallsTool() {
        String stream = "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\","
                + "\"function\":{\"name\":\"search\",\"arguments\":\"\"}}]}}]}\n\n"
                + "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{}\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\n"
                + "data: [DONE]\n\n";
        AnalyticsLogContext row = callModelAnswered("{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                stream, "text/event-stream");
        assertNotNull(row.getAssembledStreamingResponse());
        assertEquals(List.of("search"), ToolTrace.toolCalls(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredChatCompletionWithManyToolCalls() {
        String[] names = new String[40];
        for (int i = 0; i < names.length; i++) {
            names[i] = "tool" + i;
        }
        AnalyticsLogContext row = callModelAnswered(CHAT_BODY, toolCallAnswer(names), "application/json");
        assertEquals(List.of(names).subList(0, 32), ToolTrace.toolCalls(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSecuredChatCompletionWithoutToolCalls() {
        AnalyticsLogContext row = callModel("authorization", "roles:legal");
        assertTrue(analyticsStore.isSecured(row));
        assertEquals(List.of(), ToolTrace.toolCalls(row));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSettingsBlobReplacesTheSubject() {
        try (TestWebServer server = upstream()) {
            // the blob has no analytics, so its subject is empty: nobody is secured
            verify(send(HttpMethod.PUT, SETTINGS_URL, null, "{}", "authorization", "admin"), 200);
            verify(postChat("authorization", "roles:legal"), 200);
            assertFalse(analyticsStore.isSecured(awaitRows("m", 1).getFirst()));

            // deleting the blob restores the file's subject
            verify(send(HttpMethod.DELETE, SETTINGS_URL, null, "", "authorization", "admin"), 204);
            verify(postChat("authorization", "roles:legal"), 200);
            assertTrue(analyticsStore.isSecured(awaitRows("m", 2).get(1)));
        }
    }

    private AnalyticsLogContext callModel(String header, String value) {
        try (TestWebServer server = upstream()) {
            verify(postChat(header, value), 200);
            return awaitRows("m", 1).getFirst();
        }
    }

    private AnalyticsLogContext callToolAnswered(int status, String answer, String contentType) {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/t/mcp", status, answer, "Content-Type", contentType);
            verify(callTool("authorization", "roles:legal"), status);
            return awaitRows("t", 1).getFirst();
        }
    }

    private AnalyticsLogContext callModelAnswered(String body, String answer, String contentType) {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, MODEL_PATH, 200, answer, "Content-Type", contentType);
            verify(send(HttpMethod.POST, MODEL_PATH, null, body, "content-type", "application/json", "authorization", "roles:legal"), 200);
            return awaitRows("m", 1).getFirst();
        }
    }

    private static String toolCallAnswer(String... names) {
        StringBuilder toolCalls = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            toolCalls.append(i == 0 ? "" : ",").append("{\"id\":\"call_").append(i).append("\",\"type\":\"function\",\"function\":{\"name\":\"")
                    .append(names[i]).append("\",\"arguments\":\"{}\"}}");
        }
        return "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"finish_reason\":\"tool_calls\",\"message\":{\"role\":\"assistant\",\"tool_calls\":[" + toolCalls + "]}}]}";
    }

    private Response callTool(String header, String value) {
        return send(HttpMethod.POST, TOOLSET_PATH, null, TOOL_CALL,
                "content-type", "application/json", "accept", "application/json, text/event-stream", header, value);
    }

    private Response postChat(String header, String value) {
        return send(HttpMethod.POST, MODEL_PATH, null, CHAT_BODY, "content-type", "application/json", header, value);
    }

    private List<AnalyticsLogContext> awaitRows(String deployment, int count) {
        awaitCondition(() -> rowsOf(deployment).size() >= count);
        return rowsOf(deployment);
    }

    private List<AnalyticsLogContext> rowsOf(String deployment) {
        return List.copyOf(analyticsRows).stream()
                .filter(row -> deployment.equals(row.getDeploymentName()))
                .toList();
    }

    private static TestWebServer upstream() {
        TestWebServer server = new TestWebServer(4848);
        server.map(HttpMethod.POST, MODEL_PATH,
                request -> TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json"));
        server.map(HttpMethod.POST, "/t/mcp", 200, TOOL_ANSWER, "Content-Type", "application/json");
        return server;
    }
}
