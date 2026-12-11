package com.epam.aidial.core.server.token;

import com.epam.aidial.core.server.sse.SseEvent;
import com.epam.aidial.core.server.sse.SseEventListener;
import com.epam.aidial.core.server.sse.SseParser;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import lombok.experimental.UtilityClass;

/**
 * Describes a response ending using fixed labels, without logging response content.
 */
@UtilityClass
public class ResponseEnding {

    private static final String DONE = "[DONE]";

    /**
     * Describes the last complete SSE event, or a non-streaming JSON error. Unknown Responses API event types are
     * reported as {@code response.other}; malformed or incomplete data is reported as {@code none}.
     */
    public String describe(Buffer body, boolean eventStream) {
        if (body == null || body.length() == 0) {
            return "empty";
        }
        if (!eventStream) {
            return describeJson(body.toString(), null);
        }
        if (!endsWithBlankLine(body)) {
            return "none";
        }

        LastEvent listener = new LastEvent();
        SseParser parser = new SseParser(512, listener);
        try {
            parser.parse(body);
        } finally {
            parser.close();
        }
        // Do not flush the parser: an unfinished event must not be mistaken for a complete one.
        return listener.data == null ? "none" : describeJson(listener.data, listener.type);
    }

    private boolean endsWithBlankLine(Buffer body) {
        int index = body.length() - 1;
        for (int line = 0; line < 2; line++) {
            if (index < 0 || (body.getByte(index) != '\n' && body.getByte(index) != '\r')) {
                return false;
            }
            if (body.getByte(index--) == '\n' && index >= 0 && body.getByte(index) == '\r') {
                index--;
            }
        }
        return true;
    }

    private String describeJson(String data, String eventType) {
        if (eventType != null && DONE.equals(data)) {
            return DONE;
        }
        try {
            JsonNode root = ProxyUtil.MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(data);
            if (root == null || !root.isObject()) {
                return "none";
            }
            if (eventType != null) {
                JsonNode type = root.get("type");
                String name = type != null && type.isTextual() ? type.textValue() : eventType;
                return switch (name) {
                    case "response.completed" -> "response.completed";
                    case "response.failed" -> "response.failed";
                    case "response.incomplete" -> "response.incomplete";
                    default -> name.startsWith("response.") ? "response.other" : errorOrNone(root);
                };
            }
            return errorOrNone(root);
        } catch (JsonProcessingException ignored) {
            return "none";
        }
    }

    private String errorOrNone(JsonNode root) {
        return root.path("error").isObject() ? "error" : "none";
    }

    private static class LastEvent implements SseEventListener {
        private String data;
        private String type;

        @Override
        public void onEvent(SseEvent event) {
            if (!event.getData().isEmpty()) {
                data = event.getData();
                type = event.getEvent();
            }
        }

        @Override
        public void onComment(String comment) {
        }

        @Override
        public void onComplete() {
        }
    }
}
