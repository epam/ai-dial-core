package com.epam.aidial.core.server.token;

import java.math.BigDecimal;
import java.util.Map;
import javax.annotation.Nullable;

/**
 * The rates per token a model call was priced at, null where the pricing has none for that kind of token.
 * {@code cacheWrite} is the rate of the cache-write tokens no TTL bucket covers, null when there are none;
 * {@code cacheWriteByTtl} holds the rate of each bucket, longest TTL first.
 */
public record AppliedRates(@Nullable BigDecimal prompt, @Nullable BigDecimal completion, @Nullable BigDecimal cacheRead,
                           @Nullable BigDecimal cacheWrite, Map<String, BigDecimal> cacheWriteByTtl) {
}
