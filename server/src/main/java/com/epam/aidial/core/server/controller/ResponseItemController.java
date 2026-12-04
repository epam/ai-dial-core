package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfacePathMapping;
import com.epam.aidial.core.config.InterfaceType;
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
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ErrorData;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.function.CollectResponsesApiOutputAttachmentsFn;
import com.epam.aidial.core.server.function.EncryptedContentWrapFn;
import com.epam.aidial.core.server.function.ReplaceResponseIdFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.proxy.ProxyResponse;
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
        if (!context.getResponse().ended()) {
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
        // reads nothing for an id that is not a response id of Core, so such an id never reaches storage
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
        // a response stored by an alias is read through its pass, which forwards to the response its target pass stored
        Deployment deployment = proxy.getDeploymentService().findCallableDeployment(context, metadata.getDeploymentName());
        if (DeploymentEndpointUtil.resolveServingEndpoint(deployment, InterfaceType.OPENAI_RESPONSES,
                context.getConfig().getTranslators()) == null) {
            throw new HttpException(HttpStatus.SERVICE_UNAVAILABLE, "Deployment for response_id does not support Responses API");
        }
        context.setDeployment(deployment);
        return metadata;
    }

    private Future<Void> dispatch(ResponseMetadata metadata) {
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
            context.setInterceptors(proxy.getDeploymentService().getInterceptors(context, deployment));
            if (context.hasNextInterceptor()) {
                context.setInitialDeployment(deployment.getName());
                return handleInterceptor(0);
            }
        }

        return forwardToUpstream(metadata, deployment);
    }

    private Future<Void> handleInterceptor(int interceptorIndex) {
        return new ResponsesInterceptorController(proxy, context, dialResponseId, operation.pathMapping, interceptorIndex).handle().mapEmpty();
    }

    private Future<Void> forwardToUpstream(ResponseMetadata metadata, Deployment deployment) {
        ResponseIdUtil.ResponseIdParts idParts = ResponseIdUtil.unwrapResponseId(dialResponseId);
        if (idParts == null) {
            return Future.failedFuture(notFoundException(dialResponseId));
        }
        // pinned only to a configured upstream: an id without one, or a deployment that no longer has any, balances
        String pinnedUpstreamId = EncryptedContentAffinityUtil.hasConfiguredUpstreams(deployment) ? idParts.upstreamId() : null;
        return proxy.getTaskExecutor().submit(() -> {
            UpstreamRoute upstreamRoute = proxy.getUpstreamRouteProvider()
                    .get(deployment,
                            null,
                            dep -> DeploymentEndpointUtil.resolveServingEndpoint(dep, InterfaceType.OPENAI_RESPONSES,
                                    context.getConfig().getTranslators()),
                            pinnedUpstreamId);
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
                    context.getConfig().getTranslators(), operation.pathMapping, idParts.originResponseId(),
                    context.getRequest().query());
            return sendRequest(metadata, idParts.originResponseId(), targetUrl, context.getUpstreamRoute().get(),
                    context.getProxyApiKeyData().getPerRequestKey());
        })
        .eventually(this::finalizeRequest);
    }

    private Future<Void> sendRequest(ResponseMetadata metadata, String originResponseId, String targetUrl, Upstream upstream,
                                     String perRequestKey) {
        return proxy.getResponsesApiClient().send(targetUrl, operation.method, context.getDeployment().getName(), upstream, perRequestKey, context)
                .compose(response -> {
                    context.setProxyResponse(response);
                    String contentType = response.getHeader(HttpHeaders.CONTENT_TYPE);
                    if (operation == Operation.GET
                            && Strings.CI.contains(contentType, Proxy.HEADER_CONTENT_TYPE_TEXT_EVENT_STREAM)) {
                        return collectAndForwardStreaming(response, metadata, originResponseId);
                    }
                    return collectAndForward(response, metadata, originResponseId);
                });
    }

    private Future<Void> collectAndForward(ProxyResponse proxyResponse, ResponseMetadata metadata, String originResponseId) {
        return proxyResponse.body()
                .compose(body -> {
                    if (proxyResponse.statusCode() != 200) {
                        return sendResponse(proxyResponse, body);
                    }
                    return proxy.getTaskExecutor()
                            .submit(() -> rewriteId(body, metadata, originResponseId))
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

    private Buffer rewriteId(Buffer body, ResponseMetadata metadata, String originResponseId) {
        if (body.length() == 0) {
            return body;
        }
        JsonNode tree = JsonUtil.tryParse(body.getBytes());
        if (!(tree instanceof ObjectNode object)) {
            return body;
        }
        if (EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            EncryptedContentAffinityUtil.wrapOutputArray(object.path("output"), context.getUpstreamRoute().get().getId(),
                    metadata.getDeploymentName());
        }
        JsonNode idNode = object.path("id");
        if (idNode.isTextual() && originResponseId.equals(idNode.asText())) {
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

    private Future<Void> collectAndForwardStreaming(ProxyResponse proxyResponse, ResponseMetadata metadata, String originResponseId) {
        CollectResponsesApiOutputAttachmentsFn attachmentsFn = new CollectResponsesApiOutputAttachmentsFn(proxy, context);
        ReplaceResponseIdFn replaceIdFn = new ReplaceResponseIdFn(proxy, context, dialResponseId, originResponseId);
        EncryptedContentWrapFn wrapFn = new EncryptedContentWrapFn(proxy, context);
        BufferingReadStream responseStream = new BufferingReadStream(
                proxyResponse,
                ProxyUtil.contentLength(proxyResponse, 1024),
                new ResponsesSseListener(RouterModelFn.withRouterModel(proxy, context, metadata.getRouter(), List.of(wrapFn, attachmentsFn, replaceIdFn))));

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
