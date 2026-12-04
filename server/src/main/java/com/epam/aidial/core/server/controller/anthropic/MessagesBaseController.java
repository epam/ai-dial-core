package com.epam.aidial.core.server.controller.anthropic;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasPass;
import com.epam.aidial.core.server.controller.BaseDeploymentPostController;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.CollectDeploymentsFn;
import com.epam.aidial.core.server.function.CollectRequestApplicationFilesFn;
import com.epam.aidial.core.server.function.CollectRequestStandardAttachmentsFn;
import com.epam.aidial.core.server.function.ResolveResourceDependenciesFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.enhancement.EnhanceDeploymentRequestFn;
import com.epam.aidial.core.server.function.enhancement.ResolveEncryptedContentAffinityFn;
import com.epam.aidial.core.server.function.request.MessagesApiRequest;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.limiter.NoBudgetException;
import com.epam.aidial.core.server.limiter.budget.BudgetHeaders;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.util.UrlUtil;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.util.List;

/**
 * Shared plumbing for the Anthropic Messages API controllers ({@link MessagesController} and
 * {@link MessagesCountTokensController}): the whole {@link #handle()} flow — body parsing,
 * deployment resolution + the {@code anthropicMessages} 503 gate, the enhancement chain,
 * upstream-route preparation and the send/retry loop. Subclasses implement
 * {@link #processResponse(ProxyResponse)} and may override {@link #verifyLimit()}.
 */
@Slf4j
abstract class MessagesBaseController extends BaseDeploymentPostController {

    protected final List<BaseRequestFunction<RequestObject>> enhancementFunctions;

    protected MessagesBaseController(Proxy proxy, ProxyContext context) {
        super(proxy, context);
        this.enhancementFunctions = buildEnhancementFunctions();
    }

    /**
     * The chain of {@code count_tokens}; {@link MessagesController} declares its own.
     */
    protected List<BaseRequestFunction<RequestObject>> buildEnhancementFunctions() {
        return List.of(new CollectRequestStandardAttachmentsFn(proxy, context),
                new ApplyDefaultDeploymentSettingsFn(proxy, context, InterfaceType.ANTHROPIC_MESSAGES),
                new EnhanceDeploymentRequestFn(proxy, context),
                new CollectRequestApplicationFilesFn(proxy, context),
                new ResolveEncryptedContentAffinityFn(proxy, context),
                new CollectDeploymentsFn(proxy, context),
                new ResolveResourceDependenciesFn<>(proxy, context));
    }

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

    /**
     * Whether the route runs the deployment's interceptors that serve {@code anthropicMessages}; {@link MessagesController}
     * does, {@code count_tokens} does not.
     */
    protected boolean isIntercepted() {
        return false;
    }

    /**
     * The body's {@code model} picks the deployment, an interceptor's call included: one naming the deployment its chain
     * leads to goes on along the chain only when the key's chain runs on this route. Otherwise it calls the deployment
     * with this route's interceptors, as a path does on {@code /openai/deployments/{id}/...}.
     */
    private Future<Void> dispatch(MessagesApiRequest request) {
        ApiKeyData apiKeyData = context.getApiKeyData();
        boolean fromInterceptor = isIntercepted() && apiKeyData.isInterceptor();
        if (fromInterceptor) {
            context.setInitialDeployment(apiKeyData.getInitialDeployment());
        }
        String model = request.getModel();
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(model)))
                .compose(ignore -> {
                    if (fromInterceptor && isChainContinuation(apiKeyData)) {
                        int nextIndex = apiKeyData.getInterceptorIndex() + 1;
                        if (nextIndex < apiKeyData.getInterceptors().size()) {
                            context.setInterceptors(apiKeyData.getInterceptors());
                            return handleInterceptor(nextIndex);
                        }
                    } else if (isIntercepted() && !context.getInterceptors().isEmpty()) {
                        context.setInitialDeployment(UrlUtil.tryDecodePath(context.getDeployment().getName()));
                        return handleInterceptor(0);
                    }
                    return decisions.decideIfRouter(InterfaceType.ANTHROPIC_MESSAGES,
                                    Future.succeededFuture(context.getOriginalRequestBody()), request.getTree(), this::reenterWithCandidate)
                            .compose(decided -> decided ? serveCandidate(request) : proceedToDeployment(request));
                })
                .otherwise(error -> handleRequestError(model, error));
    }

    // The chain target is stored decoded, matching ProxyContext.hasNextInterceptor. The interface, not the list, tells the
    // chain: behind a router the key's list lacks the interceptors that ran in front of it
    private boolean isChainContinuation(ApiKeyData apiKeyData) {
        return UrlUtil.tryDecodePath(context.getDeployment().getName()).equals(apiKeyData.getInitialDeployment())
                && InterfaceType.ANTHROPIC_MESSAGES.getValue().equals(apiKeyData.getInitialDeploymentApi());
    }

    private Future<Void> handleInterceptor(int interceptorIndex) {
        return new MessagesInterceptorController(proxy, context, interceptorIndex).handle().mapEmpty();
    }

    /**
     * Serves the decision's current candidate as if the client had called it, with the body {@code model} set to
     * its name so the chain applies its override name.
     */
    private Future<Void> serveCandidate(MessagesApiRequest request) {
        String candidate = context.getDecision().current();
        decisions.grantCurrentCandidate();
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(candidate)))
                .compose(ignore -> {
                    request.setModel(candidate);
                    if (isIntercepted() && context.hasNextInterceptor()) {
                        decisions.handOffToInterceptors(request, candidate);
                        context.setInitialDeployment(UrlUtil.tryDecodePath(context.getDeployment().getName()));
                        return handleInterceptor(0);
                    }
                    return proceedToDeployment(request);
                })
                .otherwise(error -> handleRequestError(candidate, error));
    }

    private void reenterWithCandidate() {
        // the chain of the failed candidate rewrote the parsed request, so the fallback starts from the client's bytes,
        // or, in an in-process call without them, from a copy of the call's tree taken before the first candidate
        serveCandidate(parseBody(context.getOriginalRequestBody()));
    }

    private Future<Void> proceedToDeployment(MessagesApiRequest request) {
        return verifyLimit()
                .compose(ignore -> {
                    if (context.getDecision() != null) {
                        context.getDecision().setResolving(false);
                    }
                    return proxy.getTokenStatsTracker().startSpan(context);
                })
                .compose(ignored -> proxy.getTaskExecutor().submit(() -> handleRequestBody(request)));
    }

    /**
     * Rate-limit gate before the upstream call. No-op by default: count_tokens does not generate,
     * so it charges no limits.
     */
    protected Future<Void> verifyLimit() {
        return Future.succeededFuture();
    }

    @SneakyThrows
    private Void handleRequestBody(RequestObject request) {
        context.setStreamingRequest(request.isStreaming());
        prepareUpstreamRoute(request);
        sendRequest();

        return null;
    }

    protected MessagesApiRequest parseBody(Buffer body) {
        log.info("Received body from client. Length: {}", body.length());
        try {
            context.setOriginalRequestBody(body);
            return new MessagesApiRequest(ProxyUtil.parseRequestBody(context, body));
        } catch (IOException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    protected Void setupDeployment(String model) {
        BudgetHeaders.verifyRootCall(context);
        Deployment deployment = proxy.getDeploymentService().findCallableDeployment(context, model);
        // secured from here on: an error row written before setDeployment must not keep the bodies either
        context.markAnalyticsSecured(deployment);
        proxy.getConsentService().verifyUserConsent(context, deployment, InterfaceType.ANTHROPIC_MESSAGES);

        Features features = deployment.resolveFeatures(InterfaceType.ANTHROPIC_MESSAGES);
        boolean isPerRequestKey = context.getApiKeyData().getPerRequestKey() != null;
        if (features != null && Boolean.FALSE.equals(features.getAccessibleByPerRequestKey()) && isPerRequestKey
                && !DeploymentService.isGranted(context, deployment)) {
            throw new PermissionDeniedException(String.format("Deployment %s is not accessible by %s", model, context.getApiKeyData().getSourceDeployment()));
        }

        if (deployment instanceof Application application) {
            deployment = proxy.getApplicationSchemaService().modifyEndpointsForCustomApplication(application);
        }

        if (DeploymentEndpointUtil.resolveServingEndpoint(deployment, InterfaceType.ANTHROPIC_MESSAGES,
                context.getConfig().getTranslators()) == null) {
            throw new HttpException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Anthropic messages not supported for this deployment type"
            );
        }

        context.setTraceOperation("Send request to %s deployment".formatted(deployment.getName()));
        context.setDeployment(deployment);
        if (isIntercepted()) {
            context.setInterceptors(resolveInterceptors(deployment, InterfaceType.ANTHROPIC_MESSAGES));
        }

        return null;
    }

    /**
     * Runs the enhancement chain, assigns a per-request key, serializes the (possibly model-overridden)
     * body and resolves the upstream route via the {@code anthropicMessages} base_url.
     */
    @SneakyThrows
    protected void prepareUpstreamRoute(RequestObject request) {
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        context.setProxyApiKeyData(proxyApiKeyData);
        ApiKeyData.initFromContext(proxyApiKeyData, context);
        // on /messages the target pass is served in process and gets this very object; nothing reads the flag on count_tokens
        proxyApiKeyData.setMadeByAliasPass(context.getDeployment() instanceof AliasPass);

        ProxyUtil.processChain(request, enhancementFunctions);
        // Enhancement functions update the api key, and it should be saved after that
        proxy.getApiKeyStore().assignPerRequestApiKey(proxyApiKeyData);

        setProcessedRequestBody(request, true, InterfaceType.ANTHROPIC_MESSAGES);

        Deployment deployment = context.getDeployment();
        String upstreamId = context.getRequest().headers().get(Proxy.HEADER_UPSTREAM_ID);
        if (upstreamId == null || upstreamId.isBlank()) {
            upstreamId = request.getEncryptedUpstreamId();
        }
        UpstreamRoute upstreamRoute = proxy.getUpstreamRouteProvider()
                .get(deployment, context.getCacheBreakpointContext(),
                        dep -> DeploymentEndpointUtil.resolveServingEndpoint(dep, InterfaceType.ANTHROPIC_MESSAGES,
                                context.getConfig().getTranslators()), upstreamId);

        context.setUpstreamRoute(upstreamRoute);
    }

    protected void sendRequest() {
        if (nextUpstream()) {
            Upstream upstream = context.getUpstreamRoute().get();
            if (upstream.getId() == null || upstream.getId().isBlank()) {
                respond(HttpStatus.SERVICE_UNAVAILABLE, "Upstream is missing required id");
                return;
            }
            createProxyRequest(InterfaceType.ANTHROPIC_MESSAGES)
                    .onSuccess(this::handleProxyRequest)
                    .onFailure(this::handleProxyConnectionError);
        }
    }

    private void handleProxyRequest(ProxyRequest proxyRequest) {
        context.setProxyRequest(proxyRequest);
        context.setProxyConnectTimestamp(System.currentTimeMillis());

        sendProxyRequest(proxyRequest, InterfaceType.ANTHROPIC_MESSAGES)
                .onSuccess(this::handleProxyResponse)
                .onFailure(this::handleProxyResponseError);
    }

    private void handleProxyResponse(ProxyResponse proxyResponse) {
        UpstreamRoute upstreamRoute = context.getUpstreamRoute();
        int responseStatusCode = proxyResponse.statusCode();
        if (isRetriableError(responseStatusCode)) {
            upstreamRoute.fail(proxyResponse);
            proxyResponse.discard();
            sendRequest(); // try next
            return;
        }

        if (responseStatusCode == 200) {
            upstreamRoute.succeed(proxyResponse, context.getDeployment());
        } else if (!HttpStatus.fromStatusCode(responseStatusCode).is4xx()) {
            // mark the upstream as failed, so the next time we select another one
            upstreamRoute.fail(proxyResponse);
        }

        context.setProxyResponse(proxyResponse);
        context.setProxyResponseTimestamp(System.currentTimeMillis());

        processResponse(proxyResponse);
    }

    private void handleProxyResponseError(Throwable error) {
        // for 5xx errors we use exponential backoff strategy, so passing retryAfterSeconds parameter makes no sense
        context.getUpstreamRoute().fail(HttpStatus.BAD_GATEWAY);
        log.warn("Proxy failed to receive response header from origin. Deployment: {}. Address: {}. Error:",
                context.getDeployment().getName(),
                context.getProxyRequest().remoteAddress(),
                error);

        sendRequest(); // try next
    }

    /**
     * Route-specific response handling, invoked after the shared retry/succeed/fail bookkeeping.
     */
    protected abstract void processResponse(ProxyResponse proxyResponse);

    protected Void handleRequestError(String deploymentId, Throwable error) {
        error = decisions.nextCandidateOrError(error, e -> handleRequestError(deploymentId, e));
        if (error == null) {
            return null;
        }
        if (error instanceof PermissionDeniedException) {
            respond(HttpStatus.FORBIDDEN, error.getMessage());
            log.warn("Forbidden deployment {}", deploymentId);
        } else if (error instanceof ResourceNotFoundException) {
            respond(HttpStatus.NOT_FOUND, error.getMessage());
            log.warn("Deployment not found {}", deploymentId, error);
        } else if (error instanceof NoBudgetException noBudget) {
            respondNoBudget(noBudget, rejection -> {
                finalizeRequest();
                Buffer body = AnthropicLimitResponses.putNoBudget(context.getResponse().headers(), rejection.getReason());
                context.respond(AnthropicLimitResponses.PAYMENT_REQUIRED, body);
                saveErrorResponse();
            });
            log.warn("Deployment error {}", deploymentId, error);
        } else if (error instanceof HttpException httpException) {
            respond(httpException);
            log.warn("Deployment error {}", deploymentId, error);
        } else {
            respond(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to process deployment: " + deploymentId);
            log.error("Failed to handle deployment {}", deploymentId, error);
        }

        return null;
    }
}
