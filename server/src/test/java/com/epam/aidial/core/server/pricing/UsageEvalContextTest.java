package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UsageEvalContextTest {

    @Test
    void passthroughResolvesStandardFieldsAgainstNativeResponse() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {
                    "input_tokens": 249500,
                    "cache_read_input_tokens": 400,
                    "cache_creation_input_tokens": 100,
                    "cache_creation": { "ephemeral_1h_input_tokens": 100 }
                  }
                }
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.ANTHROPIC_MESSAGES, root);

        assertEquals(250000, ctx.resolve("promptTokens").orElseThrow().asLong());
        assertEquals(400, ctx.resolveCounter(StandardField.CACHED_READ_TOKENS).orElseThrow());
        // ttl belongs to a cache-write bucket, so a context of the whole call has none
        assertTrue(ctx.resolve("ttl").isEmpty());

        UsageEvalContext fiveMinute = ctx.forBucket(new CacheWriteBucket("5m", 30));
        assertEquals("5m", fiveMinute.resolve("ttl").orElseThrow().asText());
        assertEquals(250000, fiveMinute.resolve("promptTokens").orElseThrow().asLong());
    }

    @Test
    void cacheWriteBucketsFollowTheActiveInterfaceAndEnvelope() throws JsonProcessingException {
        List<CacheWriteBucket> expected = List.of(
                new CacheWriteBucket("1h", 20), new CacheWriteBucket("5m", 30));

        UsageEvalContext passthrough = UsageEvalContext.build(InterfaceType.ANTHROPIC_MESSAGES, tree("""
                { "usage": { "cache_creation": { "ephemeral_5m_input_tokens": 30, "ephemeral_1h_input_tokens": 20 } } }
                """));
        assertEquals(expected, passthrough.cacheWriteBuckets());

        UsageEvalContext translated = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, tree("""
                {
                  "usage": {},
                  "custom_fields": { "upstream_usage": { "interface": "anthropicMessages", "usage": {
                    "cache_creation": { "ephemeral_5m_input_tokens": 30, "ephemeral_1h_input_tokens": 20 } } } }
                }
                """));
        assertEquals(expected, translated.cacheWriteBuckets());

        UsageEvalContext openAi = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, tree("{ \"usage\": {} }"));
        assertTrue(openAi.cacheWriteBuckets().isEmpty());
    }

    @Test
    void translationModeUpstreamUsageTakesPriorityOverNativeUsage() throws JsonProcessingException {
        // Chat-Completions-shaped native usage disagrees with the untranslated Anthropic envelope;
        // the envelope must win per requirement 4's priority rule.
        JsonNode root = tree("""
                {
                  "usage": { "prompt_tokens": 999 },
                  "custom_fields": {
                    "upstream_usage": {
                      "interface": "anthropicMessages",
                      "usage": { "input_tokens": 249500, "cache_read_input_tokens": 400, "cache_creation_input_tokens": 100 }
                    }
                  }
                }
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, root);

        assertEquals(250000, ctx.resolve("promptTokens").orElseThrow().asLong());
    }

    @Test
    void unrecognizedUpstreamInterfaceAlwaysMissesStandardFields() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {},
                  "custom_fields": { "upstream_usage": { "interface": "someFutureShape", "usage": { "x": 1 } } }
                }
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, root);

        assertTrue(ctx.resolve("promptTokens").isEmpty());
        assertTrue(ctx.cacheWriteBuckets().isEmpty());
    }

    @Test
    void responsesBucketsUseAuthoritativeTranslatedUsage() throws JsonProcessingException {
        JsonNode root = tree("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{"ttl_1h_tokens":999}}},
                "custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":{
                "input_tokens_details":{"cache_write_tokens_details":{"ttl_12h_tokens":300,"ttl_30m_tokens":200}}}}}}
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.OPENAI_RESPONSES, root);
        assertEquals(List.of(new CacheWriteBucket("12h", 300), new CacheWriteBucket("30m", 200)), ctx.cacheWriteBuckets());
    }

    @Test
    void jsonPathResolvesAgainstUsageRootInPassthroughMode() throws JsonProcessingException {
        JsonNode root = tree("""
                { "usage": { "server_tool_use": { "web_search_requests": 3 } } }
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.ANTHROPIC_MESSAGES, root);

        assertEquals(3, ctx.resolve("$.usage.server_tool_use.web_search_requests").orElseThrow().asInt());
        assertTrue(ctx.resolve("$.upstream_usage.server_tool_use.web_search_requests").isEmpty());
    }

    @Test
    void jsonPathResolvesAgainstUpstreamUsageRootInTranslationMode() throws JsonProcessingException {
        JsonNode root = tree("""
                {
                  "usage": {},
                  "custom_fields": {
                    "upstream_usage": {
                      "interface": "anthropicMessages",
                      "usage": { "server_tool_use": { "web_search_requests": 3 } }
                    }
                  }
                }
                """);
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, root);

        assertEquals(3, ctx.resolve("$.upstream_usage.server_tool_use.web_search_requests").orElseThrow().asInt());
    }

    @Test
    void missingUsageSourceMissesEveryStandardField() throws JsonProcessingException {
        JsonNode root = tree("{}");
        UsageEvalContext ctx = UsageEvalContext.build(InterfaceType.OPENAI_CHAT_COMPLETIONS, root);

        assertTrue(ctx.resolve("promptTokens").isEmpty());
        assertTrue(ctx.resolveCounter(StandardField.CACHED_READ_TOKENS).isEmpty());
    }

    private static JsonNode tree(String json) throws JsonProcessingException {
        return ProxyUtil.MAPPER.readTree(json);
    }
}
