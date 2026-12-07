package com.epam.aidial.core.server.log;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;

import java.nio.charset.StandardCharsets;
import javax.annotation.Nullable;

/**
 * What an MCP row keeps of the tool its pass called (spec: analytics-log, "MCP call in a row"): the JSON-RPC method, the
 * tool name and, from the answer, the outcome. Never an argument, a result or an error message.
 */
public final class ToolTrace {

    static final int MAX_NAME_LENGTH = 256;
    // an answer longer than a body the log writer writes whole is not parsed for the trace
    static final int MAX_ANSWER_LENGTH = GfLogStore.MAX_BODY_SIZE_BYTES;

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
     * pass parsed, so a row without bodies has them too; the outcome needs the answer, so such a row has none, unless
     * {@link #readTrace} read it before the bodies were dropped.
     */
    @Nullable
    public static Mcp mcp(AnalyticsLogContext row) {
        if (row.getTracedMcp() != null) {
            return row.getTracedMcp();
        }
        McpCall call = row.getMcpCall();
        if (call == null) {
            return null;
        }
        Mcp mcp = new Mcp(cut(call.method()), call.tool() == null ? null : cut(call.tool()), null, null);
        JsonNode answer = is2xx(row) ? findJsonRpcAnswer(row.getResponseBody()) : null;
        return answer == null ? mcp : withOutcome(mcp, answer);
    }

    /**
     * Whether a secured row reads its outcome from its answer, see {@link #readTrace}: it still has its bodies, and its
     * pass is an MCP pass.
     */
    static boolean isTraced(AnalyticsLogContext row) {
        return !row.isBodiesOmitted() && row.getMcpCall() != null;
    }

    /**
     * A copy of a secured MCP row without bodies that holds what {@link #mcp} read from its answer, so the answer is
     * released when the row is queued, before the log writer runs, and the outcome does not depend on how far behind
     * the writer is.
     */
    static AnalyticsLogContext readTrace(AnalyticsLogContext row) {
        return row.toBuilder().tracedMcp(mcp(row)).build().withoutBodies();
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
        if (body == null || body.length() == 0 || body.length() > MAX_ANSWER_LENGTH) {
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

    @Nullable
    private static JsonNode parse(String json) {
        try {
            return ProxyUtil.MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            // an answer that does not parse gets no outcome; the row is still written
            return null;
        }
    }

    private static String cut(String name) {
        return name.length() > MAX_NAME_LENGTH ? GfLogStore.truncate(name, MAX_NAME_LENGTH) : name;
    }
}
