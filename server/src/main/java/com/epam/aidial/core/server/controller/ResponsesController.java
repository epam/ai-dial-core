package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.openapi.annotations.ApiHeader;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiOperations;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ErrorData;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.BuildUpstreamCacheFn;
import com.epam.aidial.core.server.function.CollectDeploymentsFn;
import com.epam.aidial.core.server.function.CollectRequestApplicationFilesFn;
import com.epam.aidial.core.server.function.CollectRequestStandardAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponsesApiOutputAttachmentsFn;
import com.epam.aidial.core.server.function.EncryptedContentWrapFn;
import com.epam.aidial.core.server.function.ExtractTerminalResponseFn;
import com.epam.aidial.core.server.function.ResolveResourceDependenciesFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.SaveResponseMetadataFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.enhancement.EnhanceDeploymentRequestFn;
import com.epam.aidial.core.server.function.enhancement.ResolveEncryptedContentAffinityFn;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.function.request.ResponsesApiRequest;
import com.epam.aidial.core.server.limiter.NoBudgetException;
import com.epam.aidial.core.server.limiter.RateLimitResult;
import com.epam.aidial.core.server.limiter.SpendCap;
import com.epam.aidial.core.server.limiter.SpendCaps;
import com.epam.aidial.core.server.limiter.budget.BudgetHeaders;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.annotation.Nullable;

import static com.epam.aidial.core.server.Proxy.HEADER_CACHE_POLICY;

@Slf4j
public class ResponsesController extends BaseDeploymentPostController {

    private static final String TEXT_PLAIN = "text/plain; charset=utf-8";
    private static final String X_SHOULD_RETRY = "x-should-retry";

    /**
     * A reached spend cap answers in the shape Codex CLI reads; every other outcome keeps the DIAL answer.
     */
    private static final SpendCapCheck.Answers CODEX_ANSWERS = new SpendCapCheck.Answers() {
        @Override
        public HttpException spendCapReached(SpendCap cap, @Nullable String displayMessage, long nowMillis) {
            return CodexLimitResponses.spendCapReached(cap, displayMessage, nowMillis);
        }

        @Override
        public HttpException spendUnavailable() {
            return CodexLimitResponses.spendUnavailable();
        }

        @Override
        public Throwable limitCheckFailed(Throwable error) {
            return error;
        }

        @Override
        public void rejectOtherLimit(RateLimitResult result) {
            result.throwIfError();
        }
    };

    private final List<BaseRequestFunction<RequestObject>> enhancementFunctions;

    /**
     * The caller's caps as read by {@link #verifyLimit()}; null when no caps were read.
     */
    @Nullable
    private SpendCaps spendCaps;

    public ResponsesController(Proxy proxy, ProxyContext context) {
        super(proxy, context);
        this.enhancementFunctions = List.of(
                new CollectRequestStandardAttachmentsFn(proxy, context),
                new ApplyDefaultDeploymentSettingsFn(proxy, context, InterfaceType.OPENAI_RESPONSES),
                new EnhanceDeploymentRequestFn(proxy, context),
                new CollectRequestApplicationFilesFn(proxy, context),
                new ResolveEncryptedContentAffinityFn(proxy, context),
                new BuildUpstreamCacheFn(proxy, context, InterfaceType.OPENAI_RESPONSES),
                new CollectDeploymentsFn(proxy, context),
                new ResolveResourceDependenciesFn<>(proxy, context, InterfaceType.OPENAI_RESPONSES));
    }

    @Override
    protected InterfaceType interfaceType() {
        return InterfaceType.OPENAI_RESPONSES;
    }

    @ApiOperations({
            @ApiOperation(
                    method = "POST",
                    path = "/openai/v1/responses",
                    operationId = "createResponse",
                    requestBody = @ApiSchema(implementation = ResponsesApiRequest.class),
                    tags = {"LLM"},
                    parameters = {
                            @ApiParameter(name = "Content-Type", in = ParameterIn.HEADER, required = true,
                                    description = "Must be application/json"),
                            @ApiParameter(name = HEADER_CACHE_POLICY, in = ParameterIn.HEADER,
                                    description = OpenApiDescriptions.CACHE_POLICY,
                                    allowableValues = {"availability-priority", "cache-priority"})
                    }),
            @ApiOperation(
                    method = "POST",
                    path = "/openai/responses",
                    operationId = "createResponseUnversioned",
                    requestBody = @ApiSchema(implementation = ResponsesApiRequest.class),
                    tags = {"LLM"},
                    parameters = {
                            @ApiParameter(name = "Content-Type", in = ParameterIn.HEADER, required = true,
                                    description = "Must be application/json"),
                            @ApiParameter(name = HEADER_CACHE_POLICY, in = ParameterIn.HEADER,
                                    description = OpenApiDescriptions.CACHE_POLICY,
                                    allowableValues = {"availability-priority", "cache-priority"})
                    })
    })
    @ApiResponse(code = 200, description = "Success. Response IDs use dialenc_<base64url JSON without padding>, where d is the serving "
            + "deployment, o is the original response ID, and optional u is the configured model upstream ID. Applications and models "
            + "without configured upstreams omit u. For store=true, caller metadata is captured before interceptors and saved once "
            + "when the serving deployment generates the encoded ID. Follow-up operations check this metadata before invoking interceptors.",
            headers = {
                    @ApiHeader(name = "x-codex-primary-used-percent",
                            description = "Spent share of the caller's reported DIAL day/week/month spend cap before this request, "
                                    + "a whole percent rounded down. Sent only when the caller has such a cost limit, or with enforced "
                                    + "budgets exactly one budget in their cost object; "
                                    + "the upstream's own `x-codex-*` headers are removed"),
                    @ApiHeader(name = "x-codex-primary-window-minutes", description = "`1440`, `10080` or `43200`: the reported cap's day, week or month"),
                    @ApiHeader(name = "x-codex-primary-reset-at", description = "When the reported cap resets, Unix seconds"),
                    @ApiHeader(name = "x-codex-secondary-used-percent",
                            description = "Same as `x-codex-primary-used-percent` for the fullest of the other capped windows; absent when there is none"),
                    @ApiHeader(name = "x-codex-secondary-window-minutes", description = "Window of the secondary cap, as `x-codex-primary-window-minutes`"),
                    @ApiHeader(name = "x-codex-secondary-reset-at", description = "When the secondary cap resets, Unix seconds")
            })
    @ApiResponse(code = 400, description = "Bad request. With enforced budgets, no budget for the model gives the client's "
            + "own request, directly or through an alias (not a background one), a `text/plain` message naming the model "
            + "and the cost object, with `x-should-retry: false` and no `retry-after`; with an "
            + "interceptor in front of the model, global interceptors included, the client gets what the interceptor answers",
            body = @ApiSchema(implementation = String.class), contentTypes = {"text/plain"},
            headers = @ApiHeader(name = "x-should-retry", description = "`false` on the no-budget refusal"))
    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_REQUIRED)
    @ApiResponse(code = 404)
    @ApiResponse(code = 415)
    @ApiResponse(code = 429, description = "DIAL limit reached. A reached day/week/month spend cap, or with enforced budgets "
            + "used-up budgets for the model, gives an error of type "
            + "`usage_limit_reached` with `resets_at` (Unix seconds) and `limit_window_minutes`, `retry-after` and the "
            + "`x-codex-primary-*` headers at 100; an unreadable spend counter of a caller with a cost limit gives an error "
            + "without `retry-after`; a token, request or per-minute cost limit gives an error with `retry-after`; "
            + "with enforced budgets, no budget for the model gives a call made with a per-request key an error naming the "
            + "model and the cost object, with `error.code` `no_budget`, `x-should-retry: false` and no `retry-after`; "
            + "a used-up budget without a cap to report gives an error with `error.code` `budget_exhausted` and `retry-after`",
            body = @ApiSchema(implementation = ErrorData.class))
    @ApiResponse(code = 500)
    @ApiResponse(code = 502, description = "Bad Gateway - failed to connect to upstream server", body = @ApiSchema(implementation = ErrorData.class))
    @ApiResponse(code = 503)
    public Future<?> handle() {
        String contentType = context.getRequest().getHeader(HttpHeaders.CONTENT_TYPE);
        if (!Strings.CI.contains(contentType, Proxy.HEADER_CONTENT_TYPE_APPLICATION_JSON)) {
            return respond(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Only application/json is supported");
        }
        context.getRequest().body()
                .map(this::parseBody)
                .compose(this::dispatch)
                .onFailure(this::handleRequestBodyError);
        return Future.succeededFuture();
    }

    private Future<Void> dispatch(ResponsesApiRequest request) {
        context.setStoreResponse(request.isStore());
        context.setBackgroundJob(request.isBackground());
        ApiKeyData apiKeyData = context.getApiKeyData();
        String deploymentName;
        if (apiKeyData.isInterceptor()) {
            context.setInitialDeployment(apiKeyData.getInitialDeployment());
            context.setInterceptors(apiKeyData.getInterceptors());
            int nextIndex = apiKeyData.getInterceptorIndex() + 1;
            if (nextIndex < apiKeyData.getInterceptors().size()) {
                return handleInterceptor(nextIndex);
            }
            deploymentName = apiKeyData.getInitialDeployment();
        } else {
            deploymentName = request.getModel();
        }
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(deploymentName)))
                .compose(ignore -> {
                    if (context.hasNextInterceptor()) {
                        context.setInitialDeployment(context.getDeployment().getName());
                        return handleInterceptor(0);
                    }
                    return decisions.decideIfRouter(InterfaceType.OPENAI_RESPONSES, Future.succeededFuture(context.getOriginalRequestBody()),
                                    request.getTree(), this::reenterWithCandidate)
                            .compose(decided -> decided ? serveCandidate(request) : proceedToDeployment(request, deploymentName));
                })
                .otherwise(error -> handleRequestError(deploymentName, error));
    }

    /**
     * Serves the decision's current candidate as if the client had called it: its resolve, its interceptors and
     * its limits, with the body {@code model} set to its name so the chain applies its override name.
     */
    private Future<Void> serveCandidate(ResponsesApiRequest request) {
        String candidate = context.getDecision().current();
        decisions.grantCurrentCandidate();
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(candidate)))
                .compose(ignore -> {
                    request.setModel(candidate);
                    if (context.hasNextInterceptor()) {
                        decisions.handOffToInterceptors(request, candidate);
                        return handleInterceptor(0);
                    }
                    return proceedToDeployment(request, candidate);
                })
                .otherwise(error -> handleRequestError(candidate, error));
    }

    private void reenterWithCandidate() {
        // the chain of the failed candidate rewrote the parsed request, so the fallback starts from the client's bytes,
        // or, in an in-process call without them, from a copy of the call's tree taken before the first candidate
        serveCandidate(parseBody(context.getOriginalRequestBody()));
    }

    private Future<Void> proceedToDeployment(ResponsesApiRequest request, String deploymentName) {
        return verifyLimit()
                .compose(ignore -> {
                    if (context.getDecision() != null) {
                        context.getDecision().setResolving(false);
                    }
                    // set before startSpan: a trace rooted in a background job gets the longer usage record TTL
                    context.setBackgroundJob(request.isBackground());
                    return proxy.getTokenStatsTracker().startSpan(context);
                })
                .compose(ignored -> proxy.getTaskExecutor().submit(() -> handleRequestBody(request)))
                .otherwise(error -> handleRequestError(deploymentName, error));
    }

    private Future<Void> handleInterceptor(int interceptorIndex) {
        return new ResponsesInterceptorController(proxy, context, interceptorIndex).handle().mapEmpty();
    }

    private Void setupDeployment(String model) {
        BudgetHeaders.verifyRootCall(context);
        Deployment deployment = proxy.getDeploymentService().findCallableDeployment(context, model);
        // secured from here on: an error row written before setDeployment must not keep the bodies either
        context.markAnalyticsSecured(deployment);
        proxy.getConsentService().verifyUserConsent(context, deployment, InterfaceType.OPENAI_RESPONSES);

        Features features = deployment.resolveFeatures(InterfaceType.OPENAI_RESPONSES);
        boolean isPerRequestKey = !context.isOriginalRequest();
        if (features != null && Boolean.FALSE.equals(features.getAccessibleByPerRequestKey()) && isPerRequestKey
                && !DeploymentService.isGranted(context, deployment)) {
            throw new PermissionDeniedException(String.format("Deployment %s is not accessible by %s", model, context.getApiKeyData().getSourceDeployment()));
        }

        if (deployment instanceof Application application) {
            deployment = proxy.getApplicationSchemaService().modifyEndpointsForCustomApplication(application);
        }

        if (DeploymentEndpointUtil.resolveServingEndpoint(deployment, InterfaceType.OPENAI_RESPONSES,
                context.getConfig().getTranslators()) == null) {
            throw new HttpException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "OpenAI responses not supported for this deployment type"
            );
        }

        context.setTraceOperation("Send request to %s deployment".formatted(deployment.getName()));
        context.setDeployment(deployment);
        List<String> interceptors = resolveInterceptors(deployment, InterfaceType.OPENAI_RESPONSES);
        context.setInterceptors(interceptors);

        return null;
    }

    private Future<Void> verifyLimit() {
        return SpendCapCheck.verify(proxy, context, isSubjectToLimits(context.getDeployment()), CODEX_ANSWERS)
                .map(caps -> {
                    spendCaps = caps;
                    return null;
                });
    }

    /**
     * Must run before the first body write. Spend headers go on a 200 only and carry the state read before the request.
     * An alias pass leaves the headers its target pass wrote.
     */
    private void putLimitHeaders(HttpServerResponse response, ProxyResponse proxyResponse) {
        removeRefusalMark(response.headers());
        if (context.getDeployment() instanceof AliasPass) {
            return;
        }
        CodexLimitResponses.stripUpstreamCodexHeaders(response.headers());
        if (proxyResponse.statusCode() == 200 && spendCaps != null) {
            CodexLimitResponses.putSpendHeaders(response.headers(), spendCaps);
        }
    }

    private ResponsesApiRequest parseBody(Buffer body) {
        log.info("Received body from client. Length: {}", body.length());
        try {
            context.setOriginalRequestBody(body);
            ObjectNode tree = ProxyUtil.parseRequestBody(context, body);
            if (tree.has("previous_response_id")) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "previous_response_id is not supported");
            }
            if (tree.has("conversation")) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "conversation is not supported");
            }
            GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_RESPONSES, tree);
            return new ResponsesApiRequest(tree);
        } catch (IOException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private Void handleRequestError(String deploymentId, Throwable error) {
        error = decisions.nextCandidateOrError(error, e -> handleRequestError(deploymentId, e));
        if (error == null) {
            return null;
        }
        if (error instanceof PermissionDeniedException) {
            respond(HttpStatus.FORBIDDEN, error.getMessage());
            log.warn("Forbidden deployment {}", deploymentId);
        } else if (error instanceof ResourceNotFoundException) {
            respond(HttpStatus.NOT_FOUND, error.getMessage());
            log.info("Deployment not found {}", deploymentId);
        } else if (error instanceof NoBudgetException noBudget) {
            respondNoBudget(noBudget, rejection -> respond(buildNoBudgetTextAnswer(rejection)));
            log.info("Deployment error {}: no budget", deploymentId);
        } else if (error instanceof ResourceConsentRequiredException refusal) {
            respondConsentRequired(deploymentId, refusal);
        } else if (error instanceof HttpException httpException) {
            respond(httpException);
            if (httpException.getStatus().is4xx()) {
                log.info("Deployment error {}. Status: {}", deploymentId, httpException.getStatus().getCode());
            } else {
                log.warn("Deployment error {}", deploymentId, error);
            }
        } else {
            respond(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to process deployment: " + deploymentId);
            log.error("Failed to handle deployment {}", deploymentId, error);
        }

        return null;
    }

    /**
     * Codex CLI shows the message of a 400 but hides that of a 429, so the client's own request gets the refusal as a
     * 400 with the message as text.
     */
    private static HttpException buildNoBudgetTextAnswer(NoBudgetException rejection) {
        Map<String, String> headers = new HashMap<>(rejection.getHeaders());
        headers.put(HttpHeaders.CONTENT_TYPE.toString(), TEXT_PLAIN);
        return new HttpException(HttpStatus.BAD_REQUEST, rejection.getReason(), headers);
    }

    @Override
    protected Supplier<Future<?>> noBudgetAnswer(String message) {
        return () -> context.respond(new HttpException(HttpStatus.BAD_REQUEST, message,
                Map.of(HttpHeaders.CONTENT_TYPE.toString(), TEXT_PLAIN, X_SHOULD_RETRY, "false")));
    }

    /**
     * Answers the client as a direct call of the target does: the 429's message as a 400 with text, and none of the
     * target pass's other headers.
     */
    private Future<Void> answerNoBudgetOfTarget(Buffer body) {
        Buffer text = Buffer.buffer(readNoBudgetMessage(body));
        context.setResponseBody(text);
        context.setResponseBodyTimestamp(System.currentTimeMillis());
        HttpServerResponse response = context.getResponse();
        response.setStatusCode(HttpStatus.BAD_REQUEST.getCode());
        response.setChunked(false);
        response.putHeader(HttpHeaders.CONTENT_TYPE, TEXT_PLAIN);
        response.putHeader(X_SHOULD_RETRY, "false");
        response.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(text.length()));
        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, null);
        return collectTokenUsage(text)
                .transform(result -> {
                    if (result.failed()) {
                        log.warn("Failed to collect token usage", result.cause());
                    }
                    response.end(text);
                    completeProxyResponse(null);
                    return Future.<Void>succeededFuture();
                });
    }

    @SneakyThrows
    private Void handleRequestBody(RequestObject request) {
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        context.setProxyApiKeyData(proxyApiKeyData);
        ApiKeyData.initFromContext(proxyApiKeyData, context);
        // the target pass served in process gets this very object; one reached over HTTP reads the key without the flag
        proxyApiKeyData.setMadeByAliasPass(context.getDeployment() instanceof AliasPass);

        context.setStreamingRequest(request.isStreaming());
        context.setStoreResponse(request.isStore());
        ProxyUtil.processChain(request, enhancementFunctions);
        // Enhancement functions update the api key, and it should be saved after that
        if (request.isBackground()) {
            Duration jobTtl = Duration.ofMillis(proxy.getBackgroundJobService().getJobTtlMs());
            proxy.getApiKeyStore().assignPerRequestApiKey(proxyApiKeyData, jobTtl);
        } else {
            proxy.getApiKeyStore().assignPerRequestApiKey(proxyApiKeyData);
        }

        setProcessedRequestBody(request, true, InterfaceType.OPENAI_RESPONSES);

        Deployment deployment = context.getDeployment();
        String upstreamId = context.getRequest().headers().get(Proxy.HEADER_UPSTREAM_ID);
        if (upstreamId == null) {
            upstreamId = request.getEncryptedUpstreamId();
        }
        UpstreamRoute upstreamRoute = proxy.getUpstreamRouteProvider()
                .get(deployment, context.getCacheBreakpointContext(),
                        dep -> DeploymentEndpointUtil.resolveServingEndpoint(dep, InterfaceType.OPENAI_RESPONSES,
                                context.getConfig().getTranslators()), upstreamId);

        context.setUpstreamRoute(upstreamRoute);
        sendRequest();

        return null;
    }

    private void sendRequest() {
        if (nextUpstream()) {
            Upstream upstream = context.getUpstreamRoute().get();
            if (upstream.getId() == null || upstream.getId().isBlank()) {
                respond(HttpStatus.SERVICE_UNAVAILABLE, "Upstream is missing required id");
                return;
            }
            createProxyRequest(InterfaceType.OPENAI_RESPONSES)
                    .onSuccess(this::handleProxyRequest)
                    .onFailure(this::handleProxyConnectionError);
        }
    }

    private void handleProxyRequest(ProxyRequest proxyRequest) {
        log.info("Connected to origin. Deployment: {}. Address: {}",
                context.getDeployment().getName(),
                proxyRequest.remoteAddress());

        context.setProxyRequest(proxyRequest);
        context.setProxyConnectTimestamp(System.currentTimeMillis());

        sendProxyRequest(proxyRequest, InterfaceType.OPENAI_RESPONSES)
                .onSuccess(this::handleProxyResponse)
                .onFailure(this::handleProxyResponseError);
    }

    private void handleProxyResponse(ProxyResponse proxyResponse) {
        UpstreamRoute upstreamRoute = context.getUpstreamRoute();
        Upstream currentUpstream = upstreamRoute.get();
        log.info("Received header from origin. Deployment: {}. Endpoint: {}. Upstream: {}. Status: {}. Headers: {}. Upstream.extraData: {}",
                context.getDeployment().getName(),
                context.getProxyRequestUri(),
                currentUpstream == null ? "N/A" : currentUpstream.getResponsesEndpoint(),
                proxyResponse.statusCode(), proxyResponse.headers().size(), currentUpstream == null ? "N/A" : currentUpstream.getExtraData());

        int responseStatusCode = proxyResponse.statusCode();
        if (isRetriableError(responseStatusCode)) {
            dropRetriableAnswer(proxyResponse).onComplete(ignore -> sendRequest()); // try next
            return;
        }

        if (responseStatusCode == 200) {
            upstreamRoute.succeed(proxyResponse, context.getDeployment());
        } else if (!HttpStatus.fromStatusCode(responseStatusCode).is4xx()) {
            // mark the upstream as failed
            // and the next time we will select another one
            upstreamRoute.fail(proxyResponse);
        }

        context.setProxyResponse(proxyResponse);
        context.setProxyResponseTimestamp(System.currentTimeMillis());

        if (isNoBudgetOfTarget(proxyResponse)) {
            proxyResponse.body()
                    .onSuccess(ignore -> context.setUpstreamBodyReceived(true))
                    .compose(this::answerNoBudgetOfTarget)
                    .onFailure(this::handleProxyConnectionError);
            return;
        }

        if (!isEventStreamResponse(proxyResponse)) {
            // Read the entire response to replace the response ID with the DIAL ID
            proxyResponse.body()
                    .onSuccess(ignore -> context.setUpstreamBodyReceived(true))
                    .compose(body -> handleNonStreamingResponse(proxyResponse, body))
                    .onFailure(this::handleProxyConnectionError);
            return;
        }

        ExtractTerminalResponseFn extractFn = new ExtractTerminalResponseFn(proxy, context);
        EncryptedContentWrapFn wrapFn = new EncryptedContentWrapFn(proxy, context, currentUpstream.getId(),
                dialId -> onDialResponseIdAvailable(dialId).mapEmpty());
        BufferingReadStream responseStream = createResponseStream(proxyResponse, () -> {
            CollectResponsesApiOutputAttachmentsFn attachmentsFn = new CollectResponsesApiOutputAttachmentsFn(proxy, context);
            return new ResponsesSseListener(RouterModelFn.withRouterModel(proxy, context, List.of(wrapFn, attachmentsFn, extractFn)));
        });

        HttpServerResponse response = context.getResponse();
        ProxyUtil.handleChunkedResponse(response, proxyResponse);
        putLimitHeaders(response, proxyResponse);
        putUpstreamAttempts(response, upstreamRoute.getAttemptCount());

        responseStream.pipe()
                .endOnFailure(false)
                .endOnSuccess(false)
                .to(response)
                .onSuccess(ignored -> handleStreamingResponse(responseStream, wrapFn.getDialResponseId(), extractFn.getAssembledStreamingResponse()))
                .onFailure(error -> handleResponseError(error, responseStream));
    }

    private Future<Void> handleNonStreamingResponse(ProxyResponse proxyResponse, Buffer body) {
        context.setResponseBody(body);
        context.setResponseBodyTimestamp(System.currentTimeMillis());
        HttpServerResponse response = context.getResponse();
        ProxyUtil.copyResponse(response, proxyResponse);
        putLimitHeaders(response, proxyResponse);
        putUpstreamAttempts(response, context.getUpstreamRoute().getAttemptCount());
        return rewriteResponseId(proxyResponse, body)
                .compose(processed -> {
                    Buffer rewritten = processed.body();
                    response.setChunked(false);
                    response.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(rewritten.length()));

                    if (context.isBackgroundJob()) {
                        response.end(rewritten);
                        if (!processed.backgroundJobRecorded()) {
                            finalizeRequest();
                        }
                        return Future.succeededFuture();
                    }
                    return collectTokenUsage(rewritten)
                            .transform(result -> {
                                if (result.failed()) {
                                    log.warn("Failed to collect token usage", result.cause());
                                }
                                return collectResponseAttachments(rewritten, new CollectResponsesApiOutputAttachmentsFn(proxy, context));
                            })
                            .transform(result -> {
                                if (result.failed()) {
                                    log.warn("Failed to collect attachments from response", result.cause());
                                }
                                response.end(rewritten);
                                completeProxyResponse(null);
                                return Future.succeededFuture();
                            });
                });
    }

    private Future<Boolean> onDialResponseIdAvailable(String dialId) {
        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, dialId);
        return new SaveResponseMetadataFn(proxy, context, context.getDeployment().getName(), context.isStoreResponse()).save(dialId)
                .compose(ignored -> {
                    if (!context.isBackgroundJob()) {
                        return Future.succeededFuture(false);
                    }
                    return registerBackgroundJob(dialId);
                });
    }

    private Future<Boolean> registerBackgroundJob(String dialId) {
        boolean streaming = isEventStreamResponse(context.getProxyResponse());
        return Future.succeededFuture()
                .compose(ignored -> proxy.getBackgroundJobService().saveJob(dialId, context))
                .map(ignored -> {
                    if (streaming) {
                        context.setBackgroundJobRecorded(true);
                    }
                    return true;
                })
                .recover(error -> {
                    if (streaming) {
                        return Future.failedFuture(error);
                    }
                    log.warn("Failed to save background job record", error);
                    return Future.succeededFuture(false);
                });
    }

    private record ProcessedResponse(Buffer body, boolean backgroundJobRecorded) {
    }

    private Future<ProcessedResponse> rewriteResponseId(ProxyResponse proxyResponse, Buffer body) {
        if (proxyResponse.statusCode() != 200) {
            GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, null);
            return Future.succeededFuture(new ProcessedResponse(body, false));
        }
        JsonNode tree = JsonUtil.tryParse(body.getBytes());
        if (!(tree instanceof ObjectNode object)) {
            log.warn("Response body is not a JSON object, skipping rewrite. Deployment: {}. Endpoint: {}",
                    context.getDeployment().getName(),
                    context.getProxyRequestUri());
            GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, null);
            return Future.succeededFuture(new ProcessedResponse(body, false));
        }
        JsonNode idNode = object.path("id");
        if (!idNode.isTextual()) {
            log.info("Response body doesn't contain 'id' field, skipping rewrite. Deployment: {}. Endpoint: {}",
                    context.getDeployment().getName(),
                    context.getProxyRequestUri());
            GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, null);
            return Future.succeededFuture(new ProcessedResponse(body, false));
        }

        String upstreamId = idNode.asText();
        if (context.getDecision() != null) {
            RouterModelFn.rewrite(object, context.getDecision().getAnswerName());
        }
        Upstream upstream = context.getUpstreamRoute().get();
        if (EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            EncryptedContentAffinityUtil.wrapOutputArray(object.path("output"), upstream.getId(), context.getDeployment().getName());
        }
        String dialId = ResponseIdUtil.createResponseId(context.getDeployment().getName(), upstreamId,
                EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment()) ? upstream.getId() : null);
        object.put("id", dialId);
        Buffer rewritten = Buffer.buffer(JsonUtil.serialize(object));
        context.setResponseBody(rewritten);
        context.setResponseBodyTimestamp(System.currentTimeMillis());
        return onDialResponseIdAvailable(dialId).map(recorded -> new ProcessedResponse(rewritten, recorded));
    }

    private void handleStreamingResponse(BufferingReadStream responseStream, String dialId, String assembledStreamingResponse) {
        Buffer responseBody = responseStream.getContent();
        context.setResponseBody(responseBody);
        context.setResponseBodyTimestamp(System.currentTimeMillis());
        context.setAssembledStreamingResponse(assembledStreamingResponse);
        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, dialId);

        Future<Void> completionFuture;
        if (context.isBackgroundJob() && dialId != null) {
            completionFuture = proxy.getBackgroundJobService().deleteJob(dialId)
                    .compose(deleted -> {
                        if (!deleted) {
                            return Future.succeededFuture();
                        }
                        if (context.getDecision() != null) {
                            // the stream ended the job, so no poller writes the router row: this pass does
                            context.getDecision().releaseRow();
                        }
                        return collectTokenUsage(responseBody);
                    });
        } else {
            // the buffered bytes are the raw upstream frames, so the id has to come from us
            completionFuture = collectTokenUsage(responseBody);
        }

        completionFuture.onComplete(result -> {
            if (result.failed()) {
                log.warn("Failed to collect token usage", result.cause());
            }
            responseStream.end(context.getResponse());
            completeProxyResponse(assembledStreamingResponse);
        });
    }

    private void completeProxyResponse(String assembledStreamingResponse) {
        proxy.getLogStore().save(AnalyticsLogContext.from(context, assembledStreamingResponse));
        Upstream currentUpstream = context.getUpstreamRoute().get();
        log.info("Sent response to client. Deployment: {}. Endpoint: {}. Upstream: {}. Length: {}."
                        + " Timing: {} (body={}, connect={}, header={}, body={}). Tokens: {}. Upstream.extraData: {}",
                context.getDeployment().getName(),
                context.getProxyRequestUri(),
                currentUpstream == null ? "N/A" : currentUpstream.getResponsesEndpoint(),
                context.getResponseBody().length(),
                context.getResponseBodyTimestamp() - context.getRequestTimestamp(),
                context.getRequestBodyTimestamp() - context.getRequestTimestamp(),
                context.getProxyConnectTimestamp() - context.getRequestBodyTimestamp(),
                context.getProxyResponseTimestamp() - context.getProxyConnectTimestamp(),
                context.getResponseBodyTimestamp() - context.getProxyResponseTimestamp(),
                context.getTokenUsage() == null ? "N/A" : context.getTokenUsage(),
                currentUpstream == null ? "N/A" : currentUpstream.getExtraData());

        finalizeRequest();
    }

    private void handleProxyResponseError(Throwable error) {
        UpstreamRoute upstreamRoute = context.getUpstreamRoute();
        // for 5xx errors we use exponential backoff strategy, so passing retryAfterSeconds parameter makes no sense
        upstreamRoute.fail(HttpStatus.BAD_GATEWAY);
        log.warn("Proxy failed to receive response header from origin. Deployment: {}. Address: {}. Error:",
                context.getDeployment().getName(),
                context.getProxyRequest().remoteAddress(),
                error);

        sendRequest(); // try next
    }
}
