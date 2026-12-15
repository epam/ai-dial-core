package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.RouteType;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.data.cache.CacheBreakpointContext;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.BudgetPayer;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.McpCall;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.proxy.embedded.EmbeddedServerRequest;
import com.epam.aidial.core.server.proxy.embedded.VertxHostDelegate;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.tracing.TracingSettings;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.util.UrlUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.ServerWebSocket;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.annotation.Nullable;

@Slf4j
@Getter
@Setter
public class ProxyContext {
    private static final Set<CharSequence> CORS_SAFE_LIST = Stream.of(
                    HttpHeaders.CACHE_CONTROL,
                    HttpHeaders.CONTENT_LANGUAGE,
                    HttpHeaders.CONTENT_LENGTH,
                    HttpHeaders.CONTENT_TYPE,
                    HttpHeaders.EXPIRES,
                    HttpHeaders.LAST_MODIFIED)
            .map(header -> header.toString().toLowerCase())
            .collect(Collectors.toUnmodifiableSet());

    private final Proxy proxy;
    // API key of root requester
    private final Key key;
    private final HttpServerRequest request;
    private final HttpServerResponse response;
    // OpenTelemetry trace ID
    private final String traceId;
    // API key data associated with the current request
    private final ApiKeyData apiKeyData;
    // OpenTelemetry span ID created by the Core
    private final String spanId;
    // OpenTelemetry parent span ID created by the Core
    private final String parentSpanId;
    // OpenTelemetry trace flags
    private final String traceFlags;
    // deployment name of the source(application/model) associated with the current request
    private final String sourceDeployment;
    private final String decodedSourceDeployment;

    @Setter(AccessLevel.NONE)
    private Deployment deployment;
    // the pass has served a analyticsSecured deployment: the interceptor or router candidate it switches to stays secured
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean servedAnalyticsSecured;
    // a usage read before the row found this pass's span marked by a secured pass at or below it; never cleared, so a
    // later read that finds no record (a router's next candidate, a lost trace record) keeps it
    @Setter(AccessLevel.NONE)
    private boolean securedBelow;
    // the caller's span was marked by a secured pass below it when this pass started its span: the caller has seen the
    // secured answer and may pass it on, so this pass is secured too
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean callerSecuredBelow;
    private String userId;
    // the JSON-RPC method and the tools/call tool name an MCP pass read from its request; null otherwise
    private McpCall mcpCall;
    private List<String> userRoles;
    // the cost object the identity provider resolved from the caller's token at costObjectPath
    private String claimCostObject;
    // the root request's X-DIAL-BUDGET, <costObject>/<id>, checked; null when it indicates none
    private String budgetIndication;
    // the cost object the root request's headers named where the identity provider has no costObjectPath: the
    // indicated budget's, else X-DIAL-COST-OBJECT; null when they name none or the default
    private String headerCostObject;
    /**
     * The id of the API key that started the chain: the root key's own on a root call, the one the per-request key
     * carries on a later call; null for a JWT chain and for a key without an id.
     */
    @Setter(AccessLevel.NONE)
    private String keyId;
    // the uid of that key (see Key.uid), set as keyId is; null for a file key too
    @Setter(AccessLevel.NONE)
    private String keyUid;
    // what the pre-call budget check found, for the analytics row and the charge; null when budgets were not considered
    private BudgetCheck budgetCheck;
    private String userHash;
    private TokenUsage tokenUsage;
    private List<UsagePerModel> usagePerModel;
    // Raw usage JSON accumulated live from SSE events, for pricing decision-tree evaluation. Null
    // for non-streaming requests, where ModelCostCalculator parses responseBody directly instead.
    private JsonNode pricingUsageNode;
    private Route route;
    private RouteType routeType;
    private UpstreamRoute upstreamRoute;
    private ProxyRequest proxyRequest;
    private String proxyRequestUri;
    private ProxyResponse proxyResponse;
    private Buffer requestBody;
    private Buffer responseBody;
    private long requestTimestamp;
    private long requestBodyTimestamp;
    private long proxyConnectTimestamp;
    private long proxyResponseTimestamp;
    private long responseBodyTimestamp;
    private ExtractedClaims extractedClaims;
    private ApiKeyData proxyApiKeyData;
    // deployment triggers interceptors
    private String initialDeployment;
    // List of interceptors copied from the deployment config, global interceptors and application type interceptors
    private List<String> interceptors;
    private boolean isStreamingRequest;
    private String traceOperation;
    // userName to be extracted from JWT or project name belongs to API key
    private String userDisplayName;
    private CacheBreakpointContext cacheBreakpointContext;
    private ServerWebSocket serverWebSocket;
    private boolean isStoreResponse;
    private boolean isBackgroundJob;
    // Completion ownership is decided only when registration settles, including on a broken stream.
    private Future<Boolean> backgroundJobRegistration = Future.succeededFuture(false);

    // read from the log layout and the OTLP log record processor, which AsyncTaskExecutor may run on a virtual thread
    // sharing this Vert.x context
    private final Map<String, Object> tracingAttributes = new ConcurrentHashMap<>();
    // the merged chat completions body, or the terminal Responses frame - whichever surface streamed
    private String assembledStreamingResponse;
    // the body of the in-process call this child pass serves: an origin plugin's call, or an alias pass's to its target
    private ObjectNode callTree;
    /**
     * Whether this child pass is the target pass of an alias call, served in process under an alias whose span is a
     * server span of the alias chain (not an origin plugin's): it writes its span attributes and log enrichment on the
     * current span, the alias pass's, which an origin plugin's call does not.
     */
    private boolean aliasTargetPass;
    /**
     * The alias whose target pass this request is, named by the per-request key and found when the deployment is looked
     * up to be called ({@code DeploymentService.findCallableDeployment}); the rate limits of the target come from the
     * roles it admits.
     */
    private Alias callingAlias;
    /**
     * The url of the deployment a delegated link grants this pass ({@code DeploymentGrants.urlOf}): the candidate a
     * router in decision mode has a link to, or the deployment a holder's request names. Null when nothing is granted.
     */
    private String linkGrant;
    /**
     * The caller's roles that count for the limits of a granted deployment that admits none of them by its own rule:
     * those the deployment the client called first admits. Null when that rule leaves the caller a role, or the
     * deployment is not granted.
     */
    private List<String> entryLimitRoles;
    // the tree the chain serialised into requestBody, kept for the plugin of an embedded interface until it is called
    private ObjectNode requestTree;
    // the hosts of the in-process calls this pass's plugin makes, one per attempt
    private List<VertxHostDelegate> hostDelegates;
    // the router's verdict when a router in decision mode chose the deployment of this pass
    private RouterDecision decision;
    // X-DIAL-APPLICATION-PROPERTIES for a typed router, built once in the pass that reaches it, before any connection
    private String routerPropertiesHeader;
    // the upstream's whole buffered body arrived: a failure after this is not a broken answer to fall back from
    private boolean upstreamBodyReceived;
    // what the serving deployment's report returned for this pass's span, for the router row of a decided request
    private TokenStatsTracker.UsageStats spanUsageStats;
    // the client's body bytes as they arrived, kept while a decision may still fall back to another candidate
    private Buffer originalRequestBody;

    // the org units above those where the caller holds a role, read at most once per request
    private Set<String> unitsAboveHeldRoles;

    // the star rights the covering record still allows, read at most once per request
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private Set<ResourceAccessType> starRights;

    // the use of a pending star was written to the audit log, once per request
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private final AtomicBoolean starUseLogged = new AtomicBoolean();

    // stands for "nothing to read" in masterApiKeyData, so a miss or a failed read is not repeated
    private static final ApiKeyData NO_MASTER_COPY = new ApiKeyData();

    // the caller's per request key as the Redis master holds it, read about once per request (two concurrent checks may
    // both read it); null until read, NO_MASTER_COPY when there is nothing to read
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private volatile ApiKeyData masterApiKeyData;

    public boolean isBackgroundJobRecorded() {
        return backgroundJobRegistration.succeeded() && Boolean.TRUE.equals(backgroundJobRegistration.result());
    }

    public ProxyContext(Proxy proxy, HttpServerRequest request, ApiKeyData apiKeyData,
                        ExtractedClaims extractedClaims, String traceId, String spanId, String traceFlags) {
        this.proxy = proxy;
        this.apiKeyData = apiKeyData;
        this.request = request;
        this.response = request.response();
        this.requestTimestamp = System.currentTimeMillis();
        this.key = apiKeyData.getOriginalKey();
        if (apiKeyData.getPerRequestKey() != null) {
            initExtractedClaims(apiKeyData.getExtractedClaims(), apiKeyData.getOriginalKey());
            this.budgetIndication = apiKeyData.getBudgetIndication();
            this.headerCostObject = apiKeyData.getHeaderCostObject();
            this.keyId = apiKeyData.getKeyId();
            this.keyUid = apiKeyData.getKeyUid();
            this.traceId = apiKeyData.getTraceId();
            this.parentSpanId = apiKeyData.getSpanId();
            this.sourceDeployment = apiKeyData.getSourceDeployment();
            this.decodedSourceDeployment = sourceDeployment != null ? UrlUtil.tryDecodePath(sourceDeployment) : null;
        } else {
            initExtractedClaims(extractedClaims, apiKeyData.getOriginalKey());
            // the key starts the chain only when no token came with it
            Key chainKey = extractedClaims == null ? key : null;
            this.keyId = chainKey == null ? null : chainKey.getId();
            this.keyUid = chainKey == null ? null : chainKey.getUid();
            this.traceId = traceId;
            this.parentSpanId = null;
            this.sourceDeployment = null;
            this.decodedSourceDeployment = null;
        }
        this.spanId = spanId;
        this.traceFlags = traceFlags;
    }

    /** The star rights, read by {@code reader} on the first call only, also when concurrent checks ask at once. */
    public synchronized Set<ResourceAccessType> resolveStarRights(Supplier<Set<ResourceAccessType>> reader) {
        if (starRights == null) {
            starRights = reader.get();
        }
        return starRights;
    }

    /** Whether this call is the first to write the use of the star to the audit log. */
    public boolean claimStarUseLog() {
        return starUseLogged.compareAndSet(false, true);
    }

    private void initExtractedClaims(ExtractedClaims extractedClaims, Key originalKey) {
        this.extractedClaims = extractedClaims;
        if (extractedClaims != null) {
            this.userRoles = extractedClaims.userRoles();
            this.userHash = extractedClaims.userHash();
            this.userId = extractedClaims.userId();
            this.claimCostObject = extractedClaims.project();
            this.userDisplayName = extractedClaims.userDisplayName();
        } else {
            this.userRoles = Objects.requireNonNull(originalKey, "API key must be provided if user claims are missed")
                    .getMergedRoles();
            this.userDisplayName = originalKey.getProject();
        }
    }

    public Future<?> respond(HttpStatus status) {
        return respond(status, null);
    }

    @SneakyThrows
    public Future<?> respond(HttpStatus status, Object object) {
        return respond(status, Proxy.HEADER_CONTENT_TYPE_APPLICATION_JSON, object);
    }

    @SneakyThrows
    public Future<?> respond(HttpStatus status, String contentType, Object object) {
        String json = ProxyUtil.MAPPER.writeValueAsString(object);
        response.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
        return respond(status, json);
    }

    public Future<?> respond(HttpStatus status, String body) {
        return respond(status.getCode(), body == null ? null : Buffer.buffer(body));
    }

    public Future<?> respond(int status, Buffer body) {
        if (body == null) {
            body = Buffer.buffer();
        }

        // the one funnel every short and error response passes through, and the only place on those paths
        // that knows the status: the controllers finalize the request before it is set
        GenAiTraceAttributes.setFailureStatus(this, status);
        response.setStatusCode(status).end(body);

        if (status >= 500) {
            log.warn("Responding with error. Status: {}. Method: {}. Body: {}", status, request.method(), body);
        } else if (status < 200 || status >= 300) {
            log.debug("Responding with error. Status: {}. Method: {}. Body: {}", status, request.method(), body);
        }

        return Future.succeededFuture();
    }

    public Future<?> respond(Throwable error, String fallbackError) {
        return error instanceof HttpException exception
                ? respond(exception)
                : respond(HttpStatus.INTERNAL_SERVER_ERROR, fallbackError);
    }

    public Future<?> respond(HttpException exception) {
        response.headers().addAll(exception.getHeaders());
        return respond(exception.getStatus(), exception.getMessage());
    }

    public Config getConfig() {
        return proxy.getConfigStore().get();
    }

    public TracingSettings getTracingSettings() {
        // respond(...) enriches the span on the error path, and a context can reach it without a proxy -
        // an NPE from tracing there would turn an error response into a failure to respond at all
        return proxy == null ? null : proxy.getTracingSettings();
    }

    /**
     * Transition name of {@code getClaimCostObject()}, kept until its callers move to the cost object.
     */
    public String getUserProject() {
        return claimCostObject;
    }

    /**
     * The token's cost object claim, or the API key's project; never the default cost object. Kept during the
     * transition to the cost object for its callers that use the project as a client identifier.
     */
    public String getProject() {
        if (claimCostObject != null) {
            return claimCostObject;
        }
        return key == null ? null : key.getProject();
    }

    /**
     * The cost object the root caller's calls are charged to: the cost object the root request's budget headers named,
     * the token's claim, the API key's project, or {@code spendingLimits.defaultCostObject} of the current config.
     */
    public String getCostObject() {
        return resolveCostObject().id();
    }

    public CostObject.Source getCostObjectSource() {
        return resolveCostObject().source();
    }

    private CostObject resolveCostObject() {
        return CostObject.resolve(headerCostObject, claimCostObject, key, () -> getConfig().getSpendingLimits());
    }

    /**
     * Returns an identifier of the request initiator: the JWT user id when present,
     * otherwise the API key project name. Mirrors the fallback used by
     * {@link com.epam.aidial.core.server.util.BucketBuilder#buildInitiatorBucket(ProxyContext)}
     * so features that track per-principal state work for both auth types.
     */
    public String getInitiatorId() {
        return userId != null ? userId : getProject();
    }

    public boolean isSecuredApiKey() {
        return key != null && key.isSecured();
    }

    /**
     * The user's address from the identity provider's {@code userEmailPath}, or null for API key authentication.
     */
    public String getUserEmail() {
        return extractedClaims == null ? null : extractedClaims.userEmail();
    }

    /**
     * Sets the deployment the pass serves. Once the pass has served a deployment with {@code analyticsSecured}, it stays
     * secured when it switches to an interceptor or a router's candidate.
     */
    public void setDeployment(Deployment deployment) {
        this.deployment = deployment;
        markAnalyticsSecured(deployment);
    }

    /**
     * Makes the pass secured when {@code deployment} has {@code analyticsSecured}, before the pass serves it: an MCP pass
     * starts its span, which must carry the mark, before it sets its deployment, and a pass that fails between finding
     * its deployment and setting it writes an error row that must not keep the bodies.
     */
    public void markAnalyticsSecured(@Nullable Deployment deployment) {
        if (deployment != null && deployment.isAnalyticsSecured()) {
            servedAnalyticsSecured = true;
        }
    }

    /**
     * Records what a usage read found: whether a secured pass started at or below this pass's span.
     */
    public void addSecuredBelow(boolean securedBelow) {
        this.securedBelow |= securedBelow;
    }

    /**
     * Records what starting the span found: a secured pass started below this pass's caller before this pass.
     */
    public void markCallerSecuredBelow() {
        callerSecuredBelow = true;
    }

    /**
     * Whether this is a secured pass: it served a deployment with {@code analyticsSecured} in the config in force when
     * it ran, its incoming per-request key was minted at or below such a pass, or a secured pass started below its
     * caller before it.
     */
    public boolean isAnalyticsSecured() {
        return servedAnalyticsSecured || callerSecuredBelow || apiKeyData.isAnalyticsSecured();
    }

    /**
     * The whole claim payload as the identity provider returned it, or null for API key authentication.
     */
    public ObjectNode getUserClaims() {
        return extractedClaims == null ? null : extractedClaims.userClaims();
    }

    /**
     * How long the core worked on the request: from accepting it to having the full response body. Paths that never
     * produce a response body, e.g. a deployment without an endpoint, fall back to the current time. Both bounds are
     * wall-clock, so a backwards clock adjustment in between must not produce a negative duration.
     */
    public long calculateOperationDurationMs() {
        long end = responseBodyTimestamp == 0 ? System.currentTimeMillis() : responseBodyTimestamp;
        return Math.max(0, end - requestTimestamp);
    }

    public List<String> getExecutionPath() {
        return proxyApiKeyData == null ? null : proxyApiKeyData.getExecutionPath();
    }

    public boolean getBooleanRequestQueryParam(String name) {
        return Boolean.parseBoolean(request.getParam(name, "false"));
    }

    public List<String> getInterceptors() {
        return interceptors == null ? apiKeyData.getInterceptors() : interceptors;
    }

    public boolean hasNextInterceptor() {
        // initial call to the deployment or the interceptor calls another deployment
        // a name is url form for an application and plain config text for a model, so it is decoded the same
        // lenient way as the source deployment above - a model named "claude-opus-4-8[1m]" is not a valid URI
        String decodedName = UrlUtil.tryDecodePath(deployment.getName());
        // a router's candidate has its own list, resolved without the interceptors of the chain that called the router
        if (apiKeyData.getInterceptors() == null || decision != null || !decodedName.equals(getInitialDeployment())) {
            return !interceptors.isEmpty();
        } else { // make sure if a next interceptor is available from the list
            return apiKeyData.getInterceptorIndex() + 1 < apiKeyData.getInterceptors().size();
        }
    }

    /**
     * Whether the deployment this pass serves is the initial one of the key's interceptor chain, called on the interface
     * {@code type}. The chain target is stored decoded, matching {@link #hasNextInterceptor()}. The interface, not the list,
     * tells the chain: behind a router the key's list lacks the interceptors that ran in front of it.
     */
    public boolean isChainContinuation(InterfaceType type) {
        return isChainContinuation(deployment.getName(), type);
    }

    /** Whether the deployment {@code deploymentName} is the initial one of the key's interceptor chain, called on {@code type}. */
    public boolean isChainContinuation(String deploymentName, InterfaceType type) {
        return UrlUtil.tryDecodePath(deploymentName).equals(apiKeyData.getInitialDeployment())
                && type.getValue().equals(apiKeyData.getInitialDeploymentApi());
    }

    public String getInitialDeployment() {
        return initialDeployment == null ? apiKeyData.getInitialDeployment() : initialDeployment;
    }

    public ProxyContext putHeader(CharSequence name, String value) {
        response.putHeader(name, value);

        return this;
    }

    public ProxyContext exposeHeaders() {
        Set<String> headers = response.headers().names().stream()
                .filter(header -> {
                    String lowerCase = header.toLowerCase();
                    return !CORS_SAFE_LIST.contains(lowerCase)
                            // Exclude CORS headers
                            && !lowerCase.startsWith("access-control-");
                })
                .collect(Collectors.toUnmodifiableSet());
        if (!headers.isEmpty()) {
            response.putHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, String.join(", ", headers));
        }

        return this;
    }

    public String getRequestHeader(String name) {
        String value = request.getHeader(name);
        if (value != null) {
            return value;
        }
        return Optional.ofNullable(apiKeyData)
                .map(ApiKeyData::getHttpHeaders)
                .map(h -> h.get(name))
                .orElse(null);
    }

    /**
     * The budget that pays for this call: picked by the pre-call check and charged after the call.
     */
    @Nullable
    public BudgetPayer getBudgetPayer() {
        return budgetCheck == null ? null : budgetCheck.payer();
    }

    /**
     * Returns the data of the caller's per request key as the Redis master holds it, or null if there is nothing to
     * read: the caller has another kind of key, the key is gone, the master cannot be read, or the pass is served in
     * process and has the key from memory. The request is authenticated with a copy that may come from a replica.
     *
     * <p>
     *     The read is blocking, so on an event-loop thread the method reads nothing and returns null.
     * </p>
     */
    public ApiKeyData loadMasterApiKeyData() {
        if (apiKeyData.getPerRequestKey() == null || isChildPass() || Context.isOnEventLoopThread()) {
            return null;
        }
        ApiKeyData data = masterApiKeyData;
        if (data == null) {
            data = Objects.requireNonNullElse(proxy.getApiKeyStore().getPerRequestKeyDataOnMaster(apiKeyData.getPerRequestKey()), NO_MASTER_COPY);
            masterApiKeyData = data;
        }
        return data == NO_MASTER_COPY ? null : data;
    }

    /**
     * Returns a context of the same request with other key data. It answers access checks from that data alone and
     * never reads the key on the Redis master: the data is not the copy the request was authenticated with.
     */
    public ProxyContext copyWith(ApiKeyData newApiKeyData) {
        ProxyContext copy = new ProxyContext(proxy, request, newApiKeyData, extractedClaims, traceId, spanId, traceFlags);
        copy.masterApiKeyData = NO_MASTER_COPY;
        return copy;
    }

    public boolean isOriginalRequest() {
        return apiKeyData.getPerRequestKey() == null;
    }

    /**
     * Merges the streamed chat completions body at most once per request, from {@code responseBody} - the one
     * body there is. Both the analytics log and the GenAI trace attributes read it, and merging it twice
     * doubles a full-body scan and merge.
     */
    public String assembledChatCompletionsResponse() {
        if (assembledStreamingResponse == null && responseBody != null) {
            assembledStreamingResponse = AnalyticsLogContext.assembleStreamingChatCompletionsResponse(responseBody);
        }
        return assembledStreamingResponse;
    }

    /**
     * The body of the in-process call this pass serves, while the request's body is not set: the parse sites take it
     * in place of parsing, and the chain sets the body when it serialises the tree. Null once the body is set, and on
     * a pass that serves no call.
     */
    public ObjectNode getCallTree() {
        return requestBody == null ? callTree : null;
    }

    public void addHostDelegate(VertxHostDelegate hostDelegate) {
        if (hostDelegates == null) {
            hostDelegates = new ArrayList<>();
        }
        hostDelegates.add(hostDelegate);
    }

    /**
     * Ends the in-process calls of this pass's plugin, as the pass has ended.
     */
    public void closeHostDelegates() {
        if (hostDelegates != null) {
            hostDelegates.forEach(VertxHostDelegate::close);
            hostDelegates.clear();
        }
    }

    /**
     * Whether Core serves this pass in process, for an origin plugin's call or as the target pass of an alias call
     * ({@link #isAliasTargetPass}). Only the host creates the in-memory request, and only a create operation's call has a
     * body tree.
     */
    public boolean isChildPass() {
        return request instanceof EmbeddedServerRequest;
    }

    /**
     * Sets the body and, on the first call only, the time it was read: a re-parse of the saved bytes (a fallback to
     * a router's next candidate, a pre-flight skip) is not a second read.
     */
    public void setRequestBodyWithTimestamp(Buffer body) {
        requestBody = body;
        if (requestBodyTimestamp == 0) {
            requestBodyTimestamp = System.currentTimeMillis();
        }
    }
}
