package com.epam.aidial.core.server.token;

import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorageUtil;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.vertx.core.Future;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

@Slf4j
@RequiredArgsConstructor
public class TokenStatsTracker {
    // not "deployment_cost_stats:": older versions keep a ResourceService hash of the trace under that key
    static final String KEY_PREFIX = "deployment_cost_stats_tmp:";

    private final AsyncTaskExecutor taskExecutor;
    private final RedissonClient redis;
    private final LockService lockService;
    private final String prefix;
    private final BlockingCallTracer blockingCallTracer;
    // refreshed on every write: bounds records nobody deletes, and a request that reports its usage later than this
    // after the trace's last write loses it
    private final Duration ttl;
    // for a trace whose root is a background Responses job, which outlives its HTTP request
    private final Duration backgroundTtl;

    /**
     * Adds the request to the usage record of its trace, creating the record if it does not exist.
     *
     * <p>The record is kept in Redis only, with a TTL, and is deleted when the root span ends.
     * Losing it to eviction under a {@code volatile-*} policy or to a Redis restart loses the trace's roll-up;
     * the costs each deployment reports for itself are not affected.
     */
    public Future<Void> startSpan(ProxyContext context) {
        if (isUntraced(context.getTraceId(), context.getSpanId())) {
            return Future.succeededFuture();
        }
        return taskExecutor.submit(() -> update(context.getTraceId(), true, traceContext -> {
            boolean callerSecuredBelow = traceContext.addSpan(context);
            // only the root: its poller deletes the record when the job ends. A job started by a child
            // reports into the record only while the root runs, and the root's endSpan deletes it
            if (context.isBackgroundJob() && context.isOriginalRequest()) {
                traceContext.background = true;
            }
            return callerSecuredBelow;
        })).map(callerSecuredBelow -> {
            if (callerSecuredBelow) {
                context.markCallerSecuredBelow();
            }
            return null;
        });
    }

    /**
     * Reads into the context whether a secured pass started at or below its span, for a row Core writes without reading
     * its usage: an error row or an MCP row. Skipped when the read cannot change the row: the pass is secured or marked
     * already, its key is {@code secured}, or it minted no per-request key, so that no pass of the trace is below it.
     * Never fails: a failed read leaves the row as it was.
     */
    public Future<Void> readSecuredBelow(ProxyContext context) {
        if (context.isSecuredApiKey() || context.isAnalyticsSecured() || context.isSecuredBelow() || context.getProxyApiKeyData() == null) {
            return Future.succeededFuture();
        }
        return getUsageStats(context).transform(result -> {
            if (result.failed()) {
                log.warn("Failed to read whether a secured pass is below span {}", context.getSpanId(), result.cause());
            } else {
                context.addSecuredBelow(result.result().securedBelow());
            }
            return Future.succeededFuture();
        });
    }

    /**
     * Takes the deployment name off the context's span while its router decides again, so the calls the router makes
     * then grow no candidate's aggregated-cost record.
     */
    public Future<Void> unnameSpan(ProxyContext context) {
        if (isUntraced(context.getTraceId(), context.getSpanId())) {
            return Future.succeededFuture();
        }
        return taskExecutor.submit(() -> {
            update(context.getTraceId(), false, traceContext -> {
                TokenStats span = traceContext.spans.get(context.getSpanId());
                if (span != null) {
                    span.deploymentName = null;
                }
                return true;
            });
            return null;
        });
    }

    public Future<TokenUsage> getTokenStats(ProxyContext context) {
        return getUsageStats(context).map(UsageStats::total);
    }

    public Future<UsageStats> getUsageStats(ProxyContext context) {
        return getUsageStats(context.getTraceId(), context.getSpanId());
    }

    public Future<UsageStats> getUsageStats(String traceId, String spanId) {
        if (isUntraced(traceId, spanId)) {
            return Future.succeededFuture(UsageStats.EMPTY);
        }
        return taskExecutor.submit(() -> {
            String json = blockingCallTracer.trace("cost_stats.get", () -> getBucket(traceId).get());
            TraceContext traceContext = ProxyUtil.convertToObject(json, TraceContext.class);
            if (traceContext == null) {
                return UsageStats.EMPTY;
            }
            return traceContext.getUsageStats(spanId);
        });
    }

    /**
     * Ends a root span of the trace: removes it and the spans below it from the usage record, and deletes the record
     * unless another root of the trace is still running. A client that retries with the same {@code traceparent}
     * has two roots in one record.
     */
    public Future<Void> endSpan(String traceId, String spanId) {
        if (isUntraced(traceId, spanId)) {
            return Future.succeededFuture();
        }
        return taskExecutor.submit(() -> blockingCallTracer.trace("cost_stats.delete", () -> {
            RBucket<String> bucket = getBucket(traceId);
            // under the lock, so a racing update cannot write back the deleted record
            try (var ignore = lockService.lock(bucket.getName())) {
                TraceContext traceContext = ProxyUtil.convertToObject(bucket.get(), TraceContext.class);
                if (traceContext != null && traceContext.endRoot(spanId)) {
                    bucket.set(ProxyUtil.convertToString(traceContext), traceContext.background ? backgroundTtl : ttl);
                } else {
                    bucket.delete();
                }
            }
            return null;
        }));
    }

    /**
     * Ends current span.
     */
    public Future<Void> endSpan(ProxyContext context) {
        if (context.isOriginalRequest()) {
            return endSpan(context.getTraceId(), context.getSpanId());
        } else {
            // we don't need to remove the span from trace context right now.
            // we can do it later when the initial span is completed
            return Future.succeededFuture();
        }
    }

    /**
     * Records usage self-reported by a deployment (Model or Application) and rolls it into the
     * subtree aggregate and per-deployment breakdown of every ancestor. Returns the resulting
     * {@link UsageStats} for {@code spanId} itself - including the aggregated cost increments
     * collected for every ancestor along the way - computed inside the same locked
     * read-modify-write so callers never need a separate read.
     */
    public Future<UsageStats> updateDeploymentStats(String traceId, String spanId, String deploymentName, TokenUsage tokenUsage) {
        return updateDeploymentStats(traceId, spanId, deploymentName, tokenUsage, false);
    }

    /**
     * Same as {@link #updateDeploymentStats(String, String, String, TokenUsage)}.
     *
     * @param rootMayHaveEnded the report comes from a child span, which can report after the root's {@code endSpan}
     *     has deleted the record: a missing record is then logged at debug, not warn
     */
    public Future<UsageStats> updateDeploymentStats(String traceId, String spanId, String deploymentName, TokenUsage tokenUsage,
            boolean rootMayHaveEnded) {
        if (isUntraced(traceId, spanId)) {
            return Future.succeededFuture(UsageStats.EMPTY);
        }
        return taskExecutor.submit(() -> {
            UsageStats result = update(traceId, false, traceContext -> {
                if (!traceContext.spans.containsKey(spanId)) {
                    return null;
                }
                List<AggregatedCost> aggregatedCosts = traceContext.updateStats(spanId, deploymentName, tokenUsage);
                UsageStats usageStats = traceContext.getUsageStats(spanId);
                return new UsageStats(usageStats.total(), usageStats.usagePerModel(), aggregatedCosts, usageStats.securedBelow());
            });
            if (result == null) {
                if (rootMayHaveEnded) {
                    log.debug("Usage of span {} is not rolled up: trace {} has no record holding it", spanId, traceId);
                } else {
                    // the root has not deleted the record yet, so it was evicted, expired or lost in a Redis restart
                    log.warn("Usage of span {} is lost: trace {} has no record holding it", spanId, traceId);
                }
                return UsageStats.EMPTY;
            }
            return result;
        });
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TraceContext {
        Map<String, TokenStats> spans = new HashMap<>();
        // the root span is a background Responses job: the record gets the background TTL
        boolean background;

        /**
         * Adds the context's span, and marks it and its ancestors when the pass is secured.
         *
         * @return whether the caller's span was already marked: a secured pass started below the caller before this one
         */
        boolean addSpan(ProxyContext context) {
            String spanId = context.getSpanId();
            String parentSpanId = context.getParentSpanId();
            // a router names no span: it is never charged limits, so what its calls cost goes to no aggregated-cost record
            String deploymentName = context.getDeployment() == null || context.getDeployment() instanceof Router
                    ? null : context.getDeployment().getName();
            TokenStats tokenStats = spans.get(spanId);
            if (tokenStats != null) {
                // the pass is re-entered with a router's next candidate: what the failed candidate's children
                // rolled up stays, and later reports credit the new candidate
                tokenStats.deploymentName = deploymentName;
            } else {
                tokenStats = new TokenStats(new TokenUsage(), parentSpanId, deploymentName);
                spans.put(spanId, tokenStats);
            }
            TokenStats parent = parentSpanId == null ? null : spans.get(parentSpanId);
            boolean callerSecuredBelow = parent != null && parent.securedBelow;
            if (context.isAnalyticsSecured() || callerSecuredBelow) {
                markSecuredBelow(spanId, tokenStats);
            }
            return callerSecuredBelow;
        }

        /**
         * Marks a secured pass's span and every ancestor span: the rows of the passes above it, read after this, are
         * written without bodies.
         */
        private void markSecuredBelow(String spanId, TokenStats tokenStats) {
            tokenStats.securedBelow = true;
            Set<String> visitedSpanIds = new HashSet<>();
            visitedSpanIds.add(spanId);
            String parentSpanId = tokenStats.parentSpanId;
            while (parentSpanId != null && visitedSpanIds.add(parentSpanId)) {
                TokenStats parent = spans.get(parentSpanId);
                if (parent == null) {
                    break;
                }
                parent.securedBelow = true;
                parentSpanId = parent.parentSpanId;
            }
        }

        /**
         * Removes the root's span and every span below it.
         *
         * @return whether another root span is left in the record
         */
        boolean endRoot(String rootSpanId) {
            Set<String> removedSpanIds = new HashSet<>();
            removedSpanIds.add(rootSpanId);
            boolean grown = true;
            while (grown) {
                grown = false;
                for (Map.Entry<String, TokenStats> entry : spans.entrySet()) {
                    if (removedSpanIds.contains(entry.getValue().parentSpanId) && removedSpanIds.add(entry.getKey())) {
                        grown = true;
                    }
                }
            }
            spans.keySet().removeAll(removedSpanIds);
            return spans.values().stream().anyMatch(tokenStats -> tokenStats.parentSpanId == null);
        }

        UsageStats getUsageStats(String spanId) {
            TokenStats tokenStats = spans.get(spanId);
            if (tokenStats == null) {
                return UsageStats.EMPTY;
            }
            return new UsageStats(tokenStats.tokenUsage, toUsagePerModelList(tokenStats.usagePerModel), List.of(), tokenStats.securedBelow);
        }

        /**
         * Rolls the reporting span's usage into every ancestor's subtree aggregate and per-model
         * breakdown, and returns the aggregated-cost increment for each ancestor along the way.
         * The mechanism is deployment-kind-agnostic: every span visited here is, by definition, an
         * ancestor with a descendant call, whatever kind of deployment it turns out to be.
         */
        List<AggregatedCost> updateStats(String spanId, String deploymentName, TokenUsage tokenUsage) {
            TokenStats tokenStats = spans.get(spanId);
            if (tokenStats == null) {
                return List.of();
            }
            // self: the reporting deployment's own usage replaces whatever was here, except
            // aggCost, which keeps accumulating (a descendant may have already rolled its
            // cost into this span before this deployment self-reported). usagePerModel is
            // not self-merged: a deployment's own usage is already visible via tokenUsage,
            // so its own breakdown only needs to cover what its descendants contributed.
            tokenStats.tokenUsage.assign(tokenUsage);

            List<AggregatedCost> aggregatedCosts = new ArrayList<>();
            BigDecimal delta = tokenUsage.getAggCost();
            String parentSpanId = tokenStats.parentSpanId;
            // a span that is its own ancestor would be rolled into forever, one more entry per step
            Set<String> visitedSpanIds = new HashSet<>();
            visitedSpanIds.add(spanId);
            while (parentSpanId != null) {
                if (!visitedSpanIds.add(parentSpanId)) {
                    log.warn("Span {} is its own ancestor through span {}: its usage is not rolled up any further", spanId, parentSpanId);
                    break;
                }
                tokenStats = spans.get(parentSpanId);
                if (tokenStats == null) {
                    log.warn("Parent span {} was not added to the trace context.", parentSpanId);
                    break;
                }
                // ancestors: only aggCost and the per-model breakdown roll up - raw token
                // counts are never accumulated into an ancestor's own tokenUsage.
                tokenStats.tokenUsage.increaseAggCost(delta);
                addUsagePerModel(tokenStats, deploymentName, tokenUsage);
                if (tokenStats.deploymentName != null && delta != null && delta.signum() > 0) {
                    aggregatedCosts.add(new AggregatedCost(tokenStats.deploymentName, delta));
                }
                parentSpanId = tokenStats.parentSpanId;
            }
            return aggregatedCosts;
        }

        /**
         * Appends this report as a new entry - no merge-by-name: two reports from the same
         * deployment name produce two separate entries, each carrying only that one report's usage.
         */
        private static void addUsagePerModel(TokenStats tokenStats, String deploymentName, TokenUsage tokenUsage) {
            // own copy, never the caller's reference: this node and every ancestor must be
            // able to accumulate independently without aliasing each other
            TokenUsage copy = new TokenUsage();
            copy.increase(tokenUsage);
            tokenStats.usagePerModel.add(new ModelTokenUsage(deploymentName, copy));
        }

        private static List<UsagePerModel> toUsagePerModelList(List<ModelTokenUsage> usagePerModel) {
            List<UsagePerModel> result = new ArrayList<>(usagePerModel.size());
            for (ModelTokenUsage entry : usagePerModel) {
                result.add(new UsagePerModel(result.size(), entry.getModel(), entry.getUsage()));
            }
            return result;
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ModelTokenUsage {
        String model;
        TokenUsage usage;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TokenStats {
        TokenUsage tokenUsage;
        String parentSpanId;
        String deploymentName;
        List<ModelTokenUsage> usagePerModel = new ArrayList<>();
        // a secured pass runs at or below this span, see TraceContext.markSecuredBelow; left out when false
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        boolean securedBelow;

        public TokenStats() {
        }

        public TokenStats(TokenUsage tokenUsage, String parentSpanId, String deploymentName) {
            this.tokenUsage = tokenUsage;
            this.parentSpanId = parentSpanId;
            this.deploymentName = deploymentName;
        }
    }

    /**
     * Aggregated-cost increment for one ancestor span, kind-agnostic: whatever kind of deployment
     * {@code deploymentName} turns out to be, it is credited the same way once it has a descendant
     * call rolling cost into it.
     */
    public record AggregatedCost(String deploymentName, BigDecimal cost) {
    }

    /**
     * @param total scalar subtree aggregate (drives cost/aggCost propagation), as before.
     * @param usagePerModel one entry per self-report from a descendant, indexed in report order;
     *                       repeated reports from the same deployment name are not merged.
     * @param aggregatedCosts aggregated-cost increment for every ancestor visited by this report,
     *                         empty for a pure read (nothing new is "known" outside an update).
     * @param securedBelow a secured pass started at or below the span: its row is written without bodies.
     */
    public record UsageStats(TokenUsage total, List<UsagePerModel> usagePerModel, List<AggregatedCost> aggregatedCosts, boolean securedBelow) {
        public static final UsageStats EMPTY = new UsageStats(null, List.of(), List.of());

        public UsageStats(TokenUsage total, List<UsagePerModel> usagePerModel, List<AggregatedCost> aggregatedCosts) {
            this(total, usagePerModel, aggregatedCosts, false);
        }
    }

    /**
     * A no-op tracer (e.g. OpenTelemetry's with a disabled SDK) gives every request all-zero ids: they would all share
     * one record, and a nested call would be its own parent.
     */
    private static boolean isUntraced(String traceId, String spanId) {
        return isZeroId(traceId) || isZeroId(spanId);
    }

    private static boolean isZeroId(String id) {
        return id != null && !id.isEmpty() && id.chars().allMatch(c -> c == '0');
    }

    /**
     * Applies {@code fn} to the usage record of the trace under its lock and stores the result with a fresh TTL.
     *
     * @return the result of {@code fn}, or {@code null} without writing if there is no record and {@code create}
     *     is false, or if {@code fn} returns {@code null}.
     */
    private <T> T update(String traceId, boolean create, Function<TraceContext, T> fn) {
        return blockingCallTracer.trace("cost_stats.update", () -> {
            RBucket<String> bucket = getBucket(traceId);
            try (var ignore = lockService.lock(bucket.getName())) {
                TraceContext traceContext = ProxyUtil.convertToObject(bucket.get(), TraceContext.class);
                if (traceContext == null && !create) {
                    return null;
                }
                if (traceContext == null) {
                    traceContext = new TraceContext();
                }
                T result = fn.apply(traceContext);
                if (result != null) {
                    bucket.set(ProxyUtil.convertToString(traceContext), traceContext.background ? backgroundTtl : ttl);
                }
                return result;
            }
        });
    }

    private RBucket<String> getBucket(String traceId) {
        return redis.getBucket(KEY_PREFIX + BlobStorageUtil.toStoragePath(prefix, traceId), StringCodec.INSTANCE);
    }
}
