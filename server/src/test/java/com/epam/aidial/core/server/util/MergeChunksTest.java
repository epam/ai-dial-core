package com.epam.aidial.core.server.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class MergeChunksTest {

    @Test
    public void testMerge() throws IOException {
        try (InputStream in = MergeChunksTest.class.getResourceAsStream("/merge_chunks-test-cases.json")) {
            ArrayNode tests = (ArrayNode) ProxyUtil.MAPPER.readTree(in);
            for (JsonNode test : tests) {
                ArrayNode chunks = (ArrayNode) test.get("chunks");
                JsonNode error = test.get("error");
                JsonNode res = test.get("result");
                JsonNode desc = test.get("description");
                if (error != null) {
                    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> MergeChunks.merge(toChunks(chunks)), desc == null ? "Fail" : desc.asText());
                    assertEquals(e.getMessage(), error.asText(), desc == null ? "Fail" : desc.asText());
                } else {
                    assertEquals(res, MergeChunks.merge(toChunks(chunks)), desc == null ? "Fail" : desc.asText());
                }
            }
        }

    }

    @Test
    public void testMergerEqualsMergeOfEachChunk() {
        Random random = new Random(1);
        List<JsonNode> chunks = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            ObjectNode choice = ProxyUtil.MAPPER.createObjectNode().put("index", random.nextInt(3));
            ObjectNode delta = choice.putObject("delta");
            delta.put("content", "word" + i + " ");
            if (random.nextBoolean()) {
                ObjectNode call = delta.putArray("tool_calls").addObject().put("index", random.nextInt(2));
                call.putObject("function").put("arguments", "{\"a\":" + i + "}");
            }
            if (random.nextInt(10) == 0) {
                choice.put("finish_reason", "stop");
            }
            ObjectNode chunk = ProxyUtil.MAPPER.createObjectNode().put("id", "id" + i);
            chunk.putArray("choices").add(choice);
            chunks.add(chunk);
        }

        JsonNode expected = null;
        for (JsonNode chunk : chunks) {
            expected = MergeChunks.merge(expected, chunk.deepCopy());
        }
        MergeChunks.Merger merger = new MergeChunks.Merger();
        for (JsonNode chunk : chunks) {
            merger.add(chunk.deepCopy());
        }

        assertEquals(expected, merger.result());
    }

    @Test
    public void testNullDoesNotFlushBufferedText() {
        ObjectNode target = ProxyUtil.MAPPER.createObjectNode().put("content", "a");
        MergeChunks.Merger merger = new MergeChunks.Merger(target);
        merger.add(ProxyUtil.MAPPER.createObjectNode().put("content", "b"));
        merger.add(ProxyUtil.MAPPER.createObjectNode().putNull("content"));

        // The concatenation remains buffered until result(), even across null chunks.
        assertEquals("a", target.get("content").asText());
        merger.add(ProxyUtil.MAPPER.createObjectNode().put("content", "c"));
        assertEquals("abc", merger.result().get("content").asText());
    }

    @Test
    public void testMergerKeepsErrorMessageOfTextMergedWithNumber() {
        MergeChunks.Merger merger = new MergeChunks.Merger();
        merger.add(ProxyUtil.MAPPER.createObjectNode().put("a", "x"));
        merger.add(ProxyUtil.MAPPER.createObjectNode().put("a", "y"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> merger.add(ProxyUtil.MAPPER.createObjectNode().put("a", 1)));

        assertEquals("Can't merge 1 into xy at path a", e.getMessage());
    }

    private List<JsonNode> toChunks(ArrayNode arrays) {
        List<JsonNode> chunks = new ArrayList<>();
        for (var node : arrays) {
            chunks.add(node);
        }
        return chunks;
    }
}
