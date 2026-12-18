package com.epam.aidial.core.server.encryption;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class EncryptedToolParametersTest {

    private static final String TOOLS = """
            [
              {"type": "function", "name": "spawn_agent", "parameters": {"type": "object", "properties": {
                "message": {"type": "string", "encrypted": true},
                "task_name": {"type": "string"}}}},
              {"type": "function", "name": "plain", "parameters": {"properties": {"q": {"type": "string"}}}},
              {"type": "namespace", "name": "agents", "description": "d", "tools": [
                {"type": "function", "name": "send_message", "parameters": {"properties": {
                  "target": {"type": "string"},
                  "message": {"type": "string", "encrypted": true}}}}]},
              {"type": "web_search"}
            ]
            """;

    private static JsonNode json(String text) throws Exception {
        return ProxyUtil.MAPPER.readTree(text);
    }

    @Test
    void readsFunctionsAndNamespacedFunctions() throws Exception {
        EncryptedToolParameters parameters = EncryptedToolParameters.from(json(TOOLS));

        assertEquals(Set.of("message"), parameters.resolveFor(json("{\"type\":\"function_call\",\"name\":\"spawn_agent\"}")));
        assertEquals(Set.of("message"), parameters.resolveFor(
                json("{\"type\":\"function_call\",\"namespace\":\"agents\",\"name\":\"send_message\"}")));
        // the namespace is part of the tool's identity
        assertEquals(Set.of(), parameters.resolveFor(json("{\"type\":\"function_call\",\"name\":\"send_message\"}")));
        assertEquals(Set.of(), parameters.resolveFor(json("{\"type\":\"function_call\",\"name\":\"plain\"}")));
        assertEquals(Set.of(), parameters.resolveFor(json("{\"type\":\"custom_tool_call\",\"name\":\"spawn_agent\"}")));
    }

    @Test
    void emptyWithoutMarkedParameters() throws Exception {
        assertSame(EncryptedToolParameters.EMPTY, EncryptedToolParameters.from(null));
        assertSame(EncryptedToolParameters.EMPTY, EncryptedToolParameters.from(json("{}")));
        assertSame(EncryptedToolParameters.EMPTY, EncryptedToolParameters.from(
                json("[{\"type\":\"function\",\"name\":\"plain\",\"parameters\":{\"properties\":{\"q\":{\"type\":\"string\"}}}}]")));
        assertTrue(EncryptedToolParameters.EMPTY.resolveFor(json("{\"type\":\"function_call\",\"name\":\"spawn_agent\"}")).isEmpty());
    }

    @Test
    void mergeKeepsBoth() throws Exception {
        EncryptedToolParameters first = EncryptedToolParameters.from(
                json("[{\"type\":\"function\",\"name\":\"a\",\"parameters\":{\"properties\":{\"x\":{\"encrypted\":true}}}}]"));
        EncryptedToolParameters second = EncryptedToolParameters.from(
                json("[{\"type\":\"function\",\"name\":\"b\",\"parameters\":{\"properties\":{\"y\":{\"encrypted\":true}}}}]"));

        EncryptedToolParameters merged = first.merge(second);

        assertEquals(Set.of("x"), merged.resolveFor(json("{\"type\":\"function_call\",\"name\":\"a\"}")));
        assertEquals(Set.of("y"), merged.resolveFor(json("{\"type\":\"function_call\",\"name\":\"b\"}")));
        assertSame(first, first.merge(EncryptedToolParameters.EMPTY));
        assertSame(second, EncryptedToolParameters.EMPTY.merge(second));
    }

    @Test
    void jsonRoundTrip() throws Exception {
        EncryptedToolParameters parameters = EncryptedToolParameters.from(json(TOOLS));

        String text = ProxyUtil.MAPPER.writeValueAsString(parameters);
        assertEquals("[{\"namespace\":\"agents\",\"name\":\"send_message\",\"parameters\":[\"message\"]},"
                + "{\"name\":\"spawn_agent\",\"parameters\":[\"message\"]}]", text);
        assertEquals(parameters, ProxyUtil.MAPPER.readValue(text, EncryptedToolParameters.class));
        assertSame(EncryptedToolParameters.EMPTY, ProxyUtil.MAPPER.readValue("[]", EncryptedToolParameters.class));
    }

    @Test
    void mergeUnitesTheParametersOfEachTool() throws Exception {
        EncryptedToolParameters request = EncryptedToolParameters.from(json("[{\"type\":\"function\",\"name\":\"send_message\","
                + "\"parameters\":{\"properties\":{\"message\":{\"encrypted\":true},\"payload\":{\"encrypted\":true}}}}]"));
        EncryptedToolParameters answer = EncryptedToolParameters.from(json("[{\"type\":\"function\",\"name\":\"send_message\","
                + "\"parameters\":{\"properties\":{\"message\":{\"encrypted\":true}}}}]"));

        assertEquals(Set.of("message", "payload"),
                request.merge(answer).resolveFor(json("{\"type\":\"function_call\",\"name\":\"send_message\"}")));
    }
}
