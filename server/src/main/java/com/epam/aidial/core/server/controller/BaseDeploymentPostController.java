package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ErrorData;
import com.epam.aidial.core.server.data.FeaturesData;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.limiter.NoBudgetException;
import com.epam.aidial.core.server.limiter.RateLimitResult;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.pricing.CacheWriteSplit;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.proxy.embedded.VertxHostDelegate;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.token.ResponseEnding;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.TokenUsageParser;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.UpstreamExtraDataMerger;
import com.epam.aidial.core.server.util.UpstreamInterfaceUtil;
import com.epam.aidial.core.server.util.UsagePerModelInjector;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.util.UrlUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.buffer.ByteBufInputStream;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.RequestOptions;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;

import static com.epam.aidial.core.server.Proxy.HEADER_APPLICATION_ID;
import static com.epam.aidial.core.server.Proxy.HEADER_APPLICATION_PROPERTIES;

@Slf4j
public class BaseDeploymentPostController {
    private static final String NO_BUDGET_REFUSAL = "no_budget";
    private static final Set<Integer> DEFAULT_RETRIABLE_HTTP_CODES = Set.of(HttpStatus.TOO_MANY_REQUESTS.getCode(),
            HttpStatus.BAD_GATEWAY.getCode(), HttpStatus.GATEWAY_TIMEOUT.getCode(),
            HttpStatus.SERVICE_UNAVAILABLE.getCode());

    protected final Proxy proxy;
    protected final ProxyContext context;
    protected final RouterDecisionFlow decisions;
    /**
     * How to answer the limit refusal an alias's target pass gave while a router decision of this pass could still fall
     * back. An alias pass makes one attempt, so the next {@link #nextUpstream()} reads and clears it. The client gets it,
     * not the alias's own "no upstream left", only when no candidate is tried after the alias (none left, and the router
     * gives no new verdict); otherwise the last candidate's own answer wins, as with model candidates.
     */
    @Nullable
    private Supplier<Future<?>> refusalOfTarget;

    public BaseDeploymentPostController(Proxy proxy, ProxyContext context) {
        this.proxy = proxy;
        this.context = context;
        this.decisions = new RouterDecisionFlow(proxy, context);
    }

    protected BufferingReadStream createResponseStream(ProxyResponse proxyResponse,
                                                       Supplier<BufferingReadStream.BaseEventListener> listenerSupplier) {
        BufferingReadStream.BaseEventListener eventListener = null;
        if (isEventStreamResponse(proxyResponse)) {
            eventListener = listenerSupplier.get();
        }
        return new BufferingReadStream(proxyResponse, ProxyUtil.contentLength(proxyResponse, 1024), eventListener);
    }

    protected boolean isEventStreamResponse(ProxyResponse proxyResponse) {
        String contentType = proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE);
        return Strings.CI.contains(contentType, "text/event-stream") && context.isStreamingRequest();
    }

    protected Future<Void> collectResponseAttachments(Buffer responseBody, CollectResponseAttachmentsFn fn) {
        if (isEventStreamResponse(context.getProxyResponse())) {
            return Future.succeededFuture();
        }
        try (InputStream stream = new ByteBufInputStream(responseBody.getByteBuf())) {
            ObjectNode tree = (ObjectNode) ProxyUtil.MAPPER.readTree(stream);
            return fn.apply(tree).map(ignored -> null);
        } catch (Throwable e) {
            log.warn("Can't parse JSON response body. Error:", e);
            return Future.failedFuture(e);
        }
    }

    protected Future<?> respond(HttpStatus status, String errorMessage) {
        return respondWithErrorRow(() -> context.respond(status, errorMessage));
    }

    protected void respond(HttpException exception) {
        respondWithErrorRow(() -> context.respond(exception));
    }

    protected void respond(HttpStatus status) {
        respondWithErrorRow(() -> context.respond(status));
    }

    protected void respond(HttpStatus status, Object result) {
        respondWithErrorRow(() -> context.respond(status, result));
    }

    /** Answers the call that needs the user's consent first in the OpenAI shape; an expected refusal, logged without a stack. */
    protected void respondConsentRequired(String deploymentId, ResourceConsentRequiredException refusal) {
        respondConsentRequired(deploymentId, refusal, answer -> respond(answer));
    }

    /**
     * @param clientAnswer answers the call, the route's way
     */
    protected void respondConsentRequired(String deploymentId, ResourceConsentRequiredException refusal,
                                          Consumer<ResourceConsentRequiredException> clientAnswer) {
        clientAnswer.accept(refusal);
        refusal.logRefusal(deploymentId);
    }

    // the span ends after the error row has read the trace's record, which the root's endSpan deletes
    private Future<?> respondWithErrorRow(Supplier<Future<?>> respond) {
        Promise<Void> rowSaved = Promise.promise();
        finalizeRequest(rowSaved.future());
        Future<?> answered = respond.get();
        saveErrorResponse().onComplete(rowSaved);
        return answered;
    }

    /**
     * Saves the error row of an answer Core gave itself; call it right after {@code context.respond(...)}. A row that
     * keeps its bodies first reads whether a secured pass is below this one.
     */
    protected Future<Void> saveErrorResponse() {
        LogStore logStore = proxy.getLogStore();
        // the setting first: with it off, an error answer reads one boolean
        if (!logStore.isErrorRowsEnabled() || !isErrorRowAllowed()) {
            return Future.succeededFuture();
        }
        Future<Void> read = logStore.isErrorResponseWithBodies(context)
                ? proxy.getTokenStatsTracker().readSecuredBelow(context) : Future.succeededFuture();
        return read.map(ignore -> {
            logStore.saveErrorResponse(context);
            return null;
        });
    }

    /**
     * False for an interceptor call, an undecided decision-mode router, and a decided pass whose current candidate was not
     * resolved (router-deployment "Decision failures"): their specs say they write no error row.
     */
    protected boolean isErrorRowAllowed() {
        Deployment deployment = context.getDeployment();
        if (deployment instanceof Interceptor) {
            return false;
        }
        RouterDecision decision = context.getDecision();
        if (decision == null) {
            return !(deployment instanceof Router router && router.getMode() == Router.Mode.DECISION);
        }
        if (deployment == null) {
            return false;
        }
        // a candidate names a resource deployment by its decoded url, and the deployment's name is the encoded one
        String candidate = decision.current();
        return candidate.equals(deployment.getName()) || candidate.equals(UrlUtil.tryDecodePath(deployment.getName()));
    }

    /**
     * Answers the no-budget refusal once no decision is left. Inside Core it stays a 429, which an alias pass and a router
     * fall back on, and only the client's own request gets the route's answer. An alias's target pass marks its 429, so
     * that its alias pass answers its client as this pass would.
     *
     * @param clientAnswer answers the client's own request, the route's way
     */
    protected void respondNoBudget(NoBudgetException rejection, Consumer<NoBudgetException> clientAnswer) {
        if (context.isOriginalRequest()) {
            clientAnswer.accept(rejection);
        } else if (context.getApiKeyData().isMadeByAliasPass()) {
            Map<String, String> headers = new HashMap<>(rejection.getHeaders());
            headers.put(Proxy.HEADER_DIAL_REFUSAL, NO_BUDGET_REFUSAL);
            respond(new HttpException(rejection.getStatus(), rejection.getMessage(), headers));
        } else {
            respond(rejection);
        }
    }

    /**
     * An alias pass answering its client with the no-budget refusal its target pass marked.
     */
    protected boolean isNoBudgetOfTarget(ProxyResponse proxyResponse) {
        return context.getDeployment() instanceof AliasPass && context.isOriginalRequest()
                && proxyResponse.statusCode() == HttpStatus.TOO_MANY_REQUESTS.getCode()
                && NO_BUDGET_REFUSAL.equals(proxyResponse.headers().get(Proxy.HEADER_DIAL_REFUSAL));
    }

    /** Only Core's own refusal is marked, and it always has the DIAL error body. */
    protected static String readNoBudgetMessage(Buffer markedBody) {
        return JsonUtil.tryParse(markedBody.getBytes()).path("error").path("message").asText();
    }

    /**
     * The refusal mark goes only from an alias's target pass to its alias pass, so every other answer loses it, whoever
     * sent it.
     */
    protected void removeRefusalMark(MultiMap headers) {
        if (!(context.getDeployment() instanceof AliasPass) || !context.getApiKeyData().isMadeByAliasPass()) {
            headers.remove(Proxy.HEADER_DIAL_REFUSAL);
        }
    }

    /**
     * Publishes the upstream attempt count to the client as {@code X-UPSTREAM-ATTEMPTS}, and onto Core's own
     * span when span enrichment is on.
     */
    protected void putUpstreamAttempts(HttpServerResponse response, int attemptCount) {
        response.putHeader(Proxy.HEADER_UPSTREAM_ATTEMPTS, Integer.toString(attemptCount));
        GenAiTraceAttributes.setUpstreamAttempts(context, attemptCount);
    }

    /**
     * Sets the request's body once the chain has run: {@code request} serialised, when the chain changed it or the
     * pass has no body yet, as the pass of an in-process call has not. For an interface served by a plugin the tree stays on the
     * context too, and its plugin gets it as {@code bodyTree} instead of parsing the body again. An alias pass whose
     * target pass runs in process keeps the tree and does not serialize ({@link #isInProcessAliasHop}).
     */
    protected void setProcessedRequestBody(RequestObject request, boolean changed, KnownInterface type) throws JsonProcessingException {
        if (isInProcessAliasHop()) {
            // the target pass takes the tree, and the alias row has no bodies: no one reads serialized bytes. A pass
            // with none (itself served in process) gets an empty buffer for the Content-Length the send sets
            context.setRequestTree(request.getTree());
            if (context.getRequestBody() == null) {
                context.setRequestBody(Buffer.buffer());
            }
            return;
        }
        if (changed || context.getRequestBody() == null) {
            context.setRequestBody(Buffer.buffer(request.serialize()));
        }
        if (DeploymentEndpointUtil.resolvePlugin(context.getDeployment(), type, context.getConfig().getTranslators()) != null) {
            context.setRequestTree(request.getTree());
        }
    }

    protected void finalizeRequest() {
        finalizeRequest(Future.succeededFuture());
    }

    /**
     * @param rowSaved completes when the pass's error row is saved: the root's endSpan deletes the record it reads
     */
    private void finalizeRequest(Future<Void> rowSaved) {
        // every terminal path of all four LLM surfaces reaches here, including the respond(...) helpers above;
        // ResponseItemController, which is not one of them, closes its child passes in its own finalizeRequest
        context.closeHostDelegates();
        GenAiTraceAttributes.setLatencyAttributes(context);
        // the router row reads the span's stats, which a root's endSpan deletes
        decisions.writeRouterRow()
                .onFailure(error -> log.warn("Router row is not written", error))
                .onComplete(ignore -> rowSaved.onComplete(ignored -> proxy.getTokenStatsTracker().endSpan(context)
                        .onFailure(error -> log.error("Error occurred at completing span", error))));
        ApiKeyData proxyApiKeyData = context.getProxyApiKeyData();
        if (proxyApiKeyData != null) {
            proxy.getApiKeyStore().invalidatePerRequestApiKey(proxyApiKeyData)
                    .onSuccess(invalidated -> {
                        if (!invalidated) {
                            log.warn("Per request is not removed: {}", proxyApiKeyData.getPerRequestKey());
                        }
                    }).onFailure(error -> log.error("error occurred on invalidating per-request key", error));
        }
    }

    /**
     * Called when proxy failed to connect to the origin.
     */
    protected void handleProxyConnectionError(Throwable error) {
        String reason = context.getProxyResponse() != null ? "body" : "connect";
        if (decisions.retryWithNextCandidate(HttpStatus.BAD_GATEWAY.getCode(), reason, () -> handleProxyConnectionError(error))) {
            log.warn("Can't connect to origin, trying the next candidate. Deployment: {}. Address: {}. Error: {}",
                    context.getDeployment().getName(), context.getProxyRequestUri(), error.getMessage());
            return;
        }
        ErrorData response = new ErrorData();
        response.getError().setCode(String.valueOf(HttpStatus.BAD_GATEWAY));
        String errorMessage = "Failed to connect to upstream server";
        response.getError().setMessage(errorMessage);
        response.getError().setDisplayMessage(errorMessage);
        respond(HttpStatus.BAD_GATEWAY, response);
        log.warn("Can't connect to origin.  Deployment: {}. Address: {}. Error: {}",
                context.getDeployment().getName(),
                context.getProxyRequestUri(), error.getMessage());
    }

    protected void handleRequestBodyError(Throwable error) {
        respond(HttpStatus.UNPROCESSABLE_ENTITY, "Failed to receive body");
        log.warn("Failed to receive client body. Error: {}", error.getMessage());
    }

    /**
     * Called when proxy failed to send response to the client.
     */
    protected void handleResponseError(Throwable error, BufferingReadStream responseStream) {
        RouterDecision decision = context.getDecision();
        // the client is still there, so the upstream broke: fall back while the client saw nothing, else tell the router
        if (decision != null && !context.getResponse().closed()) {
            if (!context.getResponse().headWritten()) {
                if (decisions.retryWithNextCandidate(HttpStatus.BAD_GATEWAY.getCode(), "stream",
                        () -> respond(HttpStatus.BAD_GATEWAY, "The upstream answer broke"))) {
                    log.warn("Answer of {} broke before reaching the client, trying the next candidate: {}",
                            context.getDeployment().getName(), error.getMessage());
                    return;
                }
            } else if (!decision.isClosed()) {
                decisions.noticeRouter();
            }
        }
        boolean clientGone = context.getResponse().closed();
        context.getResponse().reset();     // drop connection, so that partial client response won't seem complete
        if (clientGone) {
            log.info("Can't send response to client. Deployment: {}. Error: {}", context.getDeployment().getName(), error.toString());
        } else {
            log.warn("Can't send response to client. Deployment: {}. Error:", context.getDeployment().getName(), error);
        }
        Deployment deployment = context.getDeployment();
        if (deployment instanceof Model) {
            // make sure we collect token usage in case if client accidentally closed the connection
            responseStream.endStreamFuture()
                    .recover(streamError -> {
                        context.getProxyRequest().reset(); // drop connection to stop origin response
                        // the span ends after the row has read the trace's record
                        return saveBrokenStreamRow().compose(ignore -> Future.failedFuture(streamError));
                    })
                    .compose(ignore -> {
                        Buffer responseBody = responseStream.getContent();
                        context.setResponseBody(responseBody);
                        context.setResponseBodyTimestamp(System.currentTimeMillis());
                        return collectTokenUsage(responseBody);
                    })
                    .onSuccess(ignored -> proxy.getLogStore().save(AnalyticsLogContext.from(context, null)))
                    .onComplete(ignored -> finalizeRequest());
        } else {
            // drop connection to stop application responding
            context.getProxyRequest().reset();
            saveBrokenStreamRow();
            // the pass keeps its key and span to their TTLs, but the router row is written
            decisions.writeRouterRow().onFailure(e -> log.warn("Router row is not written", e));
        }
    }

    // a recorded background job's terminal row is written by BackgroundJobService, once the job ends. The row keeps its
    // bodies, so it first reads whether a secured pass is below this one
    private Future<Void> saveBrokenStreamRow() {
        if (!proxy.getLogStore().isErrorRowsEnabled() || !isErrorRowAllowed() || context.isBackgroundJobRecorded()) {
            return Future.succeededFuture();
        }
        return proxy.getTokenStatsTracker().readSecuredBelow(context).map(ignore -> {
            proxy.getLogStore().saveErrorRow(context);
            return null;
        });
    }

    protected Future<Void> collectTokenUsage(Buffer responseBody) {
        return collectTokenUsage(responseBody, null);
    }

    /**
     * @param responseId DIAL's own response id when the caller knows it, null to publish none.
     */
    protected Future<Void> collectTokenUsage(Buffer responseBody, String responseId) {
        if (GenAiTraceAttributes.isEnabled(context)) {
            try {
                // interfaceType() reads the request path, which not every deployment kind reaching here has,
                // and this runs before the client response is completed - tracing must not fail the request
                GenAiTraceAttributes.setResponseAttributes(context, interfaceType(), responseId);
            } catch (Throwable e) {
                log.warn("Failed to set GenAI response trace attributes", e);
            }
        }
        if (context.getDeployment() instanceof Model model) {
            if (context.getResponse().getStatusCode() != HttpStatus.OK.getCode()) {
                return Future.succeededFuture();
            }
            TokenUsage tokenUsage = parseTokenUsage(responseBody);
            if (tokenUsage == null) {
                Pricing pricing = model.getPricing();
                if ((pricing == null || "token".equals(pricing.getUnit())) && log.isWarnEnabled()) {
                    Upstream currentUpstream = context.getUpstreamRoute().get();
                    log.warn("Can't find token usage. Deployment: {}. Endpoint: {}. Upstream: {}. Length: {}. Streaming: {}. Ending: {}. Upstream.extraData: {}",
                            context.getDeployment().getName(),
                            context.getProxyRequestUri(),
                            currentUpstream == null ? "N/A" : currentUpstream.getEndpoint(),
                            context.getResponseBody().length(),
                            context.isStreamingRequest(),
                            ResponseEnding.describe(context.getResponseBody(),
                                    context.getProxyResponse() != null && isEventStreamResponse(context.getProxyResponse())),
                            currentUpstream == null ? "N/A" : currentUpstream.getExtraData());
                }
                tokenUsage = new TokenUsage();
            }
            // a streamed answer's usage was accumulated live; a buffered one is parsed here only for a split, and pricing
            // then reads the same node instead of parsing the body again
            JsonNode usageNode = context.getPricingUsageNode();
            if (CacheWriteSplit.hasCacheWrites(tokenUsage)) {
                if (usageNode == null) {
                    usageNode = responseBody == null ? MissingNode.getInstance() : JsonUtil.tryParse(responseBody.getBytes());
                }
                tokenUsage.setCacheWriteTokensByTtl(CacheWriteSplit.forCall(interfaceType(), tokenUsage, usageNode));
            }
            context.setTokenUsage(tokenUsage);
            GenAiTraceAttributes.setUsageAttributes(context, tokenUsage);
            TokenUsage usage = context.getTokenUsage();
            return increaseLimits(usage, usageNode)
                    .transform(result -> {
                        if (result.failed()) {
                            log.warn("Failed to increase limit", result.cause());
                        }
                        String traceId = context.getTraceId();
                        String spanId = context.getSpanId();
                        if (traceId != null && spanId != null) {
                            return trackDeploymentStats(model.getName(), usage, false);
                        }
                        return Future.succeededFuture();
                    });
        }

        // Application/Assistant: any deployment may self-report usage in its own response body;
        // capture it alongside whatever its descendant Model spans already reported. An alias relays its target's
        // answer, whose usage the target pass has reported already, so the alias reports none of its own.
        TokenUsage ownUsage = context.getDeployment() instanceof AliasPass ? null : parseTokenUsage(responseBody);
        return trackDeploymentStats(context.getDeployment().getName(), ownUsage, true);
    }

    protected boolean isSubjectToLimits(Deployment deployment) {
        // a router has no limits of its own: the deployments it calls back through Core are checked and charged
        return !(deployment instanceof Router) && DeploymentEndpointUtil.resolveMode(deployment, interfaceType()).isSubjectToLimits();
    }

    /**
     * Checks the initiator's limits before the request is forwarded. A translated request is not one the
     * initiator is accountable for: the call the translator makes back to Core is, so a caller over quota
     * is rejected on that one rather than on this.
     */
    protected Future<RateLimitResult> checkLimits(Deployment deployment) {
        if (!isSubjectToLimits(deployment)) {
            return Future.succeededFuture(RateLimitResult.SUCCESS);
        }
        return proxy.getRateLimiter().limit(context, deployment);
    }

    /**
     * Charges the request's usage to the initiator's token and cost limits. Skipped on the same terms
     * {@link #checkLimits} is, so the two can never disagree about what a mode exempts.
     *
     * @param usageNode the usage pricing reads: accumulated from a stream, or the body already parsed; null to parse the body
     */
    private Future<Void> increaseLimits(TokenUsage usage, @Nullable JsonNode usageNode) {
        Deployment deployment = context.getDeployment();
        if (!isSubjectToLimits(deployment)) {
            return Future.succeededFuture();
        }
        return proxy.getRateLimiter().increase(
                deployment, BucketBuilder.buildInitiatorBucket(context), usage,
                context.getRequestBody(), context.getResponseBody(), interfaceType(), usageNode,
                context.getBudgetPayer()
        );
    }

    /**
     * Updates (or, if there's nothing new to report, just reads) the trace-wide token stats for the
     * current span, then applies the result to the context: {@link ProxyContext#getUsagePerModel()}
     * always, and - for non-Model deployments only, see {@code updateTokenUsage} - the log-facing
     * {@link ProxyContext#getTokenUsage()} too, so the analytics log stops conflating a deployment's
     * own usage with its subtree's aggregate (see GfLogStore).
     */
    private Future<Void> trackDeploymentStats(String deploymentName, TokenUsage ownUsage, boolean updateTokenUsage) {
        boolean hasOwnUsage = ownUsage != null && !ownUsage.isEmpty();

        Future<TokenStatsTracker.UsageStats> statsFuture;
        if (hasOwnUsage) {
            // a child can report after its root ended, e.g. when the client stops the root behind an interceptor
            statsFuture = proxy.getTokenStatsTracker().updateDeploymentStats(
                    context.getTraceId(), context.getSpanId(), deploymentName, ownUsage, !context.isOriginalRequest());
        } else {
            statsFuture = proxy.getTokenStatsTracker().getUsageStats(context);
        }

        return statsFuture.transform(result -> {
            if (result.failed()) {
                log.warn("Failed to track token usage", result.cause());
                return Future.succeededFuture();
            }
            TokenStatsTracker.UsageStats stats = result.result();
            context.setUsagePerModel(stats.usagePerModel());
            context.addSecuredBelow(stats.securedBelow());
            if (context.getDecision() != null) {
                context.setSpanUsageStats(stats);
            }
            if (updateTokenUsage) {
                TokenUsage forLog = hasOwnUsage ? ownUsage : new TokenUsage();
                if (stats.total() != null) {
                    forLog.setAggCost(stats.total().getAggCost());
                }
                context.setTokenUsage(forLog);
                GenAiTraceAttributes.setUsageAttributes(context, forLog);
            }
            return recordAggregatedCosts(stats.aggregatedCosts());
        });
    }

    /**
     * Persists each ancestor's aggregated-cost increment collected by this report - deployment-kind-agnostic,
     * on its own ledger apart from the caller's global spend and from any deployment's own direct-cost record.
     * Never fails the request: a write failure here is logged and swallowed, same as {@link #increaseLimits}.
     */
    private Future<Void> recordAggregatedCosts(List<TokenStatsTracker.AggregatedCost> aggregatedCosts) {
        if (aggregatedCosts.isEmpty()) {
            return Future.succeededFuture();
        }
        String bucket = BucketBuilder.buildInitiatorBucket(context);
        List<Future<Void>> futures = new ArrayList<>(aggregatedCosts.size());
        for (TokenStatsTracker.AggregatedCost cost : aggregatedCosts) {
            futures.add(proxy.getRateLimiter().recordAggregatedCost(cost.deploymentName(), bucket, cost.cost()));
        }
        return Future.all(futures).<Void>transform(result -> {
            if (result.failed()) {
                log.warn("Failed to record aggregated cost", result.cause());
            }
            return Future.succeededFuture();
        });
    }

    /**
     * Parses token usage from the fully buffered response body. Overridable so provider-specific
     * controllers can supply their own accounting (e.g. the Anthropic Messages API).
     */
    protected TokenUsage parseTokenUsage(Buffer responseBody) {
        return TokenUsageParser.parse(responseBody);
    }

    /**
     * Which upstream interface shape this controller's response is in, for pricing decision-tree
     * evaluation. Overridable so provider-specific controllers (Anthropic Messages, OpenAI Responses)
     * can report their own shape; the default covers the OpenAI Chat Completions path. A controller
     * that serves more than one shape from the same class (e.g. {@code DeploymentPostController}
     * also handling {@code /embeddings}) must override this to report the actual per-request shape -
     * otherwise a non-chat-completions response silently gets evaluated against the wrong alias table.
     */
    protected KnownInterface interfaceType() {
        return InterfaceType.OPENAI_CHAT_COMPLETIONS;
    }

    /**
     * Rewrites {@code body}'s {@code statistics.usage_per_model} to Core's own value, or strips it
     * entirely when Core has nothing to report - a deployment's own response is never trusted to
     * carry this field through untouched, the same guarantee {@code StripUsagePerModelFn} gives the
     * streaming path (see DeploymentPostController). Returns {@code body} unchanged only on a parse
     * surprise - injection is best-effort, never a reason to corrupt or drop a response.
     */
    protected Buffer maybeInjectUsagePerModel(Buffer body) {
        JsonNode tree = JsonUtil.tryParse(body.getBytes());
        if (!tree.isObject() || !(tree instanceof ObjectNode object)) {
            return body;
        }
        if (context.getDecision() != null) {
            RouterModelFn.rewrite(object, context.getDecision().getAnswerName());
        }
        List<UsagePerModel> usagePerModel = context.getUsagePerModel();
        if (usagePerModel == null || usagePerModel.isEmpty()) {
            UsagePerModelInjector.strip(object);
        } else {
            UsagePerModelInjector.inject(object, usagePerModel);
        }
        return Buffer.buffer(ProxyUtil.convertToString(object));
    }

    /**
     * Low-level: build and issue the proxy request to an already-resolved absolute URI: a call to {@code plugin} when an
     * interface names one, an HTTP request otherwise.
     */
    protected Future<ProxyRequest> createProxyRequest(String absoluteUri, @Nullable String plugin) {
        HttpServerRequest request = context.getRequest();
        context.setProxyRequestUri(absoluteUri);
        if (plugin != null) {
            return proxy.getProxyClient().embedded(context, request.method(), absoluteUri, plugin);
        }
        RequestOptions options = new RequestOptions()
                .setAbsoluteURI(absoluteUri)
                .setMethod(request.method())
                .setTraceOperation(context.getTraceOperation())
                .setConnectTimeout(proxy.getClientOptions().getConnectTimeout())
                .setIdleTimeout(proxy.getClientOptions().getIdleTimeout());

        return proxy.getProxyClient().http(options);
    }

    protected Future<ProxyRequest> createProxyRequest(KnownInterface type) {
        HttpServerRequest request = context.getRequest();
        Deployment deployment = context.getDeployment();
        String uri = DeploymentEndpointUtil.resolveRequestUri(deployment, type, context.getConfig().getTranslators(),
                request.path(), request.query());
        if (isInProcessAliasHop()) {
            context.setProxyRequestUri(uri);
            // the base the uri was resolved on: the alias pass's interface base url, Core's own address
            String baseUrl = DeploymentEndpointUtil.resolveServingEndpoint(deployment, type, context.getConfig().getTranslators());
            return proxy.getProxyClient().aliasTarget(context, request.method(), baseUrl, uri);
        }
        return createProxyRequest(uri, DeploymentEndpointUtil.resolvePlugin(deployment, type, context.getConfig().getTranslators()));
    }

    /**
     * Whether the alias pass's request to its target is served in process; otherwise it goes over HTTP to Core's own
     * address. In process when the deployment is an alias pass, the pass is not a background job, and the request's
     * path is a create operation's, whose pass takes the body as a tree (Messages {@code count_tokens} is not). The
     * request's path classifies as the target's does: an override path keeps the action, and {@code count_tokens} stays
     * {@code count_tokens}. The send and the body follow this one check: an HTTP send of bytes the alias pass did not
     * serialize from the tree would name the alias in {@code model} and reach the alias again.
     */
    private boolean isInProcessAliasHop() {
        return context.getDeployment() instanceof AliasPass && !context.isBackgroundJob()
                && VertxHostDelegate.takesBodyTree(context.getRequest().path());
    }

    protected Future<ProxyResponse> sendProxyRequest(ProxyRequest proxyRequest, InterfaceType type) {
        return sendProxyRequest(proxyRequest, type, type.getApiPath());
    }

    /**
     * Sends the request to the origin. {@code apiPath} completes an upstream's {@code baseUrl} into the
     * {@code X-UPSTREAM-ENDPOINT} of the request, see {@link UpstreamInterfaceUtil#resolveEndpoint(Upstream, KnownInterface, String)}.
     */
    protected Future<ProxyResponse> sendProxyRequest(ProxyRequest proxyRequest, KnownInterface type, String apiPath) {
        log.info("Connected to origin. Deployment: {}. Address: {}",
                context.getDeployment().getName(),
                proxyRequest.remoteAddress());

        MultiMap excludeHeaders = MultiMap.caseInsensitiveMultiMap();
        if (!context.getDeployment().isForwardAuthToken()) {
            excludeHeaders.add(HttpHeaders.AUTHORIZATION, "whatever");
        }
        excludeHeaders.add(HEADER_APPLICATION_PROPERTIES, "whatever");
        excludeHeaders.add(HEADER_APPLICATION_ID, "whatever");

        ProxyUtil.copyHeaders(context.getRequest().headers(), proxyRequest.headers(), excludeHeaders);
        ProxyUtil.setOverrideNameHeader(proxyRequest.headers(), context.getDeployment());

        proxyRequest.headers().add(Proxy.HEADER_API_KEY, context.getProxyApiKeyData().getPerRequestKey());

        proxyRequest.putHeader(Proxy.HEADER_DEPLOYMENT_FEATURES,
                ProxyUtil.convertToString(FeaturesData.createDeploymentFeatures(context.getDeployment(), type)));

        if (context.getDeployment() instanceof Model model && !model.getUpstreams().isEmpty()) {
            Upstream upstream = Objects.requireNonNull(context.getUpstreamRoute().get());
            proxyRequest.putHeader(Proxy.HEADER_UPSTREAM_ENDPOINT, UpstreamInterfaceUtil.resolveEndpoint(upstream, type, apiPath))
                    .putHeader(Proxy.HEADER_UPSTREAM_KEY, UpstreamInterfaceUtil.resolveKey(upstream, type))
                    .putHeader(Proxy.HEADER_UPSTREAM_EXTRA_DATA, UpstreamExtraDataMerger.merge(upstream, type))
                    .putHeader(Proxy.HEADER_CACHE_BREAKPOINT_PATH, context.getUpstreamRoute().getBreakpointPath())
                    .putHeader(Proxy.HEADER_CACHE_EXTRA_METADATA, context.getUpstreamRoute().getExtraMetadata());
        }

        if (context.getDeployment() instanceof Application application && application.hasApplicationTypeSchemaId()) {
            proxyRequest.putHeader(HEADER_APPLICATION_ID, context.getDeployment().getName());

            proxy.getApplicationSchemaService().consumeMetadataProperties(application, (properties, appendApplicationPropertiesHeader) -> {
                if (appendApplicationPropertiesHeader) {
                    String propsString = ProxyUtil.MAPPER.writeValueAsString(properties);
                    proxyRequest.putHeader(HEADER_APPLICATION_PROPERTIES, propsString);
                }
            });
        }

        if (context.getDeployment() instanceof Router) {
            // a translator calls Core back on the router's own interface, and that pass carries the properties
            if (context.getRouterPropertiesHeader() != null
                    && DeploymentEndpointUtil.resolveMode(context.getDeployment(), type) != InterfaceMode.TRANSLATOR) {
                proxyRequest.putHeader(HEADER_APPLICATION_PROPERTIES, context.getRouterPropertiesHeader());
            }
        }

        proxyRequest.putHeader(Proxy.HEADER_DEPLOYMENT_ID, context.getDeployment().getName());

        enrichProxyRequestHeaders(proxyRequest);

        proxyRequest.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(context.getRequestBody().length()));

        return proxyRequest.send(context.getRequestBody());
    }

    /**
     * Hook for route-specific headers. Invoked after the client headers have been copied, so anything set
     * here replaces the value a client may have sent under the same name.
     */
    protected void enrichProxyRequestHeaders(ProxyRequest proxyRequest) {
        // no additional headers by default
    }

    protected boolean isRetriableError(int statusCode) {
        if (context.getDeployment() instanceof AliasPass && !decisions.hasFallback()) {
            // the target pass has already retried its own upstreams; the alias relays its answer, unless a decision
            // has a candidate left to fall back to
            return false;
        }
        return DEFAULT_RETRIABLE_HTTP_CODES.contains(statusCode)
                || context.getConfig().getRetriableErrorCodes().contains(statusCode);
    }

    protected boolean nextUpstream() {
        UpstreamRoute route = context.getUpstreamRoute();
        try {
            route.next();
            return true;
        } catch (HttpException e) {
            log.warn("No route. Deployment: {}", context.getDeployment().getName());
            Supplier<Future<?>> refusal = refusalOfTarget;
            refusalOfTarget = null;
            Runnable answer = refusal == null ? () -> respond(e) : () -> respondWithErrorRow(refusal);
            if (!decisions.retryWithNextCandidate(e.getStatus().getCode(), "upstream", answer)) {
                answer.run();
            }
        }

        return false;
    }

    /**
     * Drops a retriable answer before the next upstream is tried. An alias's target pass has retried its own upstreams,
     * so its 429 is a refusal on a limit: it is read and kept, and the client gets it if the alias is the last candidate
     * tried (spend-limit-reporting "No limit check on an alias pass").
     */
    protected Future<Void> dropRetriableAnswer(ProxyResponse proxyResponse) {
        context.getUpstreamRoute().fail(proxyResponse);
        if (!(context.getDeployment() instanceof AliasPass) || proxyResponse.statusCode() != HttpStatus.TOO_MANY_REQUESTS.getCode()) {
            proxyResponse.discard();
            return Future.succeededFuture();
        }
        return proxyResponse.body().transform(result -> {
            if (result.succeeded()) {
                refusalOfTarget = answerOfTarget(proxyResponse, result.result());
            } else {
                log.warn("Failed to read the refusal of the target of alias {}", context.getDeployment().getName(), result.cause());
            }
            return Future.succeededFuture();
        });
    }

    private Supplier<Future<?>> answerOfTarget(ProxyResponse target, Buffer body) {
        Supplier<Future<?>> noBudget = isNoBudgetOfTarget(target) ? noBudgetAnswer(readNoBudgetMessage(body)) : null;
        if (noBudget != null) {
            return noBudget;
        }
        return () -> {
            HttpServerResponse response = context.getResponse();
            ProxyUtil.copyResponse(response, target);
            removeRefusalMark(response.headers());
            return context.respond(target.statusCode(), body);
        };
    }

    /**
     * The client's answer to a no-budget refusal that the target pass marked, the route's way; null for a route that
     * relays the refusal as it is.
     */
    @Nullable
    protected Supplier<Future<?>> noBudgetAnswer(String message) {
        return null;
    }

    /**
     * The deployment's interceptors for this pass, called on {@code hop}. In the pass an interceptor chain hands to a
     * router, the chosen deployment skips the interceptors that chain already ran, as a direct call runs them once. In
     * the pass a chain of this hop hands to the deployment it is in front of, the chain's own list, which the parent
     * deployment of the pass's row is read past: behind a router it lacks the interceptors that ran before the decision.
     */
    protected List<String> resolveInterceptors(Deployment deployment, KnownInterface hop) {
        ApiKeyData key = context.getApiKeyData();
        if (context.getDecision() == null && key.isInterceptor() && hop.getValue().equals(key.getInitialDeploymentApi())
                && UrlUtil.tryDecodePath(deployment.getName()).equals(context.getInitialDeployment())) {
            return key.getInterceptors();
        }
        List<String> interceptors = proxy.getDeploymentService().getInterceptors(context, deployment, hop);
        if (context.getDecision() != null && key.isInterceptor()) {
            List<String> ran = key.getInterceptors();
            return interceptors.stream().filter(interceptor -> !ran.contains(interceptor)).toList();
        }
        return interceptors;
    }
}
