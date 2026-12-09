package com.epam.aidial.core.server.token;

import io.vertx.core.buffer.Buffer;
import lombok.experimental.UtilityClass;

import java.nio.charset.StandardCharsets;

/**
 * Tells how a response body ends, without quoting it: the body holds the user's text, so only a name from a closed
 * set or a short token made of letters, dots and underscores is ever returned.
 */
@UtilityClass
public class ResponseEnding {

    private static final String RESPONSES_EVENT = "\"type\":\"response.";
    private static final String DONE = "[DONE]";
    private static final int MAX_NAME_LENGTH = 40;

    /**
     * Returns the last Responses API event type found ({@code response.completed}, {@code response.failed}, ...),
     * {@code [DONE]} for a Chat Completions stream that finished, {@code error} for a body with an error object and no
     * event, otherwise {@code none}.
     */
    public String describe(Buffer body) {
        if (body == null || body.length() == 0) {
            return "empty";
        }
        String text = body.toString(StandardCharsets.ISO_8859_1);
        int event = text.lastIndexOf(RESPONSES_EVENT);
        if (event >= 0) {
            return "response." + readName(text, event + RESPONSES_EVENT.length());
        }
        if (text.contains(DONE)) {
            return DONE;
        }
        return text.contains("\"error\"") ? "error" : "none";
    }

    private static String readName(String text, int start) {
        int end = start;
        while (end < text.length() && end - start < MAX_NAME_LENGTH && isNameChar(text.charAt(end))) {
            end++;
        }
        return text.substring(start, end);
    }

    private static boolean isNameChar(char c) {
        return c >= 'a' && c <= 'z' || c == '_' || c == '.';
    }
}
