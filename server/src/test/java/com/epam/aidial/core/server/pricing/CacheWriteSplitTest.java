package com.epam.aidial.core.server.pricing;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.PricingRate;
import com.epam.aidial.core.server.token.MessagesTokenUsageParser;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ModelCostCalculator;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.buffer.Buffer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

class CacheWriteSplitTest {

    private static final String TWO_TTLS = """
            {"usage": {"input_tokens": 10, "output_tokens": 5, "cache_creation_input_tokens": 500,
              "cache_creation": {"ephemeral_5m_input_tokens": 200, "ephemeral_1h_input_tokens": 300}}}
            """;

    @Test
    void twoTtlsLongestFirst() {
        Buffer body = Buffer.buffer(TWO_TTLS);

        Map<String, Long> split = splitForCall(InterfaceType.ANTHROPIC_MESSAGES, MessagesTokenUsageParser.parse(body),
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

        assertEquals(Map.of("5m", 200L), splitForCall(InterfaceType.ANTHROPIC_MESSAGES, usage, live));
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

        assertEquals(Map.of("1h", 200L), splitForCall(InterfaceType.OPENAI_CHAT_COMPLETIONS, usage, body));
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

        assertNull(splitForCall(InterfaceType.OPENAI_CHAT_COMPLETIONS, usage, body));
    }

    @Test
    void noCacheWritesNoSplit() {
        TokenUsage usage = MessagesTokenUsageParser.build(10, 5, 0, 0, 0);

        assertNull(splitForCall(InterfaceType.ANTHROPIC_MESSAGES, usage, JsonUtil.tryParse("{\"usage\":{}}")));
    }

    @Test
    void malformedTtlIsLoggedEvenWhenTotalIsZero() {
        Logger logger = (Logger) LoggerFactory.getLogger(StandardFieldResolver.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            JsonNode root = JsonUtil.tryParse("""
                    {"usage":{"input_tokens_details":{"cache_write_tokens":0,
                      "cache_write_tokens_details":{"ttl_bad_tokens":1}}}}
                    """);
            assertNull(splitForCall(InterfaceType.OPENAI_RESPONSES, new TokenUsage(), root));
            assertTrue(appender.list.stream().anyMatch(event -> event.getLevel() == Level.DEBUG
                    && event.getFormattedMessage().contains("Unrecognized cache-write TTL: bad")));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
        }
    }

    @Test
    void translatedWritesAreUsedWhenParsedUsageHasNoDetails() {
        JsonNode body = JsonUtil.tryParse("""
                {"custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":{
                "input_tokens_details":{"cache_write_tokens":300,"cache_write_tokens_details":{"ttl_12h_tokens":300}}}}}}
                """);
        assertEquals(Map.of("12h", 300L), splitForCall(InterfaceType.OPENAI_CHAT_COMPLETIONS, new TokenUsage(), body));
    }

    @Test
    void missingActiveTotalFallsBackToParsedTotal() {
        JsonNode root = JsonUtil.tryParse("""
                {"usage":{"input_tokens_details":{"cache_write_tokens_details":{"ttl_12h_tokens":300,"ttl_30m_tokens":300}}}}
                """);
        TokenUsage usage = new TokenUsage();
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(400);
        usage.setPromptTokensDetails(details);
        CacheWriteSplit.setForCall(InterfaceType.OPENAI_RESPONSES, usage, root);
        assertEquals(Map.of("12h", 300L, "30m", 100L), usage.getCacheWriteTokensByTtl());
        assertEquals(Long.valueOf(400), usage.getCacheWriteTokensForAnalytics());
    }

    @Test
    void analyticsAndPricingEachExtractOnceFromSharedNode() {
        JsonNode root = JsonUtil.tryParse("""
                {"usage":{"input_tokens":1,"input_tokens_details":{"cache_write_tokens":1,
                "cache_write_tokens_details":{"ttl_30m_tokens":1}}}}
                """);
        TokenUsage usage = new TokenUsage();
        usage.setPromptTokens(1);
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(1);
        usage.setPromptTokensDetails(details);
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("1"));
        Model model = new Model();
        model.setPricing(pricing);

        try (var resolver = mockStatic(StandardFieldResolver.class, CALLS_REAL_METHODS)) {
            CacheWriteSplit.setForCall(InterfaceType.OPENAI_RESPONSES, usage, root);
            ModelCostCalculator.calculate(model, usage, null, null, InterfaceType.OPENAI_RESPONSES, root);
            resolver.verify(() -> StandardFieldResolver.cacheWriteBuckets(eq(InterfaceType.OPENAI_RESPONSES), same(root)), times(2));
        }
    }

    @Test
    void notInTheClientsStatistics() {
        TokenUsage usage = MessagesTokenUsageParser.build(10, 5, 0, 200, 0);
        usage.setCacheWriteTokensByTtl(Map.of("5m", 200L));

        String entry = ProxyUtil.MAPPER.valueToTree(new UsagePerModel(0, "m", usage)).toString();

        assertFalse(entry.contains("cache_write_tokens_by_ttl"), entry);
        assertFalse(ProxyUtil.MAPPER.valueToTree(usage).toString().contains("cacheWriteTokensByTtl"));
    }

    private static Map<String, Long> splitForCall(InterfaceType type, TokenUsage usage, JsonNode root) {
        CacheWriteSplit.setForCall(type, usage, root);
        return usage.getCacheWriteTokensByTtl();
    }
}
