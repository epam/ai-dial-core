package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.server.token.MessagesTokenUsageParser;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class CacheWriteSplitTest {

    private static final String TWO_TTLS = """
            {"usage": {"input_tokens": 10, "output_tokens": 5, "cache_creation_input_tokens": 500,
              "cache_creation": {"ephemeral_5m_input_tokens": 200, "ephemeral_1h_input_tokens": 300}}}
            """;

    @Test
    void twoTtlsLongestFirst() {
        Buffer body = Buffer.buffer(TWO_TTLS);

        Map<String, Long> split = CacheWriteSplit.forCall(InterfaceType.ANTHROPIC_MESSAGES, MessagesTokenUsageParser.parse(body),
                JsonUtil.tryParse(TWO_TTLS));

        assertEquals(List.of("1h", "5m"), List.copyOf(split.keySet()));
        assertEquals(Map.of("1h", 300L, "5m", 200L), split);
    }

    @Test
    void bucketsAboveTheTotalAreCut() {
        UsageEvalContext context = UsageEvalContext.build(InterfaceType.ANTHROPIC_MESSAGES, JsonUtil.tryParse("""
                {"usage": {"cache_creation_input_tokens": 400,
                  "cache_creation": {"ephemeral_5m_input_tokens": 300, "ephemeral_1h_input_tokens": 300}}}
                """));

        assertEquals(List.of(new CacheWriteBucket("1h", 300), new CacheWriteBucket("5m", 100)),
                CacheWriteSplit.cut(context, CacheWriteSplit.total(context, null)));
    }

    @Test
    void streamedUsage() {
        TokenUsage usage = MessagesTokenUsageParser.build(10, 5, 0, 200, 0);
        JsonNode live = JsonUtil.tryParse("""
                {"usage": {"cache_creation_input_tokens": 200, "cache_creation": {"ephemeral_5m_input_tokens": 200}}}
                """);

        assertEquals(Map.of("5m", 200L), CacheWriteSplit.forCall(InterfaceType.ANTHROPIC_MESSAGES, usage, live));
    }

    @Test
    void translatedChatCompletionUsesTheUpstreamUsage() {
        JsonNode body = JsonUtil.tryParse("""
                {"usage": {"prompt_tokens": 210, "completion_tokens": 5,
                  "prompt_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 200}},
                 "custom_fields": {"upstream_usage": {"interface": "anthropicMessages", "usage": {
                  "cache_creation_input_tokens": 200, "cache_creation": {"ephemeral_1h_input_tokens": 200}}}}}
                """);
        TokenUsage usage = new TokenUsage();
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(200);
        usage.setPromptTokensDetails(details);

        assertEquals(Map.of("1h", 200L), CacheWriteSplit.forCall(InterfaceType.OPENAI_CHAT_COMPLETIONS, usage, body));
    }

    @Test
    void noSplitReported() {
        JsonNode body = JsonUtil.tryParse("""
                {"usage": {"prompt_tokens": 110, "prompt_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 100}}}
                """);
        TokenUsage usage = new TokenUsage();
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(100);
        usage.setPromptTokensDetails(details);

        assertNull(CacheWriteSplit.forCall(InterfaceType.OPENAI_CHAT_COMPLETIONS, usage, body));
    }

    @Test
    void noCacheWritesNoSplit() {
        TokenUsage usage = MessagesTokenUsageParser.build(10, 5, 0, 0, 0);

        assertFalse(CacheWriteSplit.hasCacheWrites(usage));
        assertNull(CacheWriteSplit.forCall(InterfaceType.ANTHROPIC_MESSAGES, usage, JsonUtil.tryParse(TWO_TTLS)));
    }

    @Test
    void notInTheClientsStatistics() {
        TokenUsage usage = MessagesTokenUsageParser.build(10, 5, 0, 200, 0);
        usage.setCacheWriteTokensByTtl(Map.of("5m", 200L));

        String entry = ProxyUtil.MAPPER.valueToTree(new UsagePerModel(0, "m", usage)).toString();

        assertFalse(entry.contains("cache_write_tokens_by_ttl"), entry);
        assertFalse(ProxyUtil.MAPPER.valueToTree(usage).toString().contains("cacheWriteTokensByTtl"));
    }
}
