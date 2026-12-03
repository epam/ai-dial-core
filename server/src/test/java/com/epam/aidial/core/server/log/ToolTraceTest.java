package com.epam.aidial.core.server.log;

import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ToolTraceTest {

    private static final String RESULT = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}";
    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}";

    @Test
    void testMcpRowWithoutBodiesHasNoOutcome() {
        AnalyticsLogContext row = mcp(RESULT).build().withoutBodies();
        assertEquals(new ToolTrace.Mcp("tools/call", "search", null, null), ToolTrace.mcp(row));
    }

    @Test
    void testChatRowWithoutBodiesHasNoToolCalls() {
        String answer = "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"a\"}}]}}]}";
        assertEquals(List.of(), ToolTrace.toolCalls(chat().responseBody(Buffer.buffer(answer)).build().withoutBodies()));
    }

    @Test
    void testPassThatIsNeitherMcpNorChatCompletions() {
        AnalyticsLogContext row = row().requestUri("/openai/deployments/e/embeddings").responseBody(Buffer.buffer("{}")).build();
        assertNull(ToolTrace.mcp(row));
        assertEquals(List.of(), ToolTrace.toolCalls(row));
    }

    @Test
    void testJsonRpcErrorWithoutCode() {
        assertEquals(new ToolTrace.Mcp("tools/call", "search", "error", null),
                ToolTrace.mcp(mcp("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"message\":\"boom\"}}").build()));
    }

    @Test
    void testIsErrorThatIsNotBoolean() {
        assertEquals("success", outcome("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":\"true\"}}"));
    }

    @Test
    void testAnswerInBatch() {
        assertEquals("tool_error", outcome("[" + NOTIFICATION + ",{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":true}}]"));
    }

    @Test
    void testAnswerThatDoesNotParse() {
        assertNull(outcome("{not json"));
    }

    @Test
    void testEmptyAnswer() {
        assertNull(outcome(""));
    }

    @Test
    void testNotificationOnly() {
        assertNull(outcome(NOTIFICATION));
    }

    @Test
    void testEventStreamTakesTheLastAnswer() {
        String stream = "event: message\r\ndata: " + RESULT + "\r\n\r\n"
                + "data:" + NOTIFICATION + "\r\n\r\n"
                + "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-1}}";
        assertEquals("error", outcome(stream));
    }

    @Test
    void testEventStreamWithMultiLineData() {
        assertEquals("success", outcome("data: {\"jsonrpc\":\"2.0\",\ndata: \"id\":1,\"result\":{}}\n\n"));
    }

    @Test
    void testEventStreamSkipsAnEventThatDoesNotParse() {
        assertEquals("success", outcome("data: " + RESULT + "\n\ndata: {not json\n\n"));
    }

    @Test
    void testNon2xxAnswerHasNoOutcome() {
        assertNull(ToolTrace.mcp(mcp(RESULT).responseStatusCode(502).build()).outcome());
    }

    @Test
    void testToolNameIsCut() {
        String name = "t".repeat(300);
        assertEquals(256, ToolTrace.mcp(mcp(RESULT).mcpTool(name).build()).tool().length());
    }

    @Test
    void testToolCallsOfEveryChoiceInOrder() {
        String answer = "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"a\"}},{\"function\":{\"name\":\"b\"}}]}},"
                + "{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"c\"}},{\"function\":{\"arguments\":\"{}\"}}]}}]}";
        assertEquals(List.of("a", "b", "c"), ToolTrace.toolCalls(chat().responseBody(Buffer.buffer(answer)).build()));
    }

    @Test
    void testToolCallsFromTheMergedStreamFirst() {
        String merged = "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"merged\"}}]}}]}";
        AnalyticsLogContext row = chat().responseBody(Buffer.buffer("data: {}\n\n")).assembledStreamingResponse(merged).build();
        assertEquals(List.of("merged"), ToolTrace.toolCalls(row));
    }

    @Test
    void testToolCallsOfAnAnswerThatDoesNotParse() {
        assertEquals(List.of(), ToolTrace.toolCalls(chat().responseBody(Buffer.buffer("{not json")).build()));
    }

    @Test
    void testToolCallsOfFailedAnswer() {
        String answer = "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"a\"}}]}}]}";
        assertEquals(List.of(), ToolTrace.toolCalls(chat().responseBody(Buffer.buffer(answer)).responseStatusCode(500).build()));
    }

    @Test
    void testChatCompletionsPathWithQuery() {
        String answer = "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"a\"}}]}}]}";
        AnalyticsLogContext row = chat().requestUri("/openai/deployments/m/chat/completions?api-version=1").responseBody(Buffer.buffer(answer)).build();
        assertEquals(List.of("a"), ToolTrace.toolCalls(row));
    }

    private static String outcome(String answer) {
        return ToolTrace.mcp(mcp(answer).build()).outcome();
    }

    private static AnalyticsLogContext.AnalyticsLogContextBuilder mcp(String answer) {
        return row().requestUri("/v1/toolset/t/mcp").mcpMethod("tools/call").mcpTool("search").responseBody(Buffer.buffer(answer));
    }

    private static AnalyticsLogContext.AnalyticsLogContextBuilder chat() {
        return row().requestUri("/openai/deployments/m/chat/completions");
    }

    private static AnalyticsLogContext.AnalyticsLogContextBuilder row() {
        return AnalyticsLogContext.builder().responseStatusCode(200);
    }
}
