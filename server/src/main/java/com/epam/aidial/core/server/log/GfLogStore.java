package com.epam.aidial.core.server.log;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.BudgetPayer;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.security.RuleMatcher;
import com.epam.aidial.core.server.token.AppliedRates;
import com.epam.aidial.core.server.token.CompletionTokensDetails;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.deltix.gflog.api.Log;
import com.epam.deltix.gflog.api.LogEntry;
import com.epam.deltix.gflog.api.LogFactory;
import com.epam.deltix.gflog.api.LogLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Metrics;
import io.vertx.core.buffer.Buffer;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.concurrent.BasicThreadFactory;
import org.apache.commons.lang3.mutable.MutableBoolean;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

@Slf4j
public class GfLogStore implements LogStore {

    private static final Log LOGGER = LogFactory.getLog("aidial.log");
    // Max allowed size is 4 mb for request/response body
    static final int MAX_BODY_SIZE_BYTES = 4 * 1024 * 1024;
    // Max allowed size for a single collected request header value
    private static final int MAX_HEADER_VALUE_LENGTH = 4 * 1024;
    // Max allowed size for a single collected claim value, matching the header limit
    private static final int MAX_CLAIM_VALUE_LENGTH = 4 * 1024;
    // the ,"name":" fragments of the optional spending_limits fields
    private static final String COST_OBJECT_KEY = ",\"cost_object\":\"";
    private static final String OUTCOME_KEY = ",\"outcome\":\"";
    private static final String PACKAGE_KEY = ",\"package\":\"";
    private static final String POLICY_KEY = ",\"policy\":\"";
    private static final String ASSIGNMENT_KEY = ",\"assignment\":\"";
    private static final String SOURCE_KEY = ",\"source\":\"";
    private static final String UID_KEY = ",\"uid\":\"";

    private static final String[] CONTROL_SYMBOLS = new String[0x1F + 1];

    static {
        for (int i = 0; i < CONTROL_SYMBOLS.length; i++) {
            String s = String.format("%04x", i);
            CONTROL_SYMBOLS[i] = s.toUpperCase();
        }
    }

    private final ExecutorService executor;
    private final AnalyticsSettings settings;
    // the config in force, read for analytics.securedSubject when a row is saved
    private final Supplier<Config> config;
    // bytes of bodies held by the rows that wait in the executor queue
    private final AtomicLong pendingBodyBytes = new AtomicLong();
    // true from the first row whose bodies are left out until a row is queued with them while under half the limit, so
    // a writer that hovers at the limit logs one episode, not two lines per row it writes. It only gates those two log
    // lines: admit leaves bodies out by the limit alone
    private final AtomicBoolean behind = new AtomicBoolean();
    private final Counter bodiesSkipped;
    // the limit on pendingBodyBytes; 0 or below means no limit
    private final long maxPendingBodyBytes;

    public GfLogStore(AnalyticsSettings settings, Supplier<Config> config) {
        this(settings, config, Runtime.getRuntime().maxMemory());
    }

    // with a config that secures nobody
    @VisibleForTesting
    GfLogStore(AnalyticsSettings settings) {
        this(settings, Config::new, Runtime.getRuntime().maxMemory());
    }

    @VisibleForTesting
    GfLogStore(AnalyticsSettings settings, long maxHeapBytes) {
        this(settings, Config::new, maxHeapBytes);
    }

    @VisibleForTesting
    GfLogStore(AnalyticsSettings settings, Supplier<Config> config, long maxHeapBytes) {
        this.settings = settings;
        this.config = config;
        double percent = settings.maxPendingBodyHeapPercent();
        // a double product: maxMemory() is Long.MAX_VALUE when the JVM has no heap limit, and a long would overflow
        maxPendingBodyBytes = percent > 0 ? (long) (maxHeapBytes * percent / 100) : -1;
        BasicThreadFactory factory = BasicThreadFactory.builder()
                .namingPattern("gflog-store-%d")
                .daemon(true)
                .build();
        executor = Executors.newSingleThreadExecutor(factory);

        Gauge.builder("dial_analytics_log_pending_body_bytes", pendingBodyBytes, AtomicLong::get)
                .description("Bytes of request and response bodies held by analytics log rows that wait to be written")
                .register(Metrics.globalRegistry);
        bodiesSkipped = Counter.builder("dial_analytics_log_bodies_skipped_total")
                .description("Analytics log rows written without bodies because the waiting bodies reached the limit")
                .register(Metrics.globalRegistry);
    }

    @Override
    public boolean isErrorRowsEnabled() {
        return settings.collectFailedRequests();
    }

    @Override
    public void save(AnalyticsLogContext logContext) {
        if (!LOGGER.isInfoEnabled() || !"POST".equals(logContext.getRequestMethod())) {
            return;
        }
        AnalyticsLogContext queued = admit(logContext);
        // run the process of saving analytics logs in a single thread in order to reduce memory footprint.
        // Gflog allocates a buffer per thread: the more threads the more buffers need to be allocated.
        executor.submit(() -> {
            try {
                return doSave(queued);
            } finally {
                release(queued);
            }
        });
    }

    /**
     * Whether the row is written without bodies: its caller's original key is {@code secured}, its pass is secured or
     * above a secured one (deployments with {@code analyticsSecured}), or the caller matches
     * {@code analytics.securedSubject} of the config in force when the row is saved, so a settings change applies from
     * the next saved row, a background job's included. An empty subject matches nobody.
     */
    public boolean isSecured(AnalyticsLogContext logContext) {
        if (logContext.isSecuredApiKey() || logContext.isSecuredDeployment()) {
            return true;
        }
        List<Rule> subject = config.get().getAnalytics().getSecuredSubject();
        return subject != null && !subject.isEmpty()
                && RuleMatcher.match(logContext.getUserRoles(), logContext.getUserEmail(), logContext.getUserClaims(), subject);
    }

    /**
     * Decides which row to queue. A secured caller's row never writes its bodies, and while the bodies already waiting
     * reach the limit no row does, so those rows are queued without them. A secured MCP row has its {@code mcp} field read
     * from its answer first (see {@link ToolTrace#readTrace}). The bodies kept are counted.
     */
    @VisibleForTesting
    AnalyticsLogContext admit(AnalyticsLogContext logContext) {
        if (isSecured(logContext)) {
            return ToolTrace.isTraced(logContext) ? ToolTrace.readTrace(logContext) : logContext.withoutBodies();
        }
        long bytes = countBodyBytes(logContext);
        long pending = pendingBodyBytes.get();
        if (maxPendingBodyBytes > 0 && pending >= maxPendingBodyBytes) {
            // a row with no bodies loses nothing, so it is not counted and does not start an episode
            if (bytes > 0) {
                bodiesSkipped.increment();
                if (behind.compareAndSet(false, true)) {
                    log.warn("Analytics log writer is behind: {} bytes of bodies wait to be written, limit is {} bytes. "
                            + "Rows are written without bodies until it catches up", pending, maxPendingBodyBytes);
                }
            }
            return logContext.withoutBodies();
        }
        if (behind.get() && pending * 2 < maxPendingBodyBytes && behind.compareAndSet(true, false)) {
            log.info("Analytics log writer caught up: {} bytes of bodies wait to be written. Rows carry bodies again", pending);
        }
        pendingBodyBytes.addAndGet(bytes);
        return logContext;
    }

    @VisibleForTesting
    void release(AnalyticsLogContext logContext) {
        pendingBodyBytes.addAndGet(-countBodyBytes(logContext));
    }

    private static long countBodyBytes(AnalyticsLogContext logContext) {
        String assembled = logContext.getAssembledStreamingResponse();
        return countBytes(logContext.getRequestBody()) + countBytes(logContext.getResponseBody())
                + (assembled == null ? 0 : assembled.length());
    }

    private static long countBytes(Buffer body) {
        return body == null ? 0 : body.length();
    }

    private Void doSave(AnalyticsLogContext logContext) {
        // Note. Any logs must be written by slf4j logger:
        // 1. before the prompt logger starts writing any message OR
        // 2. after the prompt logger ends writing messages

        LogEntry entry = LOGGER.log(LogLevel.INFO);
        try {
            append(logContext, entry);
            entry.commit();
        } catch (Throwable e) {
            entry.abort();
            log.warn("Can't save log due to the error", e);
        }
        return null;
    }

    @VisibleForTesting
    void append(AnalyticsLogContext logContext, LogEntry entry) throws JsonProcessingException {
        boolean withBodies = !logContext.isSecuredApiKey() && !logContext.isSecuredDeployment() && !logContext.isBodiesOmitted();
        ToolTrace.Mcp mcp = ToolTrace.mcp(logContext);

        append(entry, "{\"apiType\":\"DialOpenAI\",\"chat\":{\"id\":\"", false);
        append(entry, logContext.getConversationId(), true);

        append(entry, "\"}", false);

        if (logContext.getSessionId() != null) {
            append(entry, ",\"session\":{\"id\":\"", false);
            append(entry, logContext.getSessionId(), true);
            append(entry, "\"}", false);
        }

        append(entry, ",\"project\":{\"id\":\"", false);
        append(entry, logContext.getProject(), true);
        append(entry, "\"}", false);

        BudgetCheck budgetCheck = logContext.getBudgetCheck();
        if (budgetCheck != null) {
            append(entry, ",\"spending_limits\":{\"mode\":\"", false);
            append(entry, budgetCheck.mode().toValue(), true);
            append(entry, "\"", false);
            appendField(entry, COST_OBJECT_KEY, budgetCheck.costObject());
            appendField(entry, OUTCOME_KEY, budgetCheck.outcome() == null ? null : budgetCheck.outcome().toValue());
            appendField(entry, PACKAGE_KEY, budgetCheck.packageName());
            BudgetPayer payer = budgetCheck.payer();
            if (payer != null) {
                appendField(entry, POLICY_KEY, payer.instance().policyPath());
                appendField(entry, ASSIGNMENT_KEY, payer.instance().assignmentPath());
            }
            append(entry, "}", false);
        }

        if (logContext.getCostObject() != null) {
            append(entry, ",\"cost_object\":{\"id\":\"", false);
            append(entry, logContext.getCostObject(), true);
            append(entry, "\"", false);
            CostObject.Source source = logContext.getCostObjectSource();
            appendField(entry, SOURCE_KEY, source == null ? null : source.toValue());
            append(entry, "}", false);
        }

        if (logContext.getApiKeyId() != null) {
            append(entry, ",\"api_key\":{\"id\":\"", false);
            append(entry, logContext.getApiKeyId(), true);
            append(entry, "\"", false);
            appendField(entry, UID_KEY, logContext.getApiKeyUid());
            append(entry, "}", false);
        }

        append(entry, ",\"user\":{\"id\":\"", false);
        append(entry, logContext.getUserHash(), true);

        append(entry, "\",\"title\":\"", false);
        append(entry, logContext.getJobTitle(), true);
        append(entry, "\"}", false);

        if (settings.claimsEnabled()) {
            appendClaims(logContext, entry);
        }

        if (settings.collectHeaders()) {
            appendHeaders(logContext, entry);
        }

        TokenUsage tokenUsage = logContext.getTokenUsage();
        if (tokenUsage != null) {
            append(entry, ",\"token_usage\":{", false);
            append(entry, "\"completion_tokens\":", false);
            append(entry, Long.toString(tokenUsage.getCompletionTokens()), true);
            append(entry, ",\"prompt_tokens\":", false);
            append(entry, Long.toString(tokenUsage.getPromptTokens()), true);
            append(entry, ",\"total_tokens\":", false);
            append(entry, Long.toString(tokenUsage.getTotalTokens()), true);
            if (tokenUsage.getPromptTokensDetails() != null || tokenUsage.getCacheWriteTokensForAnalytics() != null) {
                PromptTokensDetails details = tokenUsage.getPromptTokensDetails();
                append(entry, ",\"prompt_tokens_details\":{\"cached_tokens\":", false);
                append(entry, Long.toString(details == null ? 0 : details.getCachedTokens()), true);
                append(entry, ",\"cache_write_tokens\":", false);
                Long effectiveCacheWrites = tokenUsage.getCacheWriteTokensForAnalytics();
                append(entry, Long.toString(effectiveCacheWrites != null ? effectiveCacheWrites : details.getCacheWriteTokens()), true);
                Map<String, Long> byTtl = tokenUsage.getCacheWriteTokensByTtl();
                if (byTtl != null && !byTtl.isEmpty()) {
                    append(entry, ",\"cache_write_tokens_by_ttl\":", false);
                    append(entry, ProxyUtil.MAPPER.writeValueAsString(byTtl), false);
                }
                append(entry, "}", false);
            }
            if (tokenUsage.getCompletionTokensDetails() != null) {
                CompletionTokensDetails details = tokenUsage.getCompletionTokensDetails();
                append(entry, ",\"completion_tokens_details\":{\"reasoning_tokens\":", false);
                append(entry, Long.toString(details.getReasoningTokens()), true);
                append(entry, "}", false);
            }
            if (tokenUsage.getCost() != null) {
                append(entry, ",\"deployment_price\":", false);
                append(entry, tokenUsage.getCost().toString(), true);
            }
            if (tokenUsage.getRates() != null) {
                appendRates(entry, tokenUsage.getRates());
            }
            if (tokenUsage.getAggCost() != null) {
                append(entry, ",\"price\":", false);
                append(entry, tokenUsage.getAggCost().toString(), true);
            }
            append(entry, "}", false);
        }

        List<UsagePerModel> usagePerModel = logContext.getUsagePerModel();
        if (usagePerModel != null && !usagePerModel.isEmpty()) {
            append(entry, ",\"usage_per_model\":", false);
            append(entry, ProxyUtil.MAPPER.writeValueAsString(usagePerModel), false);
        }

        if (logContext.getDecision() != null) {
            append(entry, ",\"decision\":", false);
            append(entry, ProxyUtil.MAPPER.writeValueAsString(logContext.getDecision()), false);
        }

        if (logContext.getSelection() != null) {
            append(entry, ",\"selection\":", false);
            append(entry, ProxyUtil.MAPPER.writeValueAsString(logContext.getSelection()), false);
        }

        if (logContext.getDeploymentName() != null) {
            append(entry, ",\"deployment\":\"", false);
            append(entry, logContext.getDeploymentName(), true);
            append(entry, "\"", false);
        }

        if (logContext.getParentDeployment() != null) {
            append(entry, ",\"parent_deployment\":\"", false);
            append(entry, logContext.getParentDeployment(), true);
            append(entry, "\"", false);
        }

        if (logContext.getRootDeployment() != null) {
            append(entry, ",\"root_deployment\":\"", false);
            append(entry, logContext.getRootDeployment(), true);
            append(entry, "\"", false);
        }

        List<String> executionPath = logContext.getExecutionPath();
        if (executionPath != null) {
            append(entry, ",\"execution_path\":", false);
            append(entry, ProxyUtil.MAPPER.writeValueAsString(executionPath), false);
        }

        if (logContext.getRouteName() != null) {
            append(entry, ",\"route_name\":\"", false);
            append(entry, logContext.getRouteName(), true);
            append(entry, "\"", false);
        }
        if (logContext.getRouteType() != null) {
            append(entry, ",\"route_type\":\"", false);
            append(entry, logContext.getRouteType(), true);
            append(entry, "\"", false);
        }

        appendMcp(entry, mcp);

        append(entry, ",\"operation_duration_ms\":", false);
        append(entry, Long.toString(logContext.getOperationDurationMs()), true);

        // without an assembled stream the field would only repeat the response body
        if (withBodies && logContext.getAssembledStreamingResponse() != null) {
            append(entry, ",\"assembled_response\":\"", false);
            appendBody(entry, Buffer.buffer(logContext.getAssembledStreamingResponse()));
            append(entry, "\"", false);
        }

        append(entry, ",\"trace\":{\"trace_id\":\"", false);
        append(entry, logContext.getTraceId(), true);

        append(entry, "\",\"core_span_id\":\"", false);
        append(entry, logContext.getSpanId(), true);

        String parentSpanId = logContext.getParentSpanId();
        if (parentSpanId != null) {
            append(entry, "\",\"core_parent_span_id\":\"", false);
            append(entry, logContext.getParentSpanId(), true);
        }

        append(entry, "\"},\"request\":{\"protocol\":\"", false);
        append(entry, logContext.getRequestProtocol(), true);

        append(entry, "\",\"method\":\"", false);
        append(entry, logContext.getRequestMethod(), true);

        append(entry, "\",\"uri\":\"", false);
        append(entry, logContext.getRequestUri(), true);

        append(entry, "\",\"time\":\"", false);
        append(entry, formatTimestamp(logContext.getRequestTimestamp()), true);

        if (withBodies) {
            append(entry, "\",\"body\":\"", false);
            appendBody(entry, logContext.getRequestBody());
        }

        append(entry, "\"},\"response\":{\"status\":\"", false);
        append(entry, Integer.toString(logContext.getResponseStatusCode()), true);

        if (logContext.getUpstreamEndpoint() != null) {
            append(entry, "\",\"upstream_uri\":\"", false);
            append(entry, logContext.getUpstreamEndpoint(), true);
        }

        if (logContext.getUpstreamId() != null) {
            append(entry, "\",\"upstream_id\":\"", false);
            append(entry, logContext.getUpstreamId(), true);
        }

        if (withBodies) {
            append(entry, "\",\"body\":\"", false);
            appendBody(entry, logContext.getResponseBody());
        }

        append(entry, "\"}}", false);
    }

    @VisibleForTesting
    static void append(LogEntry entry, String chars, boolean escape) {
        if (chars == null) {
            return;
        }

        if (!escape) {
            entry.append(chars);
            return;
        }

        int i;
        int j;

        for (i = 0, j = 0; i < chars.length(); i++) {
            final char c = chars.charAt(i);
            final char e = escape(c);

            if (e != 0) {
                entry.append(chars, j, i);
                entry.append('\\');
                entry.append(e);
                if (e == 'u') {
                    entry.append(CONTROL_SYMBOLS[c]);
                }
                j = i + 1;
            }
        }

        entry.append(chars, j, i);
    }

    @VisibleForTesting
    void appendClaims(AnalyticsLogContext context, LogEntry entry) throws JsonProcessingException {
        append(entry, ",\"claims\":{", false);
        MutableBoolean firstMember = new MutableBoolean(true);
        Set<String> written = mayRepeatNames() ? new HashSet<>() : null;
        if (settings.collectClaims()) {
            if (appendStringMember(entry, "user_id", context.getUserId(), firstMember)) {
                reserveName(written, "user_id");
            }
            List<String> roles = context.getUserRoles();
            if (roles != null) {
                appendSeparator(entry, firstMember);
                append(entry, "\"roles\":", false);
                append(entry, ProxyUtil.MAPPER.writeValueAsString(roles), false);
                reserveName(written, "roles");
            }
            if (appendStringMember(entry, "user_display_name", context.getUserDisplayName(), firstMember)) {
                reserveName(written, "user_display_name");
            }
        }
        appendAllowedClaims(context.getUserClaims(), entry, firstMember, written);
        append(entry, "}", false);
    }

    /**
     * Whether two sources may contribute the same member name, which would produce a duplicate JSON key. Within a
     * single source names are unique already: the allowlist is deduplicated when parsed, and so are the claim
     * payload's own field names.
     */
    private boolean mayRepeatNames() {
        boolean allowlisted = !settings.claimsAllowlist().isEmpty();
        return settings.collectClaims() && (allowlisted || settings.collectAllClaims())
                || settings.collectAllClaims() && allowlisted;
    }

    /**
     * Claims the member name, returning false when it was already written and must not be repeated. A null set means
     * no two sources are active, so nothing can collide.
     */
    private static boolean reserveName(@Nullable Set<String> written, String name) {
        return written == null || written.add(name);
    }

    private void appendAllowedClaims(ObjectNode claims, LogEntry entry, MutableBoolean firstMember,
                                     @Nullable Set<String> written) throws JsonProcessingException {
        if (claims == null) {
            return;
        }
        if (settings.collectAllClaims()) {
            Iterator<String> names = claims.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                appendClaimMember(entry, name, claims.get(name), firstMember, written);
            }
        }
        for (AnalyticsSettings.ClaimPath allowed : settings.claimsAllowlist()) {
            appendClaimMember(entry, allowed.name(), resolveClaim(claims, allowed.segments()), firstMember, written);
        }
    }

    private static JsonNode resolveClaim(ObjectNode claims, List<String> path) {
        JsonNode node = claims;
        for (String segment : path) {
            node = node.get(segment);
            if (node == null) {
                return null;
            }
        }
        return node;
    }

    private static void appendClaimMember(LogEntry entry, String name, JsonNode value, MutableBoolean firstMember,
                                          @Nullable Set<String> written) throws JsonProcessingException {
        if (value == null || value.isNull() || !reserveName(written, name)) {
            return;
        }
        appendSeparator(entry, firstMember);
        append(entry, "\"", false);
        append(entry, name, true);
        append(entry, "\":", false);
        String json = ProxyUtil.MAPPER.writeValueAsString(value);
        if (json.length() <= MAX_CLAIM_VALUE_LENGTH) {
            // already valid JSON, so it must not be escaped again
            append(entry, json, false);
        } else {
            // cutting JSON in half would not parse, so an oversized value is reported as a truncated string instead
            append(entry, "\"", false);
            append(entry, truncate(json, MAX_CLAIM_VALUE_LENGTH), true);
            append(entry, ">>\"", false);
        }
    }

    @VisibleForTesting
    void appendHeaders(AnalyticsLogContext context, LogEntry entry) {
        append(entry, ",\"headers\":{", false);
        Map<String, List<String>> headers = context.getRequestHeaders();
        MutableBoolean firstMember = new MutableBoolean(true);
        if (headers != null) {
            for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                String name = header.getKey();
                if (!isHeaderCollectable(name)) {
                    continue;
                }
                appendSeparator(entry, firstMember);
                append(entry, "\"", false);
                append(entry, name, true);
                append(entry, "\":\"", false);
                String value = String.join(", ", header.getValue());
                boolean truncated = value.length() > MAX_HEADER_VALUE_LENGTH;
                if (truncated) {
                    value = truncate(value, MAX_HEADER_VALUE_LENGTH);
                }
                append(entry, value, true);
                if (truncated) {
                    // append a special marker that the value is cut off due to its large size
                    append(entry, ">>", false);
                }
                append(entry, "\"", false);
            }
        }
        append(entry, "}", false);
    }

    private boolean isHeaderCollectable(String name) {
        List<Pattern> allowlist = settings.headersAllowlist();
        if (allowlist != null && !matchesAny(allowlist, name)) {
            return false;
        }
        return !matchesAny(settings.headersBlacklist(), name);
    }

    private static boolean matchesAny(List<Pattern> patterns, String name) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(name).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true when the member was written, false when there was no value to write.
     */
    private static boolean appendStringMember(LogEntry entry, String name, String value, MutableBoolean firstMember) {
        if (value == null) {
            return false;
        }
        appendSeparator(entry, firstMember);
        append(entry, "\"", false);
        append(entry, name, true);
        append(entry, "\":\"", false);
        append(entry, value, true);
        append(entry, "\"", false);
        return true;
    }

    private static void appendRates(LogEntry entry, AppliedRates rates) {
        append(entry, ",\"rates\":{", false);
        MutableBoolean firstMember = new MutableBoolean(true);
        appendRate(entry, "prompt", rates.prompt(), firstMember);
        appendRate(entry, "completion", rates.completion(), firstMember);
        appendRate(entry, "cache_read", rates.cacheRead(), firstMember);
        appendRate(entry, "cache_write", rates.cacheWrite(), firstMember);
        if (!rates.cacheWriteByTtl().isEmpty()) {
            appendSeparator(entry, firstMember);
            append(entry, "\"cache_write_by_ttl\":{", false);
            MutableBoolean firstTtl = new MutableBoolean(true);
            for (Map.Entry<String, BigDecimal> rateByTtl : rates.cacheWriteByTtl().entrySet()) {
                appendRate(entry, rateByTtl.getKey(), rateByTtl.getValue(), firstTtl);
            }
            append(entry, "}", false);
        }
        append(entry, "}", false);
    }

    private static void appendRate(LogEntry entry, String name, @Nullable BigDecimal rate, MutableBoolean firstMember) {
        if (rate == null) {
            return;
        }
        appendSeparator(entry, firstMember);
        append(entry, "\"", false);
        append(entry, name, true);
        append(entry, "\":", false);
        append(entry, rate.toPlainString(), false);
    }

    private static void appendSeparator(LogEntry entry, MutableBoolean firstMember) {
        if (firstMember.isTrue()) {
            firstMember.setFalse();
        } else {
            append(entry, ",", false);
        }
    }

    /**
     * Cuts a value known to be longer than {@code length}, never between the halves of a surrogate pair: a lone
     * surrogate has no UTF-8 encoding and would reach the log as a replacement character at best.
     */
    static String truncate(String value, int length) {
        int end = Character.isHighSurrogate(value.charAt(length - 1)) ? length - 1 : length;
        return value.substring(0, end);
    }

    private static void appendBody(LogEntry entry, Buffer buffer) {
        if (buffer == null) {
            return;
        }
        boolean largeBuffer = exceedLimit(buffer);
        if (largeBuffer) {
            buffer = buffer.slice(0, MAX_BODY_SIZE_BYTES);
        }
        byte[] bytes = buffer.getBytes();
        String chars = new String(bytes, StandardCharsets.UTF_8); // not efficient, but ok for now
        append(entry, chars, true);
        if (largeBuffer) {
            // append a special marker that entry is cut off due to its large size
            append(entry, ">>", false);
        }
    }

    private static char escape(char c) {
        return switch (c) {
            case '\b' -> 'b';
            case '\f' -> 'f';
            case '\n' -> 'n';
            case '\r' -> 'r';
            case '\t' -> 't';
            case '"', '\\', '/' -> c;
            default -> c <= 0x1F ? 'u' : 0;
        };
    }

    private static String formatTimestamp(long timestamp) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.of("UTC"))
                .format(DateTimeFormatter.ISO_DATE_TIME);
    }

    private static boolean exceedLimit(Buffer body) {
        return body.length() > MAX_BODY_SIZE_BYTES;
    }

    /**
     * Appends the {@code mcp} object of an MCP row.
     */
    private static void appendMcp(LogEntry entry, @Nullable ToolTrace.Mcp mcp) {
        if (mcp != null) {
            append(entry, ",\"mcp\":{\"method\":\"", false);
            append(entry, mcp.method(), true);
            append(entry, "\"", false);
            appendField(entry, ",\"tool\":\"", mcp.tool());
            appendField(entry, OUTCOME_KEY, mcp.outcome());
            if (mcp.errorCode() != null) {
                append(entry, ",\"error_code\":", false);
                append(entry, Long.toString(mcp.errorCode()), false);
            }
            append(entry, "}", false);
        }
    }

    /**
     * Appends {@code ,"name":"value"} to an open object, or nothing when the value is null.
     *
     * @param key the {@code ,"name":"} fragment, one of the {@code *_KEY} constants
     */
    private static void appendField(LogEntry entry, String key, String value) {
        if (value != null) {
            append(entry, key, false);
            append(entry, value, true);
            append(entry, "\"", false);
        }
    }
}
