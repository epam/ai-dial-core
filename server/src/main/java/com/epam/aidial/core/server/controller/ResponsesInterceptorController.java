package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfacePathMapping;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.function.AutoShareDeploymentFn;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.CollectRequestStandardAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponsesApiOutputAttachmentsFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.SaveResponseMetadataFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.function.request.ResponsesApiRequest;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

public class ResponsesInterceptorController extends BaseInterceptorController {

    private final InterfacePathMapping pathMapping;
    private final String dialResponseId;
    private final SaveResponseMetadataFn metadataFn;

    public ResponsesInterceptorController(Proxy proxy, ProxyContext context, int interceptorIndex) {
        super(proxy, context, interceptorIndex, defaultEnhancementFunctions(proxy, context));
        this.pathMapping = null;
        this.dialResponseId = null;
        this.metadataFn = new SaveResponseMetadataFn(proxy, context, context.getInitialDeployment(), context.isStoreResponse());
    }

    public ResponsesInterceptorController(Proxy proxy, ProxyContext context, String dialResponseId,
                                          InterfacePathMapping pathMapping, int interceptorIndex) {
        super(proxy, context, interceptorIndex, defaultEnhancementFunctions(proxy, context));
        this.pathMapping = pathMapping;
        this.dialResponseId = dialResponseId;
        this.metadataFn = null;
    }

    private static List<BaseRequestFunction<RequestObject>> defaultEnhancementFunctions(Proxy proxy, ProxyContext context) {
        return List.of(
                new ApplyDefaultDeploymentSettingsFn(proxy, context, InterfaceType.OPENAI_RESPONSES),
                new CollectRequestStandardAttachmentsFn(proxy, context),
                new AutoShareDeploymentFn(proxy, context));
    }

    @Override
    protected RequestObject parseRequest(Buffer body) throws IOException {
        if (pathMapping != null) {
            return null;
        }
        ResponsesApiRequest request = new ResponsesApiRequest(parseObject(body));
        context.setStoreResponse(request.isStore());
        context.setBackgroundJob(request.isBackground());
        return request;
    }

    @Override
    protected Duration apiKeyTtl(RequestObject request) {
        return request != null && request.isBackground()
                ? Duration.ofMillis(proxy.getBackgroundJobService().getJobTtlMs()) : null;
    }

    // an interceptor speaks the DIAL Responses API, so an item hop renders {id} with the dial response id
    @Override
    protected String buildUri(ProxyContext context) {
        Deployment deployment = context.getDeployment();
        HttpServerRequest request = context.getRequest();
        if (pathMapping == null) {
            return DeploymentEndpointUtil.resolveRequestUri(deployment, InterfaceType.OPENAI_RESPONSES,
                    context.getConfig().getTranslators(), request.path(), request.query());
        }
        return DeploymentEndpointUtil.resolveResponseItemUri(deployment, context.getConfig().getTranslators(),
                pathMapping, dialResponseId, request.query());
    }

    @Override
    protected CollectResponseAttachmentsFn createAttachmentFn(Proxy proxy, ProxyContext context) {
        return new CollectResponsesApiOutputAttachmentsFn(proxy, context);
    }

    @Override
    protected BufferingReadStream.BaseEventListener createListener(Proxy proxy, ProxyContext context) {
        return new ResponsesSseListener(RouterModelFn.withRouterModel(proxy, context, metadataFn == null || !metadataFn.isEnabled()
                ? List.of(new CollectResponsesApiOutputAttachmentsFn(proxy, context))
                : List.of(metadataFn, new CollectResponsesApiOutputAttachmentsFn(proxy, context))));
    }

    @Override
    protected Future<Void> afterResponse(Buffer responseBody) {
        if (metadataFn == null || !metadataFn.isEnabled() || context.getProxyResponse().statusCode() != 200) {
            return Future.succeededFuture();
        }
        JsonNode tree = JsonUtil.tryParse(responseBody.getBytes());
        return tree == null ? Future.succeededFuture() : metadataFn.save(tree.path("id").asText(null));
    }

    @Override
    protected InterfaceType interfaceType() {
        return InterfaceType.OPENAI_RESPONSES;
    }

    // an interceptor's answer must not pass as Core's own no-budget refusal to an alias pass
    @Override
    protected void removeCoreHeaders(MultiMap headers) {
        headers.remove(Proxy.HEADER_DIAL_REFUSAL);
    }
}
