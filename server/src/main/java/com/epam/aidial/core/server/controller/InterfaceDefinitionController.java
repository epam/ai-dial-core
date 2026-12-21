package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Features;
import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.openapi.annotations.ApiHeader;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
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
import com.epam.aidial.core.server.function.ResolveResourceDependenciesFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.enhancement.EnhanceDeploymentRequestFn;
import com.epam.aidial.core.server.function.request.InterfaceDefinitionRequest;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.limiter.budget.BudgetHeaders;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResourceConsentRequiredException;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.TokenUsageParser;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.util.List;

import static com.epam.aidial.core.server.Proxy.HEADER_CACHE_POLICY;
import static com.epam.aidial.core.server.Proxy.HEADER_UPSTREAM_ID;

/**
 * Serves an {@link InterfaceDefinition}: forwards the body to the origin of the deployment the body names and relays the
 * answer. The answer is never streamed, no interceptor runs, and no file the request names is shared.
 */
@Slf4j
public class InterfaceDefinitionController extends BaseDeploymentPostController {

    private final InterfaceDefinition definition;
    private final InterfaceDefinition.Operation operation;
    private final List<BaseRequestFunction<RequestObject>> enhancementFunctions;

    public InterfaceDefinitionController(Proxy proxy, ProxyContext context, InterfaceDefinition definition, InterfaceDefinition.Operation operation) {
        super(proxy, context);
        this.definition = definition;
        this.operation = operation;
        this.enhancementFunctions = List.of(
                new ApplyDefaultDeploymentSettingsFn(proxy, context, definition),
                new EnhanceDeploymentRequestFn(proxy, context),
                new BuildUpstreamCacheFn(proxy, context, definition),
                new CollectDeploymentsFn(proxy, context),
                new ResolveResourceDependenciesFn<>(proxy, context, definition));
    }

    /**
     * The ApiOperation of every operation of every definition: the OpenAPI specification takes its method, path and
     * operation id from the operation, the rest from here.
     */
    @ApiOperation(
            method = "POST",
            path = "/{endpoint}",
            operationId = "interfaceDefinition",
            requestBody = @ApiSchema(schemaRef = "ProxyRequest"),
            tags = {"LLM"},
            parameters = {
                    @ApiParameter(name = "Content-Type", in = ParameterIn.HEADER, required = true,
                            description = "Must be application/json"),
                    @ApiParameter(name = HEADER_CACHE_POLICY, in = ParameterIn.HEADER,
                            description = OpenApiDescriptions.CACHE_POLICY,
                            allowableValues = {"availability-priority", "cache-priority"}),
                    @ApiParameter(name = HEADER_UPSTREAM_ID, in = ParameterIn.HEADER,
                            description = OpenApiDescriptions.UPSTREAM_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = OpenApiDescriptions.RESPONSE_SUCCESS,
                            body = @ApiSchema(schemaRef = "ProxyResponse"),
                            headers = @ApiHeader(name = Proxy.HEADER_UPSTREAM_ATTEMPTS,
                                    description = "Number of upstream attempts performed before returning the response")),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403, description = OpenApiDescriptions.FORBIDDEN_OR_CONSENT_REQUIRED),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 415),
                    @ApiResponse(code = 429, description = "Rate limit exceeded", body = @ApiSchema(implementation = ErrorData.class)),
                    @ApiResponse(code = 500),
                    @ApiResponse(code = 502, description = "Bad Gateway - failed to connect to upstream server", body = @ApiSchema(implementation = ErrorData.class)),
                    @ApiResponse(code = 503)
            })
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

    private InterfaceDefinitionRequest parseBody(Buffer body) {
        log.info("Received body from client. Length: {}", body.length());
        try {
            context.setOriginalRequestBody(body);
            InterfaceDefinitionRequest request = new InterfaceDefinitionRequest(definition, ProxyUtil.parseRequestBody(context, body));
            GenAiTraceAttributes.setRequestAttributes(context, definition, request.getTree());
            return request;
        } catch (IOException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private Future<Void> dispatch(InterfaceDefinitionRequest request) {
        String model = request.getModel();
        if (model.isBlank()) {
            respond(HttpStatus.BAD_REQUEST, "model is required");
            return Future.succeededFuture();
        }
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(model)))
                .compose(ignore -> decisions.decideIfRouter(definition, Future.succeededFuture(context.getOriginalRequestBody()),
                                request.getTree(), this::reenterWithCandidate)
                        .compose(decided -> decided ? serveCandidate(request) : proceedToDeployment(request)))
                .otherwise(error -> handleRequestError(model, error));
    }

    /**
     * Serves the decision's current candidate as if the client had called it, with the body naming it so the chain
     * applies its override name.
     */
    private Future<Void> serveCandidate(InterfaceDefinitionRequest request) {
        String candidate = context.getDecision().current();
        decisions.grantCurrentCandidate();
        return proxy.getTaskExecutor().submit(() -> proxy.getBlockingCallTracer().trace("deployment.resolve", () -> setupDeployment(candidate)))
                .compose(ignore -> {
                    request.setModel(candidate);
                    return proceedToDeployment(request);
                })
                .otherwise(error -> handleRequestError(candidate, error));
    }

    private void reenterWithCandidate() {
        // the chain of the failed candidate rewrote the parsed request, so the fallback starts from the client's bytes,
        // or, in an in-process call without them, from a copy of the call's tree taken before the first candidate
        serveCandidate(parseBody(context.getOriginalRequestBody()));
    }

    private Future<Void> proceedToDeployment(InterfaceDefinitionRequest request) {
        return checkLimits(context.getDeployment())
                .map(rateLimit -> {
                    rateLimit.throwIfError();
                    return null;
                })
                .compose(ignore -> {
                    if (context.getDecision() != null) {
                        context.getDecision().setResolving(false);
                    }
                    return proxy.getTokenStatsTracker().startSpan(context);
                })
                .compose(ignored -> proxy.getTaskExecutor().submit(() -> handleRequestBody(request)));
    }

    private Void setupDeployment(String model) {
        BudgetHeaders.verifyRootCall(context);
        Deployment deployment = proxy.getDeploymentService().findCallableDeployment(context, model);
        // secured from here on: an error row written before setDeployment must not keep the bodies either
        context.markAnalyticsSecured(deployment);
        proxy.getConsentService().verifyUserConsent(context, deployment, definition);

        Features features = deployment.resolveFeatures(definition);
        boolean isPerRequestKey = !context.isOriginalRequest();
        if (features != null && Boolean.FALSE.equals(features.getAccessibleByPerRequestKey()) && isPerRequestKey
                && !DeploymentService.isGranted(context, deployment)) {
            throw new PermissionDeniedException(String.format("Deployment %s is not accessible by %s", model, context.getApiKeyData().getSourceDeployment()));
        }

        if (deployment instanceof Application application) {
            deployment = proxy.getApplicationSchemaService().modifyEndpointsForCustomApplication(application);
        }

        if (DeploymentEndpointUtil.resolveServingEndpoint(deployment, definition, context.getConfig().getTranslators()) == null) {
            throw new HttpException(HttpStatus.SERVICE_UNAVAILABLE, definition.displayName() + " not supported for this deployment type");
        }

        context.setTraceOperation("Send request to %s deployment".formatted(deployment.getName()));
        context.setDeployment(deployment);
        // no interceptor runs on this route, not even the one a key of an interceptor chain would lead to
        context.setInterceptors(List.of());
        return null;
    }

    @SneakyThrows
    private Void handleRequestBody(InterfaceDefinitionRequest request) {
        context.setStreamingRequest(false);

        ApiKeyData proxyApiKeyData = new ApiKeyData();
        context.setProxyApiKeyData(proxyApiKeyData);
        ApiKeyData.initFromContext(proxyApiKeyData, context);
        // the target pass of an alias is served in process and gets this very object
        proxyApiKeyData.setMadeByAliasPass(context.getDeployment() instanceof AliasPass);

        ProxyUtil.processChain(request, enhancementFunctions);
        // enhancement functions update the api key, and it should be saved after that
        proxy.getApiKeyStore().assignPerRequestApiKey(proxyApiKeyData);

        setProcessedRequestBody(request, true, definition);

        Deployment deployment = context.getDeployment();
        String upstreamId = context.getRequest().headers().get(Proxy.HEADER_UPSTREAM_ID);
        UpstreamRoute upstreamRoute = proxy.getUpstreamRouteProvider()
                .get(deployment, context.getCacheBreakpointContext(),
                        dep -> DeploymentEndpointUtil.resolveServingEndpoint(dep, definition, context.getConfig().getTranslators()), upstreamId);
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
            createProxyRequest(definition)
                    .onSuccess(this::handleProxyRequest)
                    .onFailure(this::handleProxyConnectionError);
        }
    }

    private void handleProxyRequest(ProxyRequest proxyRequest) {
        context.setProxyRequest(proxyRequest);
        context.setProxyConnectTimestamp(System.currentTimeMillis());

        sendProxyRequest(proxyRequest, definition, operation.apiPath())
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

        proxyResponse.body()
                .onSuccess(ignore -> context.setUpstreamBodyReceived(true))
                .compose(body -> handleResponse(proxyResponse, body))
                .onFailure(this::handleProxyConnectionError);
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

    private Future<Void> handleResponse(ProxyResponse proxyResponse, Buffer upstreamBody) {
        // the one buffered answer Core does not otherwise re-serialize: a decided request pays a parse for the router name
        Buffer body = context.getDecision() != null && proxyResponse.statusCode() == 200
                ? RouterModelFn.rewrite(upstreamBody, context.getDecision().getAnswerName()) : upstreamBody;
        context.setResponseBody(body);
        context.setResponseBodyTimestamp(System.currentTimeMillis());
        HttpServerResponse response = context.getResponse();
        ProxyUtil.copyResponse(response, proxyResponse);
        removeRefusalMark(response.headers());
        response.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(body.length()));
        putUpstreamAttempts(response, context.getUpstreamRoute().getAttemptCount());
        return collectTokenUsage(body)
                .transform(result -> {
                    if (result.failed()) {
                        log.warn("Failed to collect token usage", result.cause());
                    }
                    response.end(body);
                    proxy.getLogStore().save(AnalyticsLogContext.from(context, null));
                    logSentResponse();
                    finalizeRequest();
                    return Future.<Void>succeededFuture();
                });
    }

    private void logSentResponse() {
        Upstream currentUpstream = context.getUpstreamRoute().get();
        log.info("Sent response to client. Deployment: {}. Interface: {}. Endpoint: {}. Upstream: {}. Length: {}."
                        + " Timing: {} (body={}, connect={}, header={}, body={}). Tokens: {}. Upstream.extraData: {}",
                context.getDeployment().getName(),
                definition.value(),
                context.getProxyRequestUri(),
                currentUpstream == null ? "N/A" : currentUpstream.getEndpoint(),
                context.getResponseBody() == null ? 0 : context.getResponseBody().length(),
                context.getResponseBodyTimestamp() - context.getRequestTimestamp(),
                context.getRequestBodyTimestamp() - context.getRequestTimestamp(),
                context.getProxyConnectTimestamp() - context.getRequestBodyTimestamp(),
                context.getProxyResponseTimestamp() - context.getProxyConnectTimestamp(),
                context.getResponseBodyTimestamp() - context.getProxyResponseTimestamp(),
                context.getTokenUsage() == null ? "N/A" : context.getTokenUsage(),
                currentUpstream == null ? "N/A" : currentUpstream.getExtraData());
    }

    @Override
    protected InterfaceDefinition interfaceType() {
        return definition;
    }

    @Override
    protected TokenUsage parseTokenUsage(Buffer responseBody) {
        return TokenUsageParser.parse(definition.usagePaths(), responseBody);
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
}
