package com.epam.aidial.core.server.log;

import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.BackgroundJobRecord;
import com.epam.aidial.core.server.data.RouteType;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.encryption.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.service.ResponsesApiClient;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.MergeChunks;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.buffer.ByteBufInputStream;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import lombok.Builder;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Scanner;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

@Slf4j
@Getter
@Builder(toBuilder = true)
public class AnalyticsLogContext {

    private static final Pattern SSE_COMMENT_LINE = Pattern.compile("^:.*$", Pattern.MULTILINE);

    private final String traceId;
    private final String spanId;
    private final String parentSpanId;

    private final String project;
    // the cost object of the caller that started the chain, and where it came from
    private final String costObject;
    private final CostObject.Source costObjectSource;
    // the id of the API key that started the chain; null when a token did
    private final String apiKeyId;
    // the uid of that key, see Key.uid; null when it has none
    private final String apiKeyUid;
    private final String userHash;
    private final String conversationId;
    private final String sessionId;
    private final String jobTitle;
    private final boolean securedApiKey;
    // the pass is secured or above a secured one (see ProxyContext#isAnalyticsSecured): written without bodies
    private final boolean securedDeployment;
    // what the pre-call budget check found for a JWT caller's model call; null when budgets were not considered
    private final BudgetCheck budgetCheck;

    private final String userId;
    private final List<String> userRoles;
    // what an email rule of analytics.securedSubject matches; not written to the row
    private final String userEmail;
    private final String userDisplayName;
    // the whole claim payload as the identity provider returned it; filtered by analytics.claimsAllowlist on write
    private final ObjectNode userClaims;
    private final Map<String, List<String>> requestHeaders;

    private final String deploymentName;
    private final String parentDeployment;
    // the deployment or route the client called in the request that started the chain, see ApiKeyData.resolveRootDeployment
    private final String rootDeployment;
    private final List<String> executionPath;
    // set on the router row of a decided request only
    private final RouterDecision.AnalyticsDecision decision;
    // set on the row of the deployment that served a decided request only
    private final RouterDecision.Selection selection;

    private final String requestProtocol;
    private final String requestMethod;
    private final String requestUri;
    private final long requestTimestamp;
    private final Buffer requestBody;

    private final String upstreamEndpoint;
    // the id of the model upstream Core chose for the pass, see resolveUpstreamId(ProxyContext)
    private final String upstreamId;

    private final String routeName;
    private final String routeType;

    // the JSON-RPC method and the tools/call tool name of an MCP pass, for the row's mcp field (see ToolTrace)
    private final McpCall mcpCall;

    private final int responseStatusCode;
    private final Buffer responseBody;
    private final String assembledStreamingResponse;
    // true for a copy made by withoutBodies(); the row is then written like one for a secured key
    private final boolean bodiesOmitted;
    // a secured MCP row's mcp field, read from its answer by ToolTrace#readTrace before the bodies are dropped; null on
    // other rows, which read it when they are written
    private final ToolTrace.Mcp tracedMcp;

    private final TokenUsage tokenUsage;
    private final List<UsagePerModel> usagePerModel;

    private final long operationDurationMs;

    /**
     * A copy that no longer references the body buffers, so they can be collected while the row waits to be written.
     */
    AnalyticsLogContext withoutBodies() {
        return toBuilder().requestBody(null).responseBody(null).assembledStreamingResponse(null).bodiesOmitted(true).build();
    }

    /**
     * The row of a pass. An alias pass has no bodies in its row: it relays its target's answer, and the target pass's
     * row logs them once. Every other pass, one Core serves in process included, logs its bodies.
     */
    public static AnalyticsLogContext from(ProxyContext context, String assembledStreamingResponse) {
        Buffer responseBody = context.getResponseBody();
        Route route = context.getRoute();
        RouteType routeType = context.getRouteType();
        AnalyticsLogContext row = AnalyticsLogContext.builder()
                .traceId(context.getTraceId())
                .spanId(context.getSpanId())
                // the pass that asked the router is the router row's child
                .parentSpanId(context.getDecision() != null ? context.getDecision().getHop().spanId() : context.getParentSpanId())
                .project(context.getProject())
                .costObject(context.getCostObject())
                .costObjectSource(context.getCostObjectSource())
                .apiKeyId(context.getKeyId())
                .apiKeyUid(context.getKeyUid())
                .userHash(context.getUserHash())
                .conversationId(context.getRequestHeader(Proxy.HEADER_CONVERSATION_ID))
                .sessionId(GenAiTraceAttributes.resolveConversationId(context))
                .jobTitle(context.getRequestHeader(Proxy.HEADER_JOB_TITLE))
                .securedApiKey(context.isSecuredApiKey())
                .securedDeployment(context.isAnalyticsSecured() || context.isSecuredBelow())
                .budgetCheck(context.getBudgetCheck())
                .userId(context.getUserId())
                .userRoles(context.getUserRoles())
                .userEmail(context.getUserEmail())
                .userDisplayName(context.getUserDisplayName())
                .userClaims(context.getUserClaims())
                .requestHeaders(toHeadersMap(context.getRequest().headers()))
                .deploymentName(context.getDeployment() != null ? context.getDeployment().getName() : null)
                .parentDeployment(context.getDecision() != null
                        ? context.getDecision().getRouterName()
                        : getParentDeployment(context.getSourceDeployment(), context.getInterceptors(), context.getExecutionPath()))
                .rootDeployment(ApiKeyData.resolveRootDeployment(context))
                .executionPath(context.getExecutionPath())
                .selection(ApiKeyData.resolveSelection(context))
                .requestProtocol(context.getRequest().version().alpnName().toUpperCase())
                .requestMethod(context.getRequest().method().name())
                .requestUri(context.getRequest().uri())
                .requestTimestamp(context.getRequestTimestamp())
                .requestBody(context.getRequestBody())
                .upstreamEndpoint(Optional.ofNullable(context.getUpstreamRoute())
                        .map(UpstreamRoute::get)
                        .map(Upstream::getEndpoint)
                        .orElse(null))
                .upstreamId(resolveUpstreamId(context))
                .routeName(route == null ? null : route.getName())
                .routeType(routeType == null ? null : routeType.getValue())
                .mcpCall(context.getMcpCall())
                .responseStatusCode(context.getResponse().getStatusCode())
                .responseBody(responseBody)
                .assembledStreamingResponse(assembledStreamingResponse)
                .tokenUsage(context.getTokenUsage())
                .usagePerModel(context.getUsagePerModel())
                .operationDurationMs(context.calculateOperationDurationMs())
                .build();
        // an alias relays its target's answer: the target pass's row logs the bodies once
        return context.getDeployment() instanceof AliasPass ? row.withoutBodies() : row;
    }

    /**
     * The row of a background job, written when it ends.
     *
     * @param securedBelow the usage read before the row found the job's span marked by a secured pass at or below it
     */
    public static AnalyticsLogContext from(BackgroundJobRecord record, ResponsesApiClient.TerminalResult result, List<UsagePerModel> usagePerModel,
                                           boolean securedBelow) {
        return AnalyticsLogContext.builder()
                .traceId(record.traceId())
                .spanId(record.spanId())
                .parentSpanId(record.routerHop() != null ? record.routerHop().spanId() : record.parentSpanId())
                .project(record.project())
                .costObject(record.costObject())
                .costObjectSource(record.costObjectSource())
                .apiKeyId(record.keyId())
                .apiKeyUid(record.keyUid())
                .userHash(record.userHash())
                .conversationId(record.conversationId())
                .sessionId(record.sessionId())
                .jobTitle(record.jobTitle())
                .securedApiKey(record.securedApiKey())
                .securedDeployment(record.analyticsSecured() || securedBelow)
                .userId(record.userId())
                .userRoles(record.userRoles())
                .userEmail(record.userEmail())
                .userDisplayName(record.userDisplayName())
                .userClaims(record.userClaims())
                .requestHeaders(record.requestHeaders())
                .deploymentName(record.deploymentName())
                .parentDeployment(record.parentDeployment())
                .rootDeployment(record.rootDeployment())
                .executionPath(record.executionPath())
                // a record an older Core wrote has no selection, but its decision names the serving deployment
                .selection(record.selection() != null ? record.selection() : record.decision() == null ? null : record.decision().toSelection())
                .requestProtocol(record.requestProtocol())
                .requestMethod(record.requestMethod())
                .requestUri(record.requestUri())
                .requestTimestamp(record.requestTimestamp())
                .requestBody(Buffer.buffer(record.requestBody()))
                .upstreamEndpoint(record.upstreamEndpoint())
                .upstreamId(record.upstreamId())
                .responseStatusCode(result == null ? 500 : 200) // 500 when expired
                .responseBody(result == null ? null : result.body())
                .tokenUsage(result == null ? null : result.usage())
                .usagePerModel(usagePerModel)
                .operationDurationMs(operationDurationMs(record))
                .build();
    }

    /**
     * The row of a pass that ended in an error. When Core refused a resolved deployment before the pass had its key (its own
     * {@code 429}), the parent comes from the path that key would have had.
     */
    static AnalyticsLogContext fromError(ProxyContext context) {
        AnalyticsLogContext row = from(context, null);
        if (context.getDecision() != null || context.getExecutionPath() != null || context.getDeployment() == null) {
            return row;
        }
        return row.toBuilder()
                .parentDeployment(getParentDeployment(context.getSourceDeployment(), context.getInterceptors(), ApiKeyData.pathOf(context)))
                .build();
    }

    /**
     * A job has no response body to measure against, so it is measured from when the core accepted the request to
     * when it emits the log entry. That includes the poller's detection lag — up to
     * {@code backgroundJob.maxPollIntervalMs} once the backoff has grown — and an expired job reports the whole time
     * the core waited before giving up. A live request stops at its response body instead, see
     * {@link ProxyContext#calculateOperationDurationMs()}.
     */
    private static long operationDurationMs(BackgroundJobRecord record) {
        // both bounds are wall-clock, so a backwards clock adjustment in between must not produce a negative duration
        return Math.max(0, System.currentTimeMillis() - record.requestTimestamp());
    }

    public static Map<String, List<String>> toHeadersMap(MultiMap headers) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (String name : headers.names()) {
            map.put(name, headers.getAll(name));
        }
        return map;
    }

    /**
     * The router's row of a decided request, from the row of the pass that asked the router, without its bodies,
     * upstream and route. Its cost is what that pass's span rolled up: {@code price} the cost of everything below it,
     * {@code usage_per_model} those calls and the serving deployment's own report, which its span's breakdown leaves
     * out. Token counts stay zero: the router made no model call.
     */
    public static AnalyticsLogContext routerRow(AnalyticsLogContext serving, RouterDecision.AnalyticsDecision decision, RouterDecision.Hop hop,
                                                TokenStatsTracker.UsageStats stats) {
        TokenUsage usage = null;
        List<UsagePerModel> usagePerModel = null;
        TokenUsage spanUsage = stats.total();
        if (spanUsage != null) {
            usage = new TokenUsage();
            usage.setAggCost(spanUsage.getAggCost());
            usagePerModel = new ArrayList<>(stats.usagePerModel());
            if (!spanUsage.isEmpty()) {
                usagePerModel.add(new UsagePerModel(usagePerModel.size(), decision.deployment(), spanUsage));
            }
        }
        return serving.toBuilder()
                .spanId(hop.spanId())
                .parentSpanId(hop.parentSpanId())
                .deploymentName(decision.router())
                .parentDeployment(hop.parentDeployment())
                .executionPath(hop.executionPath())
                .decision(decision)
                .selection(null)
                // the router pays nothing, and its price rolls up the model's, which the model's row names the budget of
                .budgetCheck(null)
                .requestBody(null)
                .responseBody(null)
                .assembledStreamingResponse(null)
                .bodiesOmitted(true)
                .upstreamEndpoint(null)
                .upstreamId(null)
                .routeName(null)
                .routeType(null)
                .tokenUsage(usage)
                .usagePerModel(usagePerModel)
                .build();
    }

    /**
     * The id of the model upstream Core chose for the pass, or null when the upstream has no id or a blank one, or
     * the deployment declares no upstreams: the synthetic upstream Core builds then has its endpoint as its id, which
     * the row already carries as the upstream uri.
     */
    @Nullable
    public static String resolveUpstreamId(ProxyContext context) {
        UpstreamRoute route = context.getUpstreamRoute();
        Upstream upstream = route == null ? null : route.get();
        if (upstream == null || !EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            return null;
        }
        String id = upstream.getId();
        return id == null || id.isBlank() ? null : id;
    }

    public static String getParentDeployment(String sourceDeployment, List<String> interceptors, List<String> executionPath) {
        if (interceptors == null) {
            return sourceDeployment;
        }
        if (executionPath == null) {
            return null;
        }
        int i = executionPath.size() - 2;
        for (int j = interceptors.size() - 1; i >= 0 && j >= 0; i--, j--) {
            String deployment = executionPath.get(i);
            String interceptor = interceptors.get(j);
            if (!deployment.equals(interceptor)) {
                log.warn("Can't find parent deployment because interceptor path doesn't match: expected - {}, actual - {}", interceptor, deployment);
                return null;
            }
        }
        return i < 0 ? null : executionPath.get(i);
    }

    /**
     * Assembles streaming Chat Completions response into a single one.
     * The assembling process merges chunks of the streaming response one by one using separator: <code>\n*data: *</code>
     *
     * @param response byte array response to be assembled.
     * @return assembled streaming response
     */
    @Nullable
    public static String assembleStreamingChatCompletionsResponse(@Nullable Buffer response) {
        if (response == null) {
            return null;
        }
        try (Scanner scanner = new Scanner(new ByteBufInputStream(response.getByteBuf()))) {
            ObjectNode last = null;
            JsonNode usage = null;
            JsonNode statistics = null;
            JsonNode systemFingerprint = null;
            JsonNode model = null;
            MergeChunks.Merger choicesMerger = new MergeChunks.Merger();
            // each chunk is separated by one or multiple new lines with the prefix: 'data:' (except the first chunk)
            // chunks may contain `data:` inside chunk data, which may lead to incorrect parsing
            scanner.useDelimiter("(^data: *|\n+data: *)");
            while (scanner.hasNext()) {
                String chunk = SSE_COMMENT_LINE.matcher(scanner.next()).replaceAll("");
                if (chunk.isBlank()) {
                    continue;
                }
                if (chunk.startsWith("[DONE]")) {
                    break;
                }
                ObjectNode tree = (ObjectNode) ProxyUtil.MAPPER.readTree(chunk);
                usage = MergeChunks.merge(usage, tree.get("usage"));
                statistics = MergeChunks.merge(statistics, tree.get("statistics"));
                if (tree.get("system_fingerprint") != null) {
                    systemFingerprint = tree.get("system_fingerprint");
                }
                if (model == null && tree.get("model") != null) {
                    model = tree.get("model");
                }
                last = tree;
                choicesMerger.add(tree.get("choices"));
            }

            JsonNode choices = choicesMerger.result();
            if (last == null) {
                log.warn("no chunk is found in streaming response");
                return "{}";
            }

            ObjectNode result = ProxyUtil.MAPPER.createObjectNode();
            result.set("id", last.get("id"));
            result.put("object", "chat.completion");
            result.set("created", last.get("created"));
            result.set("model", model);

            if (usage != null) {
                MergeChunks.removeIndices(usage);
                result.set("usage", usage);
            }
            if (statistics != null) {
                MergeChunks.removeIndices(statistics);
                result.set("statistics", statistics);
            }
            if (systemFingerprint != null) {
                result.set("system_fingerprint", systemFingerprint);
            }

            if (choices != null) {
                if (choices.isArray()) {
                    for (JsonNode choice : choices) {
                        MergeChunks.removeIndices(choice);
                        if (choice.isObject()) {
                            ObjectNode choiceObj = (ObjectNode) choice;
                            JsonNode delta = choiceObj.get("delta");
                            if (delta != null) {
                                choiceObj.set("message", delta);
                                choiceObj.remove("delta");
                            }
                        }
                    }
                }

                result.set("choices", choices);
            }
            return ProxyUtil.convertToString(result);
        } catch (Throwable e) {
            log.warn("Can't assemble streaming response", e);
            return "{}";
        }
    }
}
