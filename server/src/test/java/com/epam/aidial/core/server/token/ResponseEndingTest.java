package com.epam.aidial.core.server.token;

import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResponseEndingTest {

    @Test
    void testStreamingEndings() {
        assertEquals("empty", ResponseEnding.describe(null, true));
        assertEquals("empty", ResponseEnding.describe(Buffer.buffer(), true));
        assertEquals("response.failed", describeStream("""
                data: {"type":"response.created","response":{"usage":null}}

                data: { "type" : "response.failed", "response":{"error":{"message":"secret text"}} }

                """));
        assertEquals("response.completed", describeStream("""
                data: {"type":"response.output_text.delta","delta":"hi"}

                data: {"type":"response.completed","response":{"usage":{"total_tokens":1}}}

                """));
        assertEquals("response.incomplete", describeStream("data: {\"type\":\"response.incomplete\"}\r\n\r\n"));
        assertEquals("response.failed", describeStream("event: response.failed\ndata: {}\n\n"));
        assertEquals("[DONE]", describeStream("data: {\"choices\":[]}\n\ndata: [DONE]\n\n"));
        assertEquals("error", describeStream("data: {\"error\":{\"message\":\"x\"}}\n\n"));
        assertEquals("none", describeStream("data: {\"choices\":[]}\n\n"));
    }

    @Test
    void testPrivacyAndStructuralMatching() {
        assertEquals("response.completed", describeStream("""
                data: {"type":"response.completed","output":{"type":"response.secret"}}

                """));
        assertEquals("response.other", describeStream("data: {\"type\":\"response.secret\"}\n\n"));
        assertEquals("response.other", describeStream("event: response.secret\ndata: {}\n\n"));
        assertEquals("none", describeStream("data: {\"content\":\"[DONE]\",\"error_text\":\"error\"}\n\n"));
        assertEquals("none", describeStream("data: {\"nested\":{\"error\":{\"message\":\"secret\"}}}\n\n"));
        assertEquals("none", describeStream("data: {\"type\":\"response.completed\"} trailing\n\n"));
        assertEquals("none", describeStream("data: {\"type\":\"response.failed\"}\n\ndata: {\"type\":\"response.completed\"}"));
        assertEquals("none", describeStream("data: [DONE]\n"));
        assertEquals("none", describeStream("data: {\"content\":\"秘密\"}\n\n"));
    }

    @Test
    void testNonStreaming() {
        assertEquals("error", ResponseEnding.describe(Buffer.buffer("{\"error\":{\"message\":\"secret\"}}"), false));
        assertEquals("none", ResponseEnding.describe(Buffer.buffer("{\"content\":\"[DONE]\"}"), false));
        assertEquals("none", ResponseEnding.describe(Buffer.buffer("{\"nested\":{\"error\":{}}}"), false));
        assertEquals("none", ResponseEnding.describe(Buffer.buffer("data: [DONE]\n\n"), false));
    }

    private String describeStream(String body) {
        return ResponseEnding.describe(Buffer.buffer(body), true);
    }
}
