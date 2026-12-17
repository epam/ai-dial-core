package com.epam.aidial.core.server.function.request;

import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.server.data.cache.CachePrefixPath;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InterfaceDefinitionRequestTest {

    private static final List<String> NODE_ORDER = List.of("prefix.body.input");

    @Test
    void stringInputIsOneItem() throws JsonProcessingException {
        List<CacheKey> keys = request("{\"input\": \"Hello\", \"questions\": []}").buildCacheKeys(NODE_ORDER);

        assertEquals(List.of("prefix.body.input[0]"), keys.stream().map(CacheKey::path).toList());
        assertFalse(keys.getFirst().hasBreakpoint());
    }

    @Test
    void arrayInputGivesOneCumulativeKeyPerItem() throws JsonProcessingException {
        List<CacheKey> keys = request("{\"input\": [\"a\", \"b\"], \"questions\": []}").buildCacheKeys(NODE_ORDER);

        assertEquals(List.of("prefix.body.input[0]", "prefix.body.input[1]"), keys.stream().map(CacheKey::path).toList());
        assertNotEquals(keys.get(0).hash(), keys.get(1).hash());
    }

    @Test
    void changingTheFirstItemChangesEveryKey() throws JsonProcessingException {
        List<CacheKey> original = request("{\"input\": [\"a\", \"b\"]}").buildCacheKeys(NODE_ORDER);
        List<CacheKey> changed = request("{\"input\": [\"c\", \"b\"]}").buildCacheKeys(NODE_ORDER);

        assertNotEquals(original.get(0).hash(), changed.get(0).hash());
        assertNotEquals(original.get(1).hash(), changed.get(1).hash());
    }

    @Test
    void otherFieldsAreNotPartOfThePrefix() throws JsonProcessingException {
        List<CacheKey> original = request("{\"model\": \"m\", \"input\": [\"a\", \"b\"], \"questions\": [{\"name\": \"q1\"}]}").buildCacheKeys(NODE_ORDER);
        List<CacheKey> other = request("{\"model\": \"n\", \"input\": [\"a\", \"b\"], \"questions\": [{\"name\": \"q2\"}],"
                + " \"prompt_cache_key\": \"k\", \"prompt_cache_options\": {\"ttl\": \"30m\"}}").buildCacheKeys(NODE_ORDER);

        assertEquals(original, other);
    }

    @Test
    void longerInputKeepsTheEarlierKeys() throws JsonProcessingException {
        List<CacheKey> shorter = request("{\"input\": [\"a\"]}").buildCacheKeys(NODE_ORDER);
        List<CacheKey> longer = request("{\"input\": [\"a\", \"b\"]}").buildCacheKeys(NODE_ORDER);

        assertEquals(shorter.getFirst(), longer.getFirst());
    }

    @Test
    void theHashDiffersFromTheResponsesOneForTheSameInput() throws JsonProcessingException {
        String body = "{\"input\": \"Hello\"}";

        CacheKey decisions = request(body).buildCacheKeys(NODE_ORDER).getFirst();
        CacheKey responses = new ResponsesApiRequest((ObjectNode) ProxyUtil.MAPPER.readTree(body)).buildCacheKeys(NODE_ORDER).getFirst();

        assertEquals(responses.path(), decisions.path());
        assertNotEquals(responses.hash(), decisions.hash());
    }

    @Test
    void nodeTheBodyLacksGivesNoKeys() throws JsonProcessingException {
        assertTrue(request("{\"input\": \"a\"}").buildCacheKeys(List.of("prefix.body.tools")).isEmpty());
    }

    @Test
    void nodeOutsideThePrefixGrammarGivesNoKeys() throws JsonProcessingException {
        assertTrue(request("{\"state\": \"a\"}").buildCacheKeys(List.of("prefix.body.state")).isEmpty());
    }

    @Test
    void theHashDiffersBetweenDefinitionsForTheSameInput() throws JsonProcessingException {
        ObjectNode body = (ObjectNode) ProxyUtil.MAPPER.readTree("{\"input\": \"Hello\"}");

        CacheKey openai = new InterfaceDefinitionRequest(InterfaceDefinition.OPENAI_DECISIONS, body).buildCacheKeys(NODE_ORDER).getFirst();
        CacheKey gemini = new InterfaceDefinitionRequest(InterfaceDefinition.GEMINI_DECISIONS, body).buildCacheKeys(NODE_ORDER).getFirst();

        assertEquals(openai.path(), gemini.path());
        assertNotEquals(openai.hash(), gemini.hash());
    }

    @Test
    void modelThatIsNoTextReadsAsNoModel() throws JsonProcessingException {
        for (String model : List.of("null", "5", "true", "{}", "[]")) {
            assertEquals("", request("{\"model\": " + model + ", \"input\": []}").getModel(), model);
        }
        assertEquals("", request("{\"input\": []}").getModel());
        assertEquals("m", request("{\"model\": \"m\"}").getModel());
    }

    @Test
    void everyDefinitionDeclaresPrefixNodesTheGrammarParses() {
        for (InterfaceDefinition definition : InterfaceDefinition.values()) {
            for (String designator : definition.getFieldsHashingOrder()) {
                assertNotNull(CachePrefixPath.parseNode(designator), definition.getValue() + ": " + designator);
            }
        }
    }

    @Test
    void readsAndWritesTheModelWhereTheDefinitionSays() throws JsonProcessingException {
        InterfaceDefinition.Definition definition = InterfaceDefinition.Definition.builder()
                .value("nested")
                .displayName("Nested")
                .genAiOperation("decisions")
                .modelPointer(JsonPointer.compile("/target/model"))
                .usagePaths(InterfaceDefinition.UsagePaths.RESPONSES)
                .build();
        InterfaceDefinitionRequest request = new InterfaceDefinitionRequest(definition,
                (ObjectNode) ProxyUtil.MAPPER.readTree("{\"model\": \"top\", \"target\": {\"model\": \"m\"}}"));

        assertEquals("m", request.getModel());
        request.setModel("n");
        assertEquals(ProxyUtil.MAPPER.readTree("{\"model\": \"top\", \"target\": {\"model\": \"n\"}}"), request.getTree());
    }

    @Test
    void bodyWithoutTheModelNamesNone() throws JsonProcessingException {
        assertEquals("", request("{\"input\": \"a\"}").getModel());
    }

    @Test
    void neverStreamsAndNamesNoFiles() throws JsonProcessingException {
        InterfaceDefinitionRequest request = request(
                "{\"model\": \"m\", \"stream\": true, \"input\": [{\"content\": [{\"type\": \"input_image\", \"image_url\": \"files/b/x.png\"}]}]}");

        assertFalse(request.isStreaming());
        assertTrue(request.collectAttachments().isEmpty());
        assertTrue(request.collectAppAttachments(List.of("$.input[*].content[*].image_url")).isEmpty());
        assertEquals("m", request.getModel());
        request.setModel("n");
        assertEquals("n", request.getModel());
    }

    @Test
    void appliesDefaultsWithoutReplacingWhatTheBodyCarries() throws JsonProcessingException {
        InterfaceDefinitionRequest request = request("{\"input\": \"a\", \"prompt_cache_key\": \"own\"}");

        request.applyDefaults(Map.of("prompt_cache_key", "default", "temperature", 1));

        assertEquals("own", request.getTree().get("prompt_cache_key").asText());
        assertEquals(1, request.getTree().get("temperature").asInt());
    }

    private static InterfaceDefinitionRequest request(String body) throws JsonProcessingException {
        return new InterfaceDefinitionRequest(InterfaceDefinition.OPENAI_DECISIONS, (ObjectNode) ProxyUtil.MAPPER.readTree(body));
    }
}
