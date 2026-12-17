package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.StandardField;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.annotation.Nullable;

/**
 * Resolves a {@link StandardField} against the usage shape of a specific upstream {@link InterfaceType},
 * per the standard-field alias table in {@code cache_pricing_decision_tree.md}. Shared by both a pricing
 * decision-tree condition's field lookup and the reserved cache-counter resolution, so there is exactly
 * one implementation of "what does cachedReadTokens/cachedWriteTokens mean for this shape."
 */
@UtilityClass
class StandardFieldResolver {

    private static final Map<InterfaceType, Map<StandardField, Function<JsonNode, JsonNode>>> TABLE = Map.of(
            InterfaceType.OPENAI_CHAT_COMPLETIONS, Map.of(
                    StandardField.CACHED_READ_TOKENS, r -> r.path("usage").path("prompt_tokens_details").path("cached_tokens"),
                    StandardField.CACHED_WRITE_TOKENS, r -> r.path("usage").path("prompt_tokens_details").path("cache_write_tokens"),
                    StandardField.PROMPT_TOKENS, r -> r.path("usage").path("prompt_tokens"),
                    StandardField.SERVICE_TIER, r -> r.path("service_tier")),
            InterfaceType.OPENAI_RESPONSES, Map.of(
                    StandardField.CACHED_READ_TOKENS, r -> r.path("usage").path("input_tokens_details").path("cached_tokens"),
                    StandardField.CACHED_WRITE_TOKENS, r -> r.path("usage").path("input_tokens_details").path("cache_write_tokens"),
                    StandardField.PROMPT_TOKENS, r -> r.path("usage").path("input_tokens"),
                    StandardField.SERVICE_TIER, r -> r.path("service_tier")),
            InterfaceType.ANTHROPIC_MESSAGES, Map.of(
                    StandardField.CACHED_READ_TOKENS, r -> r.path("usage").path("cache_read_input_tokens"),
                    StandardField.CACHED_WRITE_TOKENS, r -> r.path("usage").path("cache_creation_input_tokens"),
                    StandardField.PROMPT_TOKENS, StandardFieldResolver::anthropicPromptTokens,
                    StandardField.SERVICE_TIER, r -> r.path("usage").path("service_tier")));

    private static final Map<InterfaceType, Function<JsonNode, List<CacheWriteBucket>>> CACHE_WRITE_BUCKETS = Map.of(
            InterfaceType.ANTHROPIC_MESSAGES, StandardFieldResolver::anthropicCacheWriteBuckets);

    static JsonNode resolve(@Nullable KnownInterface type, StandardField field, JsonNode root) {
        return switch (type) {
            case null -> MissingNode.getInstance();
            case InterfaceType builtIn -> TABLE.getOrDefault(builtIn, Map.of())
                    .getOrDefault(field, r -> MissingNode.getInstance())
                    .apply(root);
            case InterfaceDefinition definition -> resolve(definition.usagePaths(), field, root);
        };
    }

    // a counter the answer lacks reads as 0, not as unresolved
    private static JsonNode resolve(InterfaceDefinition.UsagePaths usage, StandardField field, JsonNode root) {
        return switch (field) {
            case CACHED_READ_TOKENS -> LongNode.valueOf(usage.cachedReadTokens(root));
            case CACHED_WRITE_TOKENS -> LongNode.valueOf(usage.cachedWriteTokens(root));
            case PROMPT_TOKENS -> LongNode.valueOf(usage.promptTokens(root));
            case SERVICE_TIER, TTL -> MissingNode.getInstance();
        };
    }

    /**
     * The cache-write tokens of a call split by cache TTL, for the upstream shapes that report such a split; only
     * buckets with a positive count are returned. Empty for any other shape. The list is ordered longest TTL first,
     * which callers rely on when the buckets add up to more than the call's cache-write total.
     */
    static List<CacheWriteBucket> cacheWriteBuckets(@Nullable KnownInterface type, JsonNode root) {
        if (!(type instanceof InterfaceType builtIn)) {
            return List.of();
        }
        return CACHE_WRITE_BUCKETS.getOrDefault(builtIn, r -> List.of()).apply(root);
    }

    private static List<CacheWriteBucket> anthropicCacheWriteBuckets(JsonNode root) {
        JsonNode creation = root.path("usage").path("cache_creation");
        List<CacheWriteBucket> buckets = new ArrayList<>(2);
        addBucket(buckets, "1h", creation.path("ephemeral_1h_input_tokens"));
        addBucket(buckets, "5m", creation.path("ephemeral_5m_input_tokens"));
        return buckets;
    }

    private static void addBucket(List<CacheWriteBucket> buckets, String ttl, JsonNode tokens) {
        if (tokens.isNumber() && tokens.asLong() > 0) {
            buckets.add(new CacheWriteBucket(ttl, tokens.asLong()));
        }
    }

    private static JsonNode anthropicPromptTokens(JsonNode root) {
        JsonNode usage = root.path("usage");
        if (usage.isMissingNode()) {
            return MissingNode.getInstance();
        }
        long total = usage.path("input_tokens").asLong(0)
                + usage.path("cache_read_input_tokens").asLong(0)
                + usage.path("cache_creation_input_tokens").asLong(0);
        return LongNode.valueOf(total);
    }
}
