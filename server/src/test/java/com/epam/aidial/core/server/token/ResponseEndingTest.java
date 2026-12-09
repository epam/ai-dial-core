package com.epam.aidial.core.server.token;

import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResponseEndingTest {

    @Test
    void testDescribe() {
        assertEquals("empty", ResponseEnding.describe(null));
        assertEquals("empty", ResponseEnding.describe(Buffer.buffer()));
        assertEquals("response.failed", ResponseEnding.describe(Buffer.buffer("""
                data: {"type":"response.created","response":{"usage":null}}

                data: {"type":"response.failed","response":{"usage":null,"error":{"message":"secret text"}}}

                """)));
        assertEquals("response.completed", ResponseEnding.describe(Buffer.buffer("""
                data: {"type":"response.output_text.delta","delta":"hi"}

                data: {"type":"response.completed","response":{"usage":{"total_tokens":1}}}

                """)));
        assertEquals("[DONE]", ResponseEnding.describe(Buffer.buffer("data: {\"choices\":[]}\n\ndata: [DONE]\n\n")));
        assertEquals("error", ResponseEnding.describe(Buffer.buffer("data: {\"error\":{\"message\":\"x\"}}\n\n")));
        assertEquals("none", ResponseEnding.describe(Buffer.buffer("data: {\"choices\":[]}\n\n")));
    }
}
