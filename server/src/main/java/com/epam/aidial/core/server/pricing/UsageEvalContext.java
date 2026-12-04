package com.epam.aidial.core.server.pricing;

import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.StandardField;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.List;
import java.util.Optional;
import javax.annotation.Nullable;

/**
 * The usage data a pricing decision tree is evaluated against for one call, resolving requirement
 * 4/5's translation-vs-passthrough priority (a {@code custom_fields.upstream_usage} envelope, when
 * present, is authoritative) and requirement 6's two JSON Path roots ({@code $.usage}/{@code $.upstream_usage}).
 * The {@code ttl} field exists only in a context scoped to one cache-write bucket, see {@link #forBucket}.
 */
public final class UsageEvalContext {

    private final InterfaceType activeInterface;
    private final JsonNode aliasRoot;
    private final JsonNode jsonPathRoot;
    @Nullable
    private final CacheWriteBucket cacheWriteBucket;

    private UsageEvalContext(InterfaceType activeInterface, JsonNode aliasRoot, JsonNode jsonPathRoot,
            @Nullable CacheWriteBucket cacheWriteBucket) {
        this.activeInterface = activeInterface;
        this.aliasRoot = aliasRoot;
        this.jsonPathRoot = jsonPathRoot;
        this.cacheWriteBucket = cacheWriteBucket;
    }

    public static UsageEvalContext build(InterfaceType nativeInterface, JsonNode nativeRoot) {
        JsonNode upstreamUsage = nativeRoot.path("custom_fields").path("upstream_usage");
        boolean translation = !upstreamUsage.isMissingNode();

        InterfaceType active = translation
                ? tryParseInterface(upstreamUsage.path("interface").asText(null))
                : nativeInterface;
        JsonNode aliasRoot = translation ? upstreamUsage : nativeRoot;

        ObjectNode pathRoot = ProxyUtil.MAPPER.createObjectNode();
        pathRoot.set("usage", nativeRoot.path("usage"));
        pathRoot.set("upstream_usage", upstreamUsage.path("usage"));

        return new UsageEvalContext(active, aliasRoot, pathRoot, null);
    }

    /**
     * The cache-write tokens of this call split by cache TTL, empty when the upstream shape reports no such split.
     * The order is significant: the call's cache-write total is served to the buckets in this order, longest TTL first.
     */
    public List<CacheWriteBucket> cacheWriteBuckets() {
        return StandardFieldResolver.cacheWriteBuckets(activeInterface, aliasRoot);
    }

    /**
     * A copy of this context scoped to the given bucket, whose TTL is then what {@code ttl} resolves to.
     */
    public UsageEvalContext forBucket(CacheWriteBucket bucket) {
        return new UsageEvalContext(activeInterface, aliasRoot, jsonPathRoot, bucket);
    }

    private static InterfaceType tryParseInterface(String value) {
        if (value == null) {
            return null;
        }
        try {
            return InterfaceType.fromValue(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public Optional<JsonNode> resolve(String field) {
        return field.startsWith("$") ? resolveJsonPath(field) : resolveStandardField(field);
    }

    private Optional<JsonNode> resolveStandardField(String field) {
        StandardField standardField = StandardField.fromFieldName(field).orElse(null);
        if (standardField == null) {
            return Optional.empty();
        }
        if (standardField == StandardField.TTL) {
            return cacheWriteBucket == null ? Optional.empty() : Optional.of(TextNode.valueOf(cacheWriteBucket.ttl()));
        }
        JsonNode node = StandardFieldResolver.resolve(activeInterface, standardField, aliasRoot);
        return node.isMissingNode() || node.isNull() ? Optional.empty() : Optional.of(node);
    }

    private Optional<JsonNode> resolveJsonPath(String field) {
        JsonNode node = JsonUtil.read(jsonPathRoot, field);
        return node == null || node.isNull() ? Optional.empty() : Optional.of(node);
    }

    public Optional<Long> resolveCounter(StandardField field) {
        JsonNode node = StandardFieldResolver.resolve(activeInterface, field, aliasRoot);
        return node.isNumber() ? Optional.of(node.asLong()) : Optional.empty();
    }
}
