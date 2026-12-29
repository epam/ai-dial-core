package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * A call's cache-write tokens split by cache TTL: the one split both pricing ({@code cacheWrite} with a {@code ttl}
 * condition) and the analytics row use, so the two never disagree.
 */
@UtilityClass
public class CacheWriteSplit {

    /**
     * The buckets the usage reports, longest TTL first, each cut to what is left of {@code total}; buckets left with no
     * tokens are dropped. Tokens no bucket covers are the ones without a TTL.
     */
    public static List<CacheWriteBucket> cut(UsageEvalContext evalContext, long total) {
        List<CacheWriteBucket> result = new ArrayList<>(2);
        long remaining = total;
        for (CacheWriteBucket bucket : evalContext.cacheWriteBuckets()) {
            long tokens = Math.min(bucket.tokens(), remaining);
            if (tokens <= 0) {
                break;
            }
            result.add(new CacheWriteBucket(bucket.ttl(), tokens));
            remaining -= tokens;
        }
        return result;
    }

    /**
     * The cache-write total pricing bills: the counter of the usage shape when it has one, else the parsed usage's.
     */
    public static long total(UsageEvalContext evalContext, @Nullable PromptTokensDetails details) {
        return evalContext.resolveCounter(StandardField.CACHED_WRITE_TOKENS)
                .orElseGet(() -> details == null ? 0 : details.getCacheWriteTokens());
    }

    @Nullable
    private static Map<String, Long> toMap(UsageEvalContext evalContext, long total) {
        List<CacheWriteBucket> buckets = cut(evalContext, total);
        if (buckets.isEmpty()) {
            return null;
        }
        Map<String, Long> split = new LinkedHashMap<>();
        for (CacheWriteBucket bucket : buckets) {
            split.put(bucket.ttl(), bucket.tokens());
        }
        return split;
    }

    /** Adds the pricing split and its effective total to the call's analytics-only fields. */
    public static void setForCall(KnownInterface interfaceType, TokenUsage tokenUsage, JsonNode nativeRoot) {
        UsageEvalContext evalContext = UsageEvalContext.build(interfaceType, nativeRoot);
        PromptTokensDetails details = tokenUsage.getPromptTokensDetails();
        long effectiveTotal = total(evalContext, details);
        tokenUsage.setCacheWriteTokensByTtl(toMap(evalContext, effectiveTotal));
        tokenUsage.setCacheWriteTokensForAnalytics(details != null || effectiveTotal > 0 ? effectiveTotal : null);
    }
}
