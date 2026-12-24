package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfacePathMapping;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiOperations;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasTargets;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ErrorData;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.function.CollectResponsesApiOutputAttachmentsFn;
import com.epam.aidial.core.server.function.EncryptedContentWrapFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.service.DeploymentGrants;
import com.epam.aidial.core.server.service.DeploymentService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResponsesApiClient;
import com.epam.aidial.core.server.tracing.GenAiTraceAttributes;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerResponse;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Strings;

import java.util.List;
import javax.annotation.Nullable;

@Slf4j
@RequiredArgsConstructor
public class ResponseItemController implements Controller {

    private final Proxy proxy;
    private final ProxyContext context;
    private final String dialResponseId;
    private final Operation operation;

    @Override
    @ApiOperations({
            @ApiOperation(
                    method = "GET",
                    path = "/openai/v1/responses/{response_id}",
                    operationId = "getResponseItem",
                    tags = {"Responses API"},
                    parameters = {
                            @ApiParameter(name = "response_id", in = ParameterIn.PATH, required = true,
                                    description = "The ID of the response to retrieve")
                    },
                    responses = {
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(schemaRef = "ProxyResponse")),
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(schemaRef = "ProxyResponse"), contentTypes = {"text/event-stream"}),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 404),
                            @ApiResponse(code = 500),
                            @ApiResponse(code = 503)
                    },
                    extensions = {
                            @ApiExtension(name = "x-preview", value = "true")
                    }),
            @ApiOperation(
                    method = "POST",
                    path = "/openai/v1/responses/{response_id}/cancel",
                    operationId = "cancelResponseItem",
                    tags = {"Responses API"},
                    parameters = {
                            @ApiParameter(name = "response_id", in = ParameterIn.PATH, required = true,
                                    description = "The ID of the response to cancel")
                    },
                    responses = {
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(schemaRef = "ProxyResponse")),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 404),
                            @ApiResponse(code = 500),
                            @ApiResponse(code = 503)
                    },
                    extensions = {
                            @ApiExtension(name = "x-preview", value = "true")
                    }),
            @ApiOperation(
                    method = "DELETE",
                    path = "/openai/v1/responses/{response_id}",
                    operationId = "deleteResponseItem",
                    tags = {"Responses API"},
                    parameters = {
                            @ApiParameter(name = "response_id", in = ParameterIn.PATH, required = true,
                                    description = "The ID of the response to delete")
                    },
                    responses = {
                            @ApiResponse(code = 200, description = "Success", body = @ApiSchema(schemaRef = "ProxyResponse")),
                            @ApiResponse(code = 403),
                            @ApiResponse(code = 404),
                            @ApiResponse(code = 500),
                            @ApiResponse(code = 503)
                    },
                    extensions = {
                            @ApiExtension(name = "x-preview", value = "true")
                    })
    })
    public Future<?> handle() {
        return proxy.getTaskExecutor().submit(this::loadMetadata)
                .compose(this::dispatch)
                .onFailure(this::handleError);
    }

    private void handleError(Throwable error) {
        if (context.getResponse().ended()) {
            return;
        }
        if (error instanceof PermissionDeniedException) {
            // the caller may not call the deployment that created the response
            context.respond(HttpStatus.FORBIDDEN, error.getMessage());
        } else {
            context.respond(error, "Failed to process response operation");
        }
    }

    private Future<Void> finalizeRequest() {
        context.closeHostDelegates();
        ApiKeyData proxyApiKeyData = context.getProxyApiKeyData();
        if (proxyApiKeyData == null) {
            return Future.succeededFuture();
        }
        return proxy.getApiKeyStore().invalidatePerRequestApiKey(proxyApiKeyData)
                .onSuccess(invalidated -> {
                    if (!invalidated) {
                        log.warn("Per request is not removed: {}", proxyApiKeyData.getPerRequestKey());
                    }
                })
                .onFailure(error -> log.error("error occurred on invalidating per-request key", error))
                .mapEmpty();
    }

    private ResponseMetadata loadMetadata() {
        ResponseMetadata metadata = proxy.getResponseMetadataService().getMetadata(dialResponseId);
        if (metadata == null) {
            throw notFoundException(dialResponseId);
        }
        String currentBucket = BucketBuilder.buildInitiatorBucket(context);
        if (!currentBucket.equals(metadata.getInitiatorBucket())) {
            throw new HttpException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (operation == Operation.DELETE && proxy.getBackgroundJobService().isJobActive(dialResponseId)) {
            throw new HttpException(HttpStatus.CONFLICT, "Cannot delete response while background job is in progress");
        }
        // each only adds a grant: a request none opens is checked by the caller's own rights
        String grant = DeploymentService.aliasPassGrant(context, metadata.getDeploymentName());
        if (grant == null) {
            grant = routerGrant(metadata);
        }
        if (grant != null) {
            context.setLinkGrant(grant);
        }
        // a response stored by an alias is read through its pass, which forwards to the response its target pass stored
        Deployment deployment = proxy.getDeploymentService().findCallableDeployment(context, metadata.getDeploymentName());
        if (DeploymentEndpointUtil.resolveServingEndpoint(deployment, InterfaceType.OPENAI_RESPONSES,
                context.getConfig().getTranslators()) == null) {
            throw new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "Deployment for response_id does not support Responses API");
        }
        context.setDeployment(deployment);
        return metadata;
    }

    /**
     * The grant of the deployment that created the response in a router's pass, when this request reaches the router
     * as a call would and the router still has a delegated link to that deployment; null otherwise. Nothing about the
     * grant is stored: the router's links are read as they are now.
     */
    @Nullable
    private String routerGrant(ResponseMetadata metadata) {
        String stored = metadata.getRouter();
        if (stored == null) {
            return null;
        }
        Config config = context.getConfig();
        // the router itself, or a config alias over it: a stored alias cannot target a router
        Alias alias = config.getAliases().get(stored);
        String path = alias == null ? null : alias.getTarget().getPath();
        Deployment behind = alias == null ? config.getRouters().get(stored)
                : AliasTargets.isRouterPath(path) ? AliasTargets.resolve(config, AliasTargets.parse(path)) : null;
        // a router in proxy mode grants no candidate, also one it chose while it was in decision mode
        if (!(behind instanceof Router router) || router.getMode() != Router.Mode.DECISION) {
            return null;
        }
        String grant = DeploymentGrants.linkGrant(config, router.getResourceDependencies(), metadata.getDeploymentName());
        return grant != null && isStoredNameReached(stored, alias, router) ? grant : null;
    }

    /**
     * Whether this request reaches the name the router was called by as a call would: the caller's own roles admit it,
     * a delegated link of the key's holder names it, or it is an alias and the request's key was issued to a pass of
     * it, as Core's poll of a background job's is. A key that only holds the router's grant does not count, such as a
     * decide request key: its {@code READ} entry is not read.
     */
    private boolean isStoredNameReached(String stored, @Nullable Alias alias, Router router) {
        if (DeploymentService.holderLinkGrant(context, stored) != null) {
            return true;
        }
        if (alias == null) {
            return router.hasAccess(context.getUserRoles());
        }
        if (Boolean.TRUE.equals(proxy.getDeploymentService().getAliasService().hasConfigAccess(context, alias))) {
            return true;
        }
        return DeploymentService.isKeyIssuedTo(context, stored);
    }

    private Future<Void> dispatch(ResponseMetadata metadata) {
        ResponseIdUtil.DecodedResponseId responseId = ResponseIdUtil.decodeResponseId(dialResponseId);
        Deployment deployment = context.getDeployment();
        ApiKeyData apiKeyData = context.getApiKeyData();
        if (apiKeyData.isInterceptor()) {
            context.setInitialDeployment(apiKeyData.getInitialDeployment());
            context.setInterceptors(apiKeyData.getInterceptors());
            int nextIndex = apiKeyData.getInterceptorIndex() + 1;
            if (nextIndex < apiKeyData.getInterceptors().size()) {
                return handleInterceptor(nextIndex);
            }
        } else {
            context.setInterceptors(proxy.getDeploymentService().getInterceptors(context, deployment, InterfaceType.OPENAI_RESPONSES));
            if (context.hasNextInterceptor()) {
                context.setInitialDeployment(deployment.getName());
                return handleInterceptor(0);
            }
        }

        Future<Deployment> servingDeployment;
        if (!deployment.getName().equals(responseId.deploymentName())) {
            servingDeployment = proxy.getTaskExecutor().submit(() -> {
                if (deployment instanceof Router router && router.getMode() == Router.Mode.DECISION) {
                    String grant = DeploymentGrants.linkGrant(context.getConfig(), router.getResourceDependencies(), responseId.deploymentName());
                    if (grant != null) {
                        context.setLinkGrant(grant);
                    }
                }
                Deployment serving = proxy.getDeploymentService().findCallableDeployment(context, responseId.deploymentName());
                context.setDeployment(serving);
                return serving;
            });
        } else {
            servingDeployment = Future.succeededFuture(deployment);
        }
        return servingDeployment.compose(serving -> forwardToUpstream(metadata, serving, responseId));
    }

    private Future<Void> handleInterceptor(int interceptorIndex) {
        return new ResponsesInterceptorController(proxy, context, dialResponseId, operation.pathMapping, interceptorIndex).handle().mapEmpty();
    }

    private Future<Void> forwardToUpstream(ResponseMetadata metadata, Deployment deployment, ResponseIdUtil.DecodedResponseId responseId) {
        return proxy.getTaskExecutor().submit(() -> {
            UpstreamRoute upstreamRoute = proxy.getUpstreamRouteProvider()
                    .get(deployment,
                            null,
                            dep -> DeploymentEndpointUtil.resolveServingEndpoint(dep, InterfaceType.OPENAI_RESPONSES,
                                    context.getConfig().getTranslators()),
                            responseId.upstreamId());
            upstreamRoute.next(); // Verify the route is available
            context.setUpstreamRoute(upstreamRoute);

            ApiKeyData proxyApiKeyData = new ApiKeyData();
            ApiKeyData.initFromContext(proxyApiKeyData, context);
            context.setProxyApiKeyData(proxyApiKeyData);
            proxy.getApiKeyStore().assignPerRequestApiKey(proxyApiKeyData);

            return null;
        })
        .compose(ignored -> {
            String targetUrl = DeploymentEndpointUtil.resolveResponseItemUri(deployment,
                    context.getConfig().getTranslators(), operation.pathMapping, responseId.originalId(),
                    context.getRequest().query());
            return sendRequest(metadata, responseId, targetUrl, context.getUpstreamRoute().get(), context.getProxyApiKeyData().getPerRequestKey());
        })
        .eventually(this::finalizeRequest);
    }

    private Future<Void> sendRequest(ResponseMetadata metadata, ResponseIdUtil.DecodedResponseId responseId, String targetUrl, Upstream upstream, String perRequestKey) {
        return proxy.getResponsesApiClient().send(targetUrl, operation.method, context.getDeployment().getName(), upstream, perRequestKey, context)
                .compose(response -> {
                    context.setProxyResponse(response);
                    String contentType = response.getHeader(HttpHeaders.CONTENT_TYPE);
                    if (response.statusCode() == 200 && operation == Operation.GET
                            && Strings.CI.contains(contentType, Proxy.HEADER_CONTENT_TYPE_TEXT_EVENT_STREAM)) {
                        return collectAndForwardStreaming(response, metadata, responseId);
                    }
                    return collectAndForward(response, metadata, responseId);
                });
    }

    private Future<Void> collectAndForward(ProxyResponse proxyResponse, ResponseMetadata metadata, ResponseIdUtil.DecodedResponseId responseId) {
        return proxyResponse.body()
                .compose(body -> {
                    if (proxyResponse.statusCode() != 200) {
                        return sendResponse(proxyResponse, body);
                    }
                    return proxy.getTaskExecutor()
                            .submit(() -> rewriteId(body, metadata, responseId))
                            .compose(rewritten -> {
                                if (operation == Operation.DELETE) {
                                    return proxy.getTaskExecutor().submit(() -> {
                                        proxy.getResponseMetadataService().deleteMetadata(dialResponseId);
                                        return null;
                                    }).compose(ignored -> sendResponse(proxyResponse, rewritten));
                                }
                                if (operation == Operation.GET) {
                                    ResponsesApiClient.TerminalResult terminalResult = tryParseTerminalResult(rewritten);
                                    if (terminalResult != null) {
                                        proxy.getBackgroundJobService()
                                                .tryComplete(dialResponseId, terminalResult)
                                                .onFailure(e -> log.warn("Failed to complete background job on GET {}", dialResponseId, e));
                                    }
                                }
                                return sendResponse(proxyResponse, rewritten);
                            });
                });
    }

    private Future<Void> sendResponse(ProxyResponse proxyResponse, Buffer body) {
        HttpServerResponse serverResponse = context.getResponse();
        serverResponse.setStatusCode(proxyResponse.statusCode());
        if (operation == Operation.GET) {
            // after setStatusCode: the status fallback reads the client-facing code, still 200 by default before it
            GenAiTraceAttributes.setFetchResponseAttributes(context, dialResponseId);
        }
        String contentType = proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE);
        if (contentType != null) {
            serverResponse.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
        }
        serverResponse.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(body.length()));
        return serverResponse.end(body).mapEmpty();
    }

    private Buffer rewriteId(Buffer body, ResponseMetadata metadata, ResponseIdUtil.DecodedResponseId responseId) {
        if (body.length() == 0) {
            return body;
        }
        JsonNode tree = JsonUtil.tryParse(body.getBytes());
        if (!(tree instanceof ObjectNode object)) {
            return body;
        }
        if (EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            EncryptedContentAffinityUtil.wrapOutputArray(object.path("output"), responseId.upstreamId(), responseId.deploymentName());
        }
        JsonNode idNode = object.path("id");
        if (idNode.isTextual() && responseId.originalId().equals(idNode.asText())) {
            object.put("id", dialResponseId);
        }
        if (metadata.getRouter() != null) {
            RouterModelFn.rewrite(object, metadata.getRouter());
        }
        return Buffer.buffer(JsonUtil.serialize(object));
    }

    private ResponsesApiClient.TerminalResult tryParseTerminalResult(Buffer body) {
        try {
            return ResponsesApiClient.parseTerminalBody(body);
        } catch (Exception e) {
            log.warn("Failed to extract terminal result for background job {} on GET", dialResponseId, e);
            return null;
        }
    }

    private Future<Void> collectAndForwardStreaming(ProxyResponse proxyResponse, ResponseMetadata metadata, ResponseIdUtil.DecodedResponseId responseId) {
        CollectResponsesApiOutputAttachmentsFn attachmentsFn = new CollectResponsesApiOutputAttachmentsFn(proxy, context);
        EncryptedContentWrapFn wrapFn = new EncryptedContentWrapFn(proxy, context, dialResponseId, responseId);
        BufferingReadStream responseStream = new BufferingReadStream(
                proxyResponse,
                ProxyUtil.contentLength(proxyResponse, 1024),
                new ResponsesSseListener(RouterModelFn.withRouterModel(proxy, context, metadata.getRouter(), List.of(wrapFn, attachmentsFn))));

        HttpServerResponse response = context.getResponse();
        ProxyUtil.handleChunkedResponse(response, proxyResponse);

        return responseStream.pipe()
                .endOnFailure(false)
                .endOnSuccess(false)
                .to(response)
                .onSuccess(ignored -> {
                    // GET only, by the branch that got here
                    GenAiTraceAttributes.setFetchResponseAttributes(context, dialResponseId);
                    responseStream.end(response);
                })
                .onFailure(error -> {
                    response.reset();
                    // tells a plugin that its answer is no longer read; an HTTP answer is left to the connection
                    proxyResponse.discard();
                    log.warn("Can't send streaming response to client. Error:", error);
                })
                .mapEmpty();
    }

    @SneakyThrows
    private static HttpException notFoundException(String dialResponseId) {
        ErrorData response = new ErrorData();
        String errorMessage = "Response with id '%s' not found.".formatted(dialResponseId);
        response.getError().setMessage(errorMessage);
        response.getError().setDisplayMessage(errorMessage);
        response.getError().setType("invalid_request_error");
        return new HttpException(HttpStatus.NOT_FOUND, ProxyUtil.MAPPER.writeValueAsString(response));
    }

    @RequiredArgsConstructor
    public enum Operation {
        GET(HttpMethod.GET, InterfacePathMapping.GET_OPENAI_RESPONSES_BY_ID),
        CANCEL(HttpMethod.POST, InterfacePathMapping.POST_OPENAI_RESPONSES_CANCEL),
        DELETE(HttpMethod.DELETE, InterfacePathMapping.DELETE_OPENAI_RESPONSES_BY_ID);

        private final HttpMethod method;
        private final InterfacePathMapping pathMapping;
    }
}
