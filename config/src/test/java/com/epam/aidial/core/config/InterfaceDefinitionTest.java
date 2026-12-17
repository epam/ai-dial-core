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
        for (InterfaceDefinition definition : InterfaceDefinition.values()) {
            for (InterfaceDefinition.Operation operation : definition.operations()) {
                assertTrue(paths.add(operation.method() + " " + operation.path()), "Two operations serve " + operation.path());
                assertTrue(names.add(operation.name()), "Two operations are named " + operation.name());
            }
        }
    }

    @Test
    void findsTheApiByItsValue() {
        assertSame(InterfaceType.OPENAI_RESPONSES, KnownInterface.find("openaiResponses"));
        assertSame(InterfaceDefinition.GEMINI_DECISIONS, KnownInterface.find("geminiDecisions"));
        assertNull(KnownInterface.find("openaiImages"));
    }

    @Test
    void findsTheDefinitionByTheRequestPath() {
        assertSame(InterfaceDefinition.TYPESAFE_SYSTEM_ONE, InterfaceDefinition.findByPath("/typesafe/v1/systemone"));
        // Core's routes take any number of leading slashes
        assertSame(InterfaceDefinition.TYPESAFE_SYSTEM_ONE, InterfaceDefinition.findByPath("//typesafe/v1/systemone"));
        assertNull(InterfaceDefinition.findByPath("/typesafe/v1/systemone/extra"));
        assertNull(InterfaceDefinition.findByPath("/openai/v1/responses"));
    }

    @Test
    void noCachedPrefixUnlessGiven() {
        InterfaceDefinition.Definition definition = bare().modelPointer(JsonPointer.compile("/model")).usagePaths(InterfaceDefinition.UsagePaths.RESPONSES).build();

        assertEquals(List.of(), definition.fieldsHashingOrder());
    }

    @Test
    void modelIsRequired() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> bare().usagePaths(InterfaceDefinition.UsagePaths.RESPONSES).build());

        assertEquals("Interface definition bare declares no model", e.getMessage());
    }

    @Test
    void usageIsRequired() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> bare().modelPointer(JsonPointer.compile("/model")).build());

        assertEquals("Interface definition bare declares no usage", e.getMessage());
    }

    private static InterfaceDefinition.Definition.DefinitionBuilder bare() {
        return InterfaceDefinition.Definition.builder()
                .value("bare")
                .displayName("Bare")
                .genAiOperation("decisions")
                .operation(InterfaceDefinition.Operation.post("postBare", "/bare/v1/decide", "/v1/decide"));
    }

    @Test
    void readsTheCountersWhereTheUsageSays() throws Exception {
        InterfaceDefinition.UsagePaths usage = InterfaceDefinition.GEMINI_DECISIONS.usagePaths();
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

        assertEquals(0, InterfaceDefinition.UsagePaths.RESPONSES.cachedReadTokens(answer));
        assertEquals(132, InterfaceDefinition.UsagePaths.RESPONSES.totalTokens(answer));
        assertEquals(0, InterfaceDefinition.UsagePaths.RESPONSES.totalTokens(MAPPER.readTree("{}")));
    }

    @Test
    void anEndpointMatchesOnlyItsOwnPath() {
        InterfaceDefinition.Operation operation = InterfaceDefinition.Operation.post("postOpenaiDecisions", "/openai/v1/decisions", "/v1/decisions");

        assertTrue(operation.matches("/openai/v1/decisions"));
        assertTrue(operation.matches("///openai/v1/decisions"));
        assertFalse(operation.matches("/openai/decisions"));
        assertFalse(operation.matches("openai/v1/decisions"));
    }
}
