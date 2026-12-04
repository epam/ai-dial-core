package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.InterfacePathMapping;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.function.AutoShareDeploymentFn;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.BaseResponseFunction;
import com.epam.aidial.core.server.function.CollectRequestStandardAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponseAttachmentsFn;
import com.epam.aidial.core.server.function.CollectResponsesApiOutputAttachmentsFn;
import com.epam.aidial.core.server.function.RouterModelFn;
import com.epam.aidial.core.server.function.enhancement.ApplyDefaultDeploymentSettingsFn;
import com.epam.aidial.core.server.function.request.RequestObject;
import com.epam.aidial.core.server.function.request.ResponsesApiRequest;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.JsonUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.server.vertx.stream.BufferingReadStream;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;

@Slf4j
public class ResponsesInterceptorController extends BaseInterceptorController {

    private final InterfacePathMapping pathMapping;
    private final String dialResponseId;
    // set once the record of the id this interceptor handed out on a create is being written: one write per create
    private boolean claimStarted;

    public ResponsesInterceptorController(Proxy proxy, ProxyContext context, int interceptorIndex) {
        super(proxy, context, interceptorIndex, defaultEnhancementFunctions(proxy, context));
        this.pathMapping = null;
        this.dialResponseId = null;
    }

    public ResponsesInterceptorController(Proxy proxy, ProxyContext context, String dialResponseId,
                                          InterfacePathMapping pathMapping, int interceptorIndex) {
        super(proxy, context, interceptorIndex, defaultEnhancementFunctions(proxy, context));
        this.pathMapping = pathMapping;
        this.dialResponseId = dialResponseId;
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
        return request;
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
        CollectResponsesApiOutputAttachmentsFn attachmentsFn = new CollectResponsesApiOutputAttachmentsFn(proxy, context);
        List<BaseResponseFunction> functions = pathMapping == null
                ? List.of(new ClaimResponseIdFn(proxy, context), attachmentsFn)
                : List.of(attachmentsFn);
        return new ResponsesSseListener(RouterModelFn.withRouterModel(proxy, context, functions));
    }

    @Override
    protected Future<Void> afterResponse(Buffer responseBody) {
        if (context.getProxyResponse().statusCode() != 200) {
            return Future.succeededFuture();
        }
        if (pathMapping == InterfacePathMapping.DELETE_OPENAI_RESPONSES_BY_ID) {
            // the hop behind deletes the record of the id it got, which is another one when this interceptor maps ids
            return proxy.getTaskExecutor().submit(() -> {
                proxy.getResponseMetadataService().deleteMetadata(dialResponseId);
                return null;
            });
        }
        if (pathMapping != null || claimStarted || isEventStreamResponse(context.getProxyResponse())) {
            return Future.succeededFuture();
        }
        JsonNode tree = JsonUtil.tryParse(responseBody.getBytes());
        JsonNode idNode = tree == null ? null : tree.path("id");
        return idNode != null && idNode.isTextual() ? claimResponseId(idNode.asText()) : Future.succeededFuture();
    }

    /**
     * Writes the record of the id this interceptor handed out, so that an item operation on it is checked before the
     * interceptor is called. An id whose record exists stays as it is when the record names the same owner and
     * deployment, as when the interceptor relays the id of the hop behind it. Any other existing record, an id that
     * cannot name a record, or a failed write fails the create, so the client never gets an id it does not own.
     */
    private Future<Void> claimResponseId(String responseId) {
        claimStarted = true;
        if (!context.isStoreResponse()) {
            return Future.succeededFuture();
        }
        if (!ResponseIdUtil.isStorableId(responseId)) {
            return Future.failedFuture(new IllegalStateException("Interceptor response id cannot name a record: " + responseId));
        }
        ResponseMetadata metadata = ResponseMetadata.builder()
                .deploymentName(context.getInitialDeployment())
                .initiatorBucket(BucketBuilder.buildInitiatorBucket(context))
                .router(context.getDecision() == null ? null : context.getDecision().getAnswerName())
                .build();
        return proxy.getTaskExecutor()
                .submit(() -> proxy.getResponseMetadataService().claimMetadata(responseId, metadata))
                .compose(claimed -> claimed
                        ? Future.<Void>succeededFuture()
                        : Future.failedFuture(new IllegalStateException("Interceptor response id has the record of another response: " + responseId)));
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

    /**
     * Writes the record on the first event that names the response, before that event reaches the client.
     */
    private class ClaimResponseIdFn extends BaseResponseFunction {

        ClaimResponseIdFn(Proxy proxy, ProxyContext context) {
            super(proxy, context);
        }

        @Override
        public Future<JsonNode> apply(JsonNode tree) {
            if (claimStarted || !(tree.get("response") instanceof ObjectNode response)
                    || !response.path("id").isTextual()) {
                return Future.succeededFuture(tree);
            }
            return claimResponseId(response.path("id").asText())
                    .onFailure(error -> {
                        log.warn("Failed to write the record of an interceptor response. Error:", error);
                        // a failed function lets the event through, so the connection is dropped to fail the create
                        context.getResponse().reset();
                    })
                    .map(tree);
        }
    }
}
