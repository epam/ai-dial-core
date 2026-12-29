package com.epam.aidial.core.server.controller.anthropic;

import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.controller.BaseInterceptorController;
import com.epam.aidial.core.server.function.AutoShareDeploymentFn;
import com.epam.aidial.core.server.function.CollectRequestStandardAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.request.MessagesApiRequest;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.proxy.ProxyRequest;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * The pass of {@code POST /anthropic/v1/messages} or its {@code count_tokens} that forwards to an interceptor's
 * {@code anthropicMessages} interface, on the path it came in on.
 */
class MessagesInterceptorController extends BaseInterceptorController {

    MessagesInterceptorController(Proxy proxy, ProxyContext context, int interceptorIndex) {
        super(proxy, context, interceptorIndex, List.of(
                new ApplyDefaultDeploymentSettingsFn(proxy, context, InterfaceType.ANTHROPIC_MESSAGES),
                new CollectRequestStandardAttachmentsFn(proxy, context),
                new AutoShareDeploymentFn(proxy, context)));
    }

    @Override
    protected RequestObject parseRequest(Buffer body) throws IOException {
        return new MessagesApiRequest(parseObject(body));
    }

    @Override
    protected String buildUri(ProxyContext context) {
        HttpServerRequest request = context.getRequest();
        return DeploymentEndpointUtil.resolveRequestUri(context.getDeployment(), InterfaceType.ANTHROPIC_MESSAGES,
                context.getConfig().getTranslators(), request.path(), request.query());
    }

    @Override
    protected CollectResponseAttachmentsFn createAttachmentFn(Proxy proxy, ProxyContext context) {
        return new NoAttachmentsFn(proxy, context);
    }

    @Override
    protected BufferingReadStream.BaseEventListener createListener(Proxy proxy, ProxyContext context) {
        return new MessagesSseListener(RouterModelFn.withRouterModel(proxy, context, List.of()));
    }

    @Override
    protected InterfaceType interfaceType() {
        return InterfaceType.ANTHROPIC_MESSAGES;
    }

    // an interceptor's answer must not pass as Core's own no-budget refusal to an alias pass
    @Override
    protected void removeCoreHeaders(MultiMap headers) {
        headers.remove(Proxy.HEADER_DIAL_REFUSAL);
    }

    // Claude Code may send its DIAL API key as a bearer token; the interceptor calls back with the per-request key
    @Override
    protected void enrichProxyRequestHeaders(ProxyRequest proxyRequest) {
        if (!context.getDeployment().isForwardAuthToken()) {
            proxyRequest.headers().remove(HttpHeaders.AUTHORIZATION);
        }
    }

    /**
     * An Anthropic message names no DIAL attachments, so the deployment's own pass collects none either.
     */
    private static final class NoAttachmentsFn extends CollectResponseAttachmentsFn {

        NoAttachmentsFn(Proxy proxy, ProxyContext context) {
            super(proxy, context);
        }

        @Override
        protected Set<String> collectAttachments(ObjectNode tree) {
            return Set.of();
        }
    }
}
