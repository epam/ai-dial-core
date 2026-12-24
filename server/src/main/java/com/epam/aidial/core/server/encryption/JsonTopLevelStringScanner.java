package com.epam.aidial.core.server.encryption;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;

import javax.annotation.Nullable;

/**
 * Finds, in the JSON text of function call arguments fed chunk by chunk, where the string value of each member of the
 * top-level object starts: the index just after its opening quote. Between chunks it keeps only a few fields, so
 * streamed arguments are scanned without buffering, and feeding a text in any split gives the same positions.
 */
final class JsonTopLevelStringScanner {

    interface Listener {
        /**
         * @param key   the member name as written between its quotes, escapes included (see {@link JsonTopLevelStringScanner#decodeKey});
         *              {@code null} when longer than the scanner keeps
         * @param index the index in the current chunk just after the opening quote of the value
         */
        void onStringValue(@Nullable String key, int index);
    }

    private static final int MAX_KEY_LENGTH = 256;

    private final StringBuilder key = new StringBuilder();
    private int depth;
    private boolean inString;
    private boolean escaped;
    private boolean readingKey;
    private boolean keyTooLong;
    private boolean afterColon;
    @Nullable
    private String lastKey;

    void feed(String chunk, Listener listener) {
        for (int i = 0; i < chunk.length(); i++) {
            char c = chunk.charAt(i);
            if (inString) {
                readStringChar(c);
                continue;
            }
            switch (c) {
                case '"' -> {
                    inString = true;
                    if (depth == 1 && !afterColon) {
                        readingKey = true;
                        keyTooLong = false;
                        key.setLength(0);
                    } else if (depth == 1) {
                        afterColon = false;
                        listener.onStringValue(lastKey, i + 1);
                    }
                }
                case '{', '[' -> {
                    if (depth == 1) {
                        afterColon = false;
                    }
                    depth++;
                }
                case '}', ']' -> depth--;
                case ':' -> afterColon = depth == 1;
                case ',' -> {
                    if (depth == 1) {
                        afterColon = false;
                    }
                }
                case ' ', '\t', '\n', '\r' -> {
                    // insignificant whitespace
                }
                default -> {
                    // a number, true, false or null
                    if (depth == 1) {
                        afterColon = false;
                    }
                }
            }
        }
    }

    private void readStringChar(char c) {
        if (escaped) {
            escaped = false;
        } else if (c == '\\') {
            escaped = true;
        } else if (c == '"') {
            inString = false;
            if (readingKey) {
                readingKey = false;
                lastKey = keyTooLong ? null : key.toString();
            }
            return;
        }
        if (readingKey) {
            if (key.length() < MAX_KEY_LENGTH) {
                key.append(c);
            } else {
                keyTooLong = true;
            }
        }
    }

    /**
     * Decodes the escapes of a member name as written between its quotes, so a name with an escaped letter matches;
     * {@code null} when it is not a valid JSON string.
     */
    @Nullable
    static String decodeKey(String written) {
        if (written.indexOf('\\') < 0) {
            return written;
        }
        try {
            return ProxyUtil.MAPPER.readValue("\"" + written + "\"", String.class);
        } catch (JsonProcessingException e) {
            // not a valid JSON string: no parameter has this name
            return null;
        }
    }
}
