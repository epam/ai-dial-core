package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import io.vertx.core.buffer.Buffer;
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

    /**
     * The split of a model call for its analytics row, TTL to tokens in bucket order, or null when the call wrote nothing
     * to the cache or its usage reports no split. Reads the usage only when the parsed usage has cache writes.
     *
     * @param liveUsageNode the usage a streamed answer accumulated, as pricing reads it; null to parse {@code responseBody}
     */
    @Nullable
    public static Map<String, Long> forCall(InterfaceType interfaceType, TokenUsage tokenUsage, @Nullable Buffer responseBody,
                                            @Nullable JsonNode liveUsageNode) {
        PromptTokensDetails details = tokenUsage.getPromptTokensDetails();
        if (details == null || details.getCacheWriteTokens() <= 0) {
            return null;
        }
        JsonNode nativeRoot = liveUsageNode != null ? liveUsageNode
                : responseBody == null ? MissingNode.getInstance() : JsonUtil.tryParse(responseBody.getBytes());
        if (nativeRoot == null) {
            return null;
        }
        UsageEvalContext evalContext = UsageEvalContext.build(interfaceType, nativeRoot);
        List<CacheWriteBucket> buckets = cut(evalContext, total(evalContext, details));
        if (buckets.isEmpty()) {
            return null;
        }
        Map<String, Long> split = new LinkedHashMap<>();
        for (CacheWriteBucket bucket : buckets) {
            split.put(bucket.ttl(), bucket.tokens());
        }
        return split;
    }
}
