package com.epam.aidial.core.server.log;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

/**
 * What a row keeps of the tools its pass used (spec: analytics-log, "MCP call in a row" and "Tool calls in a secured
 * row"): for every MCP pass the JSON-RPC method, the tool name and, from the answer, the outcome; for a secured chat
 * completions pass the names of the answer's tool calls. Never an argument, a result or an error message.
 */
public final class ToolTrace {

    static final int MAX_TOOL_CALLS = 32;
    static final int MAX_NAME_LENGTH = 256;

    private ToolTrace() {
    }

    /**
     * @param outcome   {@code success}, {@code tool_error} or {@code error}; null without a JSON-RPC answer in a 2xx response
     * @param errorCode the JSON-RPC error code of an {@code error}
     */
    public record Mcp(String method, @Nullable String tool, @Nullable String outcome, @Nullable Long errorCode) {
    }

    /**
     * The MCP call of a row, or null for a pass that is not an MCP pass. The method and tool come from the request the
     * pass parsed, so a row without bodies has them too; the outcome needs the answer, so such a row has none.
     */
    @Nullable
    public static Mcp mcp(AnalyticsLogContext row) {
        if (row.getMcpMethod() == null) {
            return null;
        }
        Mcp mcp = new Mcp(cut(row.getMcpMethod()), row.getMcpTool() == null ? null : cut(row.getMcpTool()), null, null);
        JsonNode answer = is2xx(row) ? findJsonRpcAnswer(row.getResponseBody()) : null;
        return answer == null ? mcp : withOutcome(mcp, answer);
    }

    /**
     * The names of the tool calls in a chat completions row's 2xx answer, in order; empty for any other row, or one
     * whose bodies were dropped. Only a secured row writes them (see {@link #keepAnswerOnly}): a row with its bodies has
     * them there.
     */
    public static List<String> toolCalls(AnalyticsLogContext row) {
        return isChatCompletionsUri(row.getRequestUri()) && is2xx(row) ? findToolCallNames(row) : List.of();
    }

    /**
     * Whether a secured row keeps its answer until it is written, see {@link #keepAnswerOnly}: it still has its bodies,
     * and its pass is an MCP pass (for the outcome) or a chat completions pass (for the tool calls).
     */
    static boolean isTraced(AnalyticsLogContext row) {
        return !row.isBodiesOmitted() && (row.getMcpMethod() != null || isChatCompletionsUri(row.getRequestUri()));
    }

    /**
     * A copy of a secured traced row with only the answer {@link #mcp} and {@link #toolCalls} read: no request body, no answer of a response that is
     * not 2xx, and of a streamed chat completion only the merged stream, not the raw one.
     */
    static AnalyticsLogContext keepAnswerOnly(AnalyticsLogContext row) {
        boolean answer = is2xx(row);
        boolean assembled = row.getAssembledStreamingResponse() != null;
        return row.toBuilder()
                .requestBody(null)
                .responseBody(answer && !assembled ? row.getResponseBody() : null)
                .assembledStreamingResponse(answer ? row.getAssembledStreamingResponse() : null)
                .traceOnly(true)
                .build();
    }

    private static boolean isChatCompletionsUri(@Nullable String uri) {
        if (uri == null) {
            return false;
        }
        int queryIndex = uri.indexOf('?');
        String path = queryIndex < 0 ? uri : uri.substring(0, queryIndex);
        return path.endsWith("/chat/completions");
    }

    private static boolean is2xx(AnalyticsLogContext row) {
        return row.getResponseStatusCode() >= 200 && row.getResponseStatusCode() < 300;
    }

    private static Mcp withOutcome(Mcp mcp, JsonNode answer) {
        JsonNode error = answer.get("error");
        if (error != null && !error.isNull()) {
            JsonNode code = error.get("code");
            return new Mcp(mcp.method(), mcp.tool(), "error", code != null && code.isIntegralNumber() ? code.asLong() : null);
        }
        JsonNode isError = answer.path("result").get("isError");
        boolean toolError = isError != null && isError.isBoolean() && isError.booleanValue();
        return new Mcp(mcp.method(), mcp.tool(), toolError ? "tool_error" : "success", null);
    }

    /**
     * The last JSON-RPC message with {@code result} or {@code error}, from a JSON answer or from the {@code data:} lines
     * of an event stream; null when there is none or the answer does not parse. The notifications and server requests
     * of a stream have neither key.
     */
    @Nullable
    private static JsonNode findJsonRpcAnswer(@Nullable Buffer body) {
        if (body == null || body.length() == 0) {
            return null;
        }
        String text = body.toString(StandardCharsets.UTF_8);
        String trimmed = text.stripLeading();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return lastAnswer(parse(trimmed));
        }
        JsonNode answer = null;
        StringBuilder data = new StringBuilder();
        for (String line : text.split("\r\n|\r|\n", -1)) {
            if (line.isEmpty()) {
                answer = lastAnswer(answer, data);
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                String value = line.substring("data:".length());
                data.append(value.startsWith(" ") ? value.substring(1) : value);
            }
        }
        return lastAnswer(answer, data);
    }

    private static JsonNode lastAnswer(@Nullable JsonNode answer, StringBuilder data) {
        if (data.isEmpty()) {
            return answer;
        }
        JsonNode event = lastAnswer(parse(data.toString()));
        data.setLength(0);
        return event == null ? answer : event;
    }

    @Nullable
    private static JsonNode lastAnswer(@Nullable JsonNode message) {
        if (message == null) {
            return null;
        }
        if (message.isArray()) {
            JsonNode answer = null;
            for (JsonNode element : message) {
                if (isAnswer(element)) {
                    answer = element;
                }
            }
            return answer;
        }
        return isAnswer(message) ? message : null;
    }

    private static boolean isAnswer(JsonNode message) {
        return message.isObject() && (message.has("result") || message.has("error"));
    }

    /**
     * The names of {@code choices[].message.tool_calls[].function.name}, from the merged stream when there is one, else
     * from the response body.
     */
    private static List<String> findToolCallNames(AnalyticsLogContext row) {
        String assembled = row.getAssembledStreamingResponse();
        Buffer body = row.getResponseBody();
        JsonNode answer = assembled != null ? parse(assembled) : body == null ? null : parse(body.toString(StandardCharsets.UTF_8));
        if (answer == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (JsonNode choice : answer.path("choices")) {
            for (JsonNode toolCall : choice.path("message").path("tool_calls")) {
                JsonNode name = toolCall.path("function").get("name");
                if (name != null && name.isTextual()) {
                    names.add(cut(name.textValue()));
                    if (names.size() == MAX_TOOL_CALLS) {
                        return names;
                    }
                }
            }
        }
        return names;
    }

    @Nullable
    private static JsonNode parse(String json) {
        try {
            return ProxyUtil.MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            // an answer that does not parse gets no outcome or tool calls; the row is still written
            return null;
        }
    }

    private static String cut(String name) {
        return name.length() > MAX_NAME_LENGTH ? GfLogStore.truncate(name, MAX_NAME_LENGTH) : name;
    }
}
