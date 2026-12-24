package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ErrorData;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

@Slf4j
public abstract class BaseInterceptorController extends BaseDeploymentPostController {

    private final List<BaseRequestFunction<RequestObject>> enhancementFunctions;
    private final int interceptorIndex;

    protected BaseInterceptorController(Proxy proxy, ProxyContext context, int interceptorIndex,
            List<BaseRequestFunction<RequestObject>> enhancementFunctions) {
        super(proxy, context);
        this.enhancementFunctions = enhancementFunctions;
        this.interceptorIndex = interceptorIndex;
    }

    protected abstract RequestObject parseRequest(Buffer body) throws IOException;

    /**
     * The request's body as a JSON object: the tree of an in-process call's pass while it has no body, otherwise
     * {@code body} parsed.
     */
    protected ObjectNode parseObject(Buffer body) throws IOException {
        ObjectNode tree = context.getCallTree();
        return tree == null ? ProxyUtil.parseObject(body) : tree;
    }

    protected abstract String buildUri(ProxyContext context);

    protected abstract CollectResponseAttachmentsFn createAttachmentFn(Proxy proxy, ProxyContext context);

    protected abstract BufferingReadStream.BaseEventListener createListener(Proxy proxy, ProxyContext context);

    /**
     * Removes from the interceptor's answer the headers that only Core may set on this route.
     */
    protected void removeCoreHeaders(MultiMap headers) {
        // none by default
    }

    public Future<?> handle() {
        List<String> interceptors = context.getInterceptors();
        String interceptorName = interceptors.get(interceptorIndex);
        Interceptor interceptor = context.getConfig().getInterceptors().get(interceptorName);
        if (interceptor == null) {
            log.warn("Interceptor is not found: {}", interceptorName);
            return respond(HttpStatus.NOT_FOUND, "Interceptor is not found");
        }
        if (DeploymentEndpointUtil.resolveServingEndpoint(interceptor, interfaceType(), context.getConfig().getTranslators()) == null) {
            // it declares the interface but nothing serves it, e.g. a translator that is not registered: fail, never bypass it
            log.warn("Interceptor {} has nothing serving {}", interceptorName, interfaceType().getValue());
            return respond(HttpStatus.SERVICE_UNAVAILABLE, "Interceptor is not available");
        }
        context.setTraceOperation("Send request to %s interceptor".formatted(interceptorName));
        // read while the pass still holds what the client called: once it serves the interceptor, the interceptor comes first
        String rootDeployment = ApiKeyData.resolveRootDeployment(context);
        // the router's pick of the deployment the chain is in front of, which an interceptor has none of
        RouterDecision.Selection selection = ApiKeyData.resolveSelection(context);
        context.setDeployment(interceptor);
        ApiKeyData proxyApiKeyData = new ApiKeyData();
        proxyApiKeyData.setInterceptorIndex(interceptorIndex);
        proxyApiKeyData.setInterceptors(interceptors);
        proxyApiKeyData.setInitialDeployment(context.getInitialDeployment());
        proxyApiKeyData.setInitialDeploymentApi(interfaceType().getValue());
        proxyApiKeyData.setSelection(selection);
        context.setProxyApiKeyData(proxyApiKeyData);
        ApiKeyData.initFromContext(proxyApiKeyData, context);
        proxyApiKeyData.setRootDeployment(rootDeployment);

        log.info("Received request from client. Deployment: {}. Headers: {}",
                context.getDeployment().getName(),
                context.getRequest().headers().size());

        return proxy.getTokenStatsTracker().startSpan(context).map(ignore -> {
            // the key is minted before the span starts, which can find the pass secured (a secured pass below its caller)
            proxyApiKeyData.setAnalyticsSecured(context.isAnalyticsSecured());
            // an in-process call's pass has its tree instead of a body until the chain below serialises it
            Future<Buffer> body = context.getRequestBody() == null && context.getCallTree() == null
                    ? context.getRequest().body()
                    .onSuccess(context::setRequestBodyWithTimestamp)
                    .onFailure(this::handleRequestBodyError)
                    : Future.succeededFuture(context.getRequestBody());
            body.compose(requestBody ->
                    proxy.getTaskExecutor().submit(() -> {
                        handleRequestBody(requestBody);
                        return null;
                    }).onFailure(this::handleError));
            return null;
        });
    }

    @Override
    protected boolean isErrorRowAllowed() {
        return false;
    }

    private void handleError(Throwable error) {
        log.error("Can't handle request. Error: {}", error.getMessage());
        respond(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @VisibleForTesting
    void handleRequestBody(Buffer requestBody) {
        try {
            RequestObject request = parseRequest(requestBody);
            if (request != null) {
                context.setStreamingRequest(request.isStreaming());
                setProcessedRequestBody(request, ProxyUtil.processChain(request, enhancementFunctions), interfaceType());
            }
            Duration ttl = apiKeyTtl(request);
            if (ttl == null) {
                proxy.getApiKeyStore().assignPerRequestApiKey(context.getProxyApiKeyData());
            } else {
                proxy.getApiKeyStore().assignPerRequestApiKey(context.getProxyApiKeyData(), ttl);
            }
        } catch (Throwable e) {
            if (e instanceof HttpException httpException) {
                respond(httpException.getStatus(), httpException.getMessage());
            } else {
                respond(HttpStatus.BAD_REQUEST);
            }
            log.warn("Can't process JSON request body.  Error:", e);
            return;
        }
        sendRequest();
    }

    private void sendRequest() {
        String uri = buildUri(context);
        String plugin = DeploymentEndpointUtil.resolvePlugin(context.getDeployment(), interfaceType(), context.getConfig().getTranslators());
        createProxyRequest(uri, plugin)
                .onSuccess(this::handleProxyRequest)
                .onFailure(this::handleProxyConnectionError);
    }

    protected Duration apiKeyTtl(RequestObject request) {
        return null;
    }

    private void handleProxyRequest(ProxyRequest proxyRequest) {
        log.info("Connected to interceptor. Deployment: {}. Address: {}",
                context.getDeployment().getName(), proxyRequest.remoteAddress());

        HttpServerRequest request = context.getRequest();
        context.setProxyRequest(proxyRequest);
        context.setProxyConnectTimestamp(System.currentTimeMillis());

        ProxyUtil.copyHeaders(request.headers(), proxyRequest.headers());

        ApiKeyData proxyApiKeyData = context.getProxyApiKeyData();
        proxyRequest.headers().add(Proxy.HEADER_API_KEY, proxyApiKeyData.getPerRequestKey());

        proxyRequest.putHeader(Proxy.HEADER_DEPLOYMENT_ID, context.getInitialDeployment());

        enrichProxyRequestHeaders(proxyRequest);

        Buffer requestBody = context.getRequestBody();
        proxyRequest.putHeader(HttpHeaders.CONTENT_LENGTH, Integer.toString(requestBody.length()));

        proxyRequest.send(requestBody)
                .onSuccess(this::handleProxyResponse)
                .onFailure(this::handleProxyResponseError);
    }

    /**
     * Called when proxy failed to receive response header from origin.
     * Netty may reject a malformed interceptor 4xx (e.g. Content-Length together with
     * Transfer-Encoding, RFC 9112 §6.2). Do not leave the client stream open.
     */
    @VisibleForTesting
    void handleProxyResponseError(Throwable error) {
        ProxyRequest proxyRequest = context.getProxyRequest();
        // N/A: send() has not set proxyRequest yet (tests / call before connect).
        log.warn("Proxy failed to receive response header from origin. Address: {}. Error:",
                proxyRequest == null ? "N/A" : proxyRequest.remoteAddress(),
                error);
        if (proxyRequest != null) {
            proxyRequest.reset();
        }
        ErrorData response = new ErrorData();
        response.getError().setCode(String.valueOf(HttpStatus.BAD_GATEWAY));
        String message = "Failed to receive response header from interceptor";
        response.getError().setMessage(message);
        response.getError().setDisplayMessage(message);
        respond(HttpStatus.BAD_GATEWAY, response);
    }

    private void handleProxyResponse(ProxyResponse proxyResponse) {
        log.info("Received header from origin. Endpoint: {}. Status: {}. Headers: {}",
                context.getProxyRequestUri(), proxyResponse.statusCode(), proxyResponse.headers().size());

        BufferingReadStream responseStream = createResponseStream(proxyResponse, () -> createListener(proxy, context));

        context.setProxyResponse(proxyResponse);
        context.setProxyResponseTimestamp(System.currentTimeMillis());

        HttpServerResponse response = context.getResponse();
        ProxyUtil.handleChunkedResponse(response, proxyResponse);
        removeCoreHeaders(response.headers());

        responseStream.pipe()
                .endOnFailure(false)
                .endOnSuccess(false)
                .to(response)
                .onSuccess(ignore -> handleResponse(responseStream))
                .onFailure(this::handleResponseError);
    }

    private void handleResponse(BufferingReadStream responseStream) {
        Buffer responseBody = responseStream.getContent();
        afterResponse(responseBody)
                .onSuccess(ignored -> collectResponseAttachments(responseBody, createAttachmentFn(proxy, context)).onComplete(result -> {
                    if (result.failed()) {
                        log.warn("Failed to collect attachments from response. Error:", result.cause());
                    }
                    completeProxyResponse(responseStream);
                }))
                .onFailure(this::handleResponseError);
    }

    protected Future<Void> afterResponse(Buffer responseBody) {
        return Future.succeededFuture();
    }

    private void completeProxyResponse(BufferingReadStream responseStream) {
        HttpServerResponse response = context.getResponse();
        responseStream.end(response);
        finalizeRequest();
    }

    /**
     * Called when proxy failed to send response to the client.
     */
    private void handleResponseError(Throwable error) {
        log.warn("Can't send response to client. Error:", error);

        context.getProxyRequest().reset(); // drop connection to stop origin response
        context.getResponse().reset();     // drop connection, so that partial client response won't seem complete
        finalizeRequest();
    }
}
