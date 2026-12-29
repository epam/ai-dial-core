package com.epam.aidial.core.server.pricing;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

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
        assertEquals(800, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.CACHED_READ_TOKENS, root).asLong());
        assertEquals(50, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, root).asLong());
        assertEquals(150000, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.PROMPT_TOKENS, root).asLong());
        assertTrue(resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.SERVICE_TIER, root).isMissingNode());

        JsonNode bare = tree("{ \"usage\": { \"input_tokens\": 100 } }");
        assertEquals(100, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.PROMPT_TOKENS, bare).asLong());
        assertEquals(0, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.CACHED_READ_TOKENS, bare).asLong());
        assertEquals(0, resolve(InterfaceDefinition.OPENAI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, bare).asLong());
        JsonNode gemini = tree("{ \"usage\": { \"total_input_tokens\": 300, \"total_cached_tokens\": 200 } }");
        assertEquals(300, resolve(InterfaceDefinition.GEMINI_DECISIONS, StandardField.PROMPT_TOKENS, gemini).asLong());
        assertEquals(200, resolve(InterfaceDefinition.GEMINI_DECISIONS, StandardField.CACHED_READ_TOKENS, gemini).asLong());
        // Gemini reports no cache writes
        assertEquals(0, resolve(InterfaceDefinition.GEMINI_DECISIONS, StandardField.CACHED_WRITE_TOKENS, gemini).asLong());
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
    void ordersAllDurationUnitsWithTiesAndMalformedLabels() throws JsonProcessingException {
        JsonNode root = tree("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{
                  "ttl_bad_tokens":1,"ttl_0s_tokens":2,"ttl_60m_tokens":3,"ttl_1h_tokens":4,
                  "ttl_30m_tokens":5,"ttl_2d_tokens":6,"ttl_01h_tokens":7,
                  "ttl_999999999999999999999999999999d_tokens":8,"ttl_z_tokens":9,
                  "ttl_99x_tokens":10,"ttl_1s_tokens":11,"ttl__tokens":12
                }}}}
                """);
        assertEquals(List.of(
                new CacheWriteBucket("999999999999999999999999999999d", 8),
                new CacheWriteBucket("2d", 6), new CacheWriteBucket("01h", 7),
                new CacheWriteBucket("1h", 4), new CacheWriteBucket("60m", 3),
                new CacheWriteBucket("30m", 5), new CacheWriteBucket("1s", 11),
                new CacheWriteBucket("0s", 2), new CacheWriteBucket("", 12),
                new CacheWriteBucket("99x", 10), new CacheWriteBucket("bad", 1), new CacheWriteBucket("z", 9)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, root));
    }

    @Test
    void equalDurationsInDifferentUnitsKeepRawLabels() throws JsonProcessingException {
        JsonNode root = tree("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{
                  "ttl_86400s_tokens":1,"ttl_24h_tokens":1,"ttl_1440m_tokens":1,"ttl_1d_tokens":1}}}}
                """);
        assertEquals(List.of(new CacheWriteBucket("1440m", 1), new CacheWriteBucket("1d", 1),
                        new CacheWriteBucket("24h", 1), new CacheWriteBucket("86400s", 1)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, root));
    }

    @Test
    void discoversOnlyPositiveMatchingBucketsInEachUsageShape() throws JsonProcessingException {
        JsonNode responses = tree("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{
                "ttl_12h_tokens":4,"ttl_30m_tokens":3,"ttl_1h_tokens":0,
                "ttl_2h_tokens":"9","ttl_5m_tokens":-1,"other":5}}}}
                """);
        assertEquals(List.of(new CacheWriteBucket("12h", 4), new CacheWriteBucket("30m", 3)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, responses));
        assertTrue(StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_CHAT_COMPLETIONS, responses).isEmpty());

        JsonNode anthropic = tree("""
                {"usage":{"cache_creation":{"ephemeral_24h_input_tokens":4,
                "ephemeral_5m_input_tokens":3,"ephemeral_1h_input_tokens":0,"other":9}}}
                """);
        assertEquals(List.of(new CacheWriteBucket("24h", 4), new CacheWriteBucket("5m", 3)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.ANTHROPIC_MESSAGES, anthropic));
        assertTrue(StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, tree("{\"usage\":{}}")).isEmpty());
    }

    @Test
    void clampsOversizedPositiveBucketsAndIgnoresNonpositiveCounts() throws JsonProcessingException {
        JsonNode root = tree("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{
                  "ttl_1d_tokens":18446744073709551617,"ttl_12h_tokens":9223372036854775808,
                  "ttl_2h_tokens":-9223372036854775809,"ttl_5m_tokens":1.9,"ttl_1s_tokens":0.5}}}}
                """);
        assertEquals(List.of(new CacheWriteBucket("1d", Long.MAX_VALUE), new CacheWriteBucket("12h", Long.MAX_VALUE),
                        new CacheWriteBucket("5m", 1)),
                StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, root));
    }

    @Test
    void debugLogKeepsTheReportedLabel() {
        Logger logger = (Logger) LoggerFactory.getLogger(StandardFieldResolver.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String ttl = "bad\n" + "x".repeat(100);
            JsonNode root = ProxyUtil.MAPPER.createObjectNode().set("usage",
                    ProxyUtil.MAPPER.createObjectNode().set("input_tokens_details",
                            ProxyUtil.MAPPER.createObjectNode().set("cache_write_tokens_details",
                                    ProxyUtil.MAPPER.createObjectNode().put("ttl_" + ttl + "_tokens", 1))));
            assertEquals(List.of(new CacheWriteBucket(ttl, 1)),
                    StandardFieldResolver.cacheWriteBuckets(InterfaceType.OPENAI_RESPONSES, root));
            assertEquals("Unrecognized cache-write TTL: " + ttl, appender.list.get(0).getFormattedMessage());
            assertEquals(Level.DEBUG, appender.list.get(0).getLevel());
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
        }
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
