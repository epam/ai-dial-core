package com.epam.aidial.core.server.pricing;

/**
 * The cache-write tokens of a call that were cached for one TTL, such as {@code "1h"} or {@code "5m"}.
 */
public record TtlBucket(String ttl, long tokens) {
}
