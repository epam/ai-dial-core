package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceDefinitions;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StandardFieldResolverTest {

    @Test
    void resolvesOpenAiChatCompletionsFields() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {
                    "prompt_tokens": 150000,
                    "prompt_tokens_details": { "cached_tokens": 800, "cache_write_tokens": 50 }
                  },
                  "service_tier": "flex"
                }
                """);
        assertEquals(800, resolve(InterfaceType.OPENAI_CHAT_COMPLETIONS, StandardField.CACHED_READ_TOKENS, root).asLong());
        assertEquals(50, resolve(InterfaceType.OPENAI_CHAT_COMPLETIONS, StandardField.CACHED_WRITE_TOKENS, root).asLong());
        assertEquals(150000, resolve(InterfaceType.OPENAI_CHAT_COMPLETIONS, StandardField.PROMPT_TOKENS, root).asLong());
        assertEquals("flex", resolve(InterfaceType.OPENAI_CHAT_COMPLETIONS, StandardField.SERVICE_TIER, root).asText());
    }

    @Test
    void resolvesDefinitionFieldsAndReadsMissingCounterAsZero() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {
                    "input_tokens": 150000,
                    "input_tokens_details": { "cached_tokens": 800, "cache_write_tokens": 50 }
                  },
                  "service_tier": "priority"
                }
                """);
        assertEquals(800, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.CACHED_READ_TOKENS, root).asLong());
        assertEquals(50, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, root).asLong());
        assertEquals(150000, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.PROMPT_TOKENS, root).asLong());
        assertTrue(resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.SERVICE_TIER, root).isMissingNode());

        JsonNode bare = tree("{ \"usage\": { \"input_tokens\": 100 } }");
        assertEquals(100, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.PROMPT_TOKENS, bare).asLong());
        assertEquals(0, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.CACHED_READ_TOKENS, bare).asLong());
        assertEquals(0, resolve(InterfaceDefinitions.OPENAI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, bare).asLong());
        JsonNode gemini = tree("{ \"usage\": { \"total_input_tokens\": 300, \"total_cached_tokens\": 200 } }");
        assertEquals(300, resolve(InterfaceDefinitions.GEMINI_DECISIONS, StandardField.PROMPT_TOKENS, gemini).asLong());
        assertEquals(200, resolve(InterfaceDefinitions.GEMINI_DECISIONS, StandardField.CACHED_READ_TOKENS, gemini).asLong());
        // Gemini reports no cache writes
        assertEquals(0, resolve(InterfaceDefinitions.GEMINI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, gemini).asLong());
        // a Responses answer keeps an absent counter unresolved
        assertTrue(resolve(InterfaceType.OPENAI_RESPONSES, StandardField.CACHED_READ_TOKENS, bare).isMissingNode());
    }

    @Test
    void resolvesOpenAiResponsesFields() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {
                    "input_tokens": 150000,
                    "input_tokens_details": { "cached_tokens": 800, "cache_write_tokens": 50 }
                  },
                  "service_tier": "priority"
                }
                """);
        assertEquals(800, resolve(InterfaceType.OPENAI_RESPONSES, StandardField.CACHED_READ_TOKENS, root).asLong());
        assertEquals(50, resolve(InterfaceType.OPENAI_RESPONSES, StandardField.CACHED_WRITE_TOKENS, root).asLong());
        assertEquals(150000, resolve(InterfaceType.OPENAI_RESPONSES, StandardField.PROMPT_TOKENS, root).asLong());
        assertEquals("priority", resolve(InterfaceType.OPENAI_RESPONSES, StandardField.SERVICE_TIER, root).asText());
    }

    @Test
    void resolvesAnthropicMessagesFieldsIncludingDerivations() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {
                    "input_tokens": 249500,
                    "cache_read_input_tokens": 400,
                    "cache_creation_input_tokens": 100,
                    "cache_creation": { "ephemeral_5m_input_tokens": 0, "ephemeral_1h_input_tokens": 100 },
                    "service_tier": "standard"
                  }
                }
                """);
        assertEquals(400, resolve(InterfaceType.ANTHROPIC_MESSAGES, StandardField.CACHED_READ_TOKENS, root).asLong());
        assertEquals(100, resolve(InterfaceType.ANTHROPIC_MESSAGES, StandardField.CACHED_WRITE_TOKENS, root).asLong());
        // derivation: input_tokens + cache_read + cache_creation = 249500 + 400 + 100 = 250000
        assertEquals(250000, resolve(InterfaceType.ANTHROPIC_MESSAGES, StandardField.PROMPT_TOKENS, root).asLong());
        assertEquals("standard", resolve(InterfaceType.ANTHROPIC_MESSAGES, StandardField.SERVICE_TIER, root).asText());
    }

    @Test
    void cacheWriteBucketsSplitByTtlOnlyForAnthropicMessages() throws JsonProcessingException {
        JsonNode root = tree("""
                { "usage": { "cache_creation": { "ephemeral_5m_input_tokens": 30000, "ephemeral_1h_input_tokens": 20000 } } }
                """);
        assertEquals(
                List.of(new CacheWriteBucket("1h", 20000), new CacheWriteBucket("5m", 30000)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.ANTHROPIC_MESSAGES, root));
        assertTrue(StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_CHAT_COMPLETIONS, root).isEmpty());

        JsonNode oneEmpty = tree("""
                { "usage": { "cache_creation": { "ephemeral_5m_input_tokens": 0, "ephemeral_1h_input_tokens": 100 } } }
                """);
        assertEquals(List.of(new CacheWriteBucket("1h", 100)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.ANTHROPIC_MESSAGES, oneEmpty));
        assertTrue(StandardFieldResolver.cacheWriteBuckets(InterfaceType.ANTHROPIC_MESSAGES, tree("{ \"usage\": {} }")).isEmpty());
    }

    @Test
    void nullInterfaceAlwaysMisses() throws JsonProcessingException {
        JsonNode root = tree("{ \"usage\": { \"prompt_tokens\": 1 } }");
        assertTrue(resolve(null, StandardField.PROMPT_TOKENS, root).isMissingNode());
    }

    private static JsonNode resolve(KnownInterface type, StandardField field, JsonNode root) {
        return StandardFieldResolver.resolve(type, field, root);
    }

    private static JsonNode tree(String json) throws JsonProcessingException {
        return ProxyUtil.MAPPER.readTree(json);
    }
}
