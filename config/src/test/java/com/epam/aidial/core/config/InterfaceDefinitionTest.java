package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InterfaceDefinitionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void everyApiHasItsOwnValue() {
        Set<String> values = new HashSet<>();
        for (KnownInterface api : KnownInterface.values()) {
            assertTrue(values.add(api.getValue()), "Two APIs are named " + api.getValue());
        }
    }

    @Test
    void everyEndpointHasItsOwnPathAndName() {
        Set<String> paths = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (InterfacePathMapping mapping : InterfacePathMapping.values()) {
            names.add(mapping.getValue());
        }
        for (InterfaceDefinition definition : InterfaceDefinitions.ALL) {
            for (InterfaceDefinition.Endpoint endpoint : definition.endpoints()) {
                assertTrue(paths.add(endpoint.method() + " " + endpoint.path()), "Two endpoints serve " + endpoint.path());
                assertTrue(names.add(endpoint.name()), "Two operations are named " + endpoint.name());
            }
        }
    }

    @Test
    void findsTheApiByItsValue() {
        assertSame(InterfaceType.OPENAI_RESPONSES, KnownInterface.find("openaiResponses"));
        assertSame(InterfaceDefinitions.GEMINI_DECISIONS, KnownInterface.find("geminiDecisions"));
        assertNull(KnownInterface.find("openaiImages"));
    }

    @Test
    void findsTheDefinitionByTheRequestPath() {
        assertSame(InterfaceDefinitions.TYPESAFE_SYSTEM_ONE, InterfaceDefinitions.findByPath("/typesafe/v1/systemone"));
        // Core's routes take any number of leading slashes
        assertSame(InterfaceDefinitions.TYPESAFE_SYSTEM_ONE, InterfaceDefinitions.findByPath("//typesafe/v1/systemone"));
        assertNull(InterfaceDefinitions.findByPath("/typesafe/v1/systemone/extra"));
        assertNull(InterfaceDefinitions.findByPath("/openai/v1/responses"));
    }

    @Test
    void noCachedPrefixUnlessGiven() {
        InterfaceDefinition definition = bare().model(JsonPointer.compile("/model")).usage(InterfaceDefinition.Usage.RESPONSES).build();

        assertEquals(List.of(), definition.getFieldsHashingOrder());
    }

    @Test
    void modelIsRequired() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> bare().usage(InterfaceDefinition.Usage.RESPONSES).build());

        assertEquals("API definition bare declares no model", e.getMessage());
    }

    @Test
    void usageIsRequired() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> bare().model(JsonPointer.compile("/model")).build());

        assertEquals("API definition bare declares no usage", e.getMessage());
    }

    private static InterfaceDefinition.InterfaceDefinitionBuilder bare() {
        return InterfaceDefinition.builder()
                .value("bare")
                .title("Bare")
                .operation("decisions")
                .endpoint(InterfaceDefinition.Endpoint.post("postBare", "/bare/v1/decide"))
                .apiPath("/v1/decide");
    }

    @Test
    void readsTheCountersWhereTheUsageSays() throws Exception {
        InterfaceDefinition.Usage usage = InterfaceDefinitions.GEMINI_DECISIONS.usage();
        JsonNode answer = MAPPER.readTree("""
                {"usage": {"total_input_tokens": 1000, "total_cached_tokens": 400, "total_output_tokens": 2, "total_tokens": 1003}}
                """);

        assertEquals(1000, usage.promptTokens(answer));
        assertEquals(2, usage.completionTokens(answer));
        assertEquals(1003, usage.totalTokens(answer));
        assertEquals(400, usage.cachedReadTokens(answer));
        // Gemini reports no cache writes
        assertEquals(0, usage.cachedWriteTokens(answer));
    }

    @Test
    void missingCounterIsZeroAndMissingTotalTheSumOfPromptAndCompletion() throws Exception {
        JsonNode answer = MAPPER.readTree("{\"usage\": {\"input_tokens\": 120, \"output_tokens\": 12}}");

        assertEquals(0, InterfaceDefinition.Usage.RESPONSES.cachedReadTokens(answer));
        assertEquals(132, InterfaceDefinition.Usage.RESPONSES.totalTokens(answer));
        assertEquals(0, InterfaceDefinition.Usage.RESPONSES.totalTokens(MAPPER.readTree("{}")));
    }

    @Test
    void anEndpointMatchesOnlyItsOwnPath() {
        InterfaceDefinition.Endpoint endpoint = InterfaceDefinition.Endpoint.post("postOpenaiDecisions", "/openai/v1/decisions");

        assertTrue(endpoint.matches("/openai/v1/decisions"));
        assertTrue(endpoint.matches("///openai/v1/decisions"));
        assertFalse(endpoint.matches("/openai/decisions"));
        assertFalse(endpoint.matches("openai/v1/decisions"));
    }
}
