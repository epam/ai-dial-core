package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiHeader;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiParameter;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.openapi.annotations.OpenApiDescriptions;
import com.epam.aidial.core.openapi.annotations.ParameterIn;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.jsonrpc.domain.ErrorMessage;
import com.epam.aidial.core.server.jsonrpc.domain.RpcRequest;
import com.epam.aidial.core.server.jsonrpc.domain.RpcResponse;
import com.epam.aidial.core.server.log.ResourceDependencyAuditLog;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.service.HeartbeatService;
import com.epam.aidial.core.server.service.PermissionDeniedException;
import com.epam.aidial.core.server.service.ResourceConsentDeclineService;
import com.epam.aidial.core.server.service.clientchannel.ClientChannelService;
import com.epam.aidial.core.server.service.clientchannel.RpcResponseTopic;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.databind.node.ValueNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.mutable.MutableObject;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.annotation.Nullable;

@Slf4j
public class ClientChannelController {

    private static final TypeReference<List<RpcRequest>> REQ_BATCH_REF = new TypeReference<>() {
        @Override
        public Type getType() {
            return super.getType();
        }
    };

    private static final String RESOURCE_CONSENT_METHOD = "resource/consent";
    private static final String QUESTION_ID = "resource-consent";
    private static final String QUESTION_NOT_ALLOWED =
            "resource/consent is allowed only for an application called on behalf of a user in a chat with a client channel, "
                    + "which the user can consent to";

    private final ProxyContext context;
    private final AsyncTaskExecutor taskExecutor;
    private final ClientChannelService clientChannelService;
    private final ResourceConsentDeclineService resourceConsentDeclineService;
    private final AccessService accessService;
    private final HeartbeatService heartbeatService;

    public ClientChannelController(ProxyContext context) {
        this.context = context;
        Proxy proxy = context.getProxy();
        this.taskExecutor = proxy.getTaskExecutor();
        this.clientChannelService = proxy.getClientChannelService();
        this.resourceConsentDeclineService = proxy.getResourceConsentDeclineService();
        this.accessService = proxy.getAccessService();
        this.heartbeatService = proxy.getHeartbeatService();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/client-channel/subscribe",
            operationId = "subscribeClientChannel",
            contentType = "text/event-stream",
            tags = {"Client channel"},
            parameters = {
                    @ApiParameter(name = Proxy.HEADER_CLIENT_CHANNEL_ID, in = ParameterIn.HEADER,
                            description = OpenApiDescriptions.CLIENT_CHANNEL_ID_RECONNECT)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", body = @ApiSchema(implementation = String.class), contentTypes = {"text/event-stream"},
                            headers = {
                                    @ApiHeader(name = Proxy.HEADER_CLIENT_CHANNEL_ID, description = "Channel ID for reconnection", required = true)
                            }),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> subscribe() {
        HttpServerResponse response = context.getResponse();
        Consumer<RpcRequest> subscriber = rpcRequest -> sendMessage(response, rpcRequest);
        MutableObject<String> channelIdRef = new MutableObject<>();
        taskExecutor.submit(() -> {
            String channelId =  context.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID);
            if (channelId == null) {
                channelId = clientChannelService.createChannel(context);
                response.putHeader(Proxy.HEADER_CLIENT_CHANNEL_ID, channelId);
            }
            channelIdRef.setValue(channelId);
            log.info("Client subscribes on channel {}. User {}. Project {}",
                    channelId, context.getUserId(), context.getProject());
            return clientChannelService.subscribe(channelId, subscriber, context);
        }).onSuccess(subscription -> {

            Runnable heartbeat = () -> sendHeartbeat(response);
            heartbeatService.subscribe(heartbeat);
            setupEventStreamResponse(response);

            response.closeHandler(event -> {
                log.debug("Client closes channel {}. User {}. Project {}",
                        channelIdRef.get(), context.getUserId(), context.getProject());
                heartbeatService.unsubscribe(heartbeat);
                subscription.close();
            });
        }).onFailure(this::handleServiceError);
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/client-channel/report",
            operationId = "reportClientChannel",
            requestBody = @ApiSchema(implementation = RpcResponse.class),
            tags = {"Client channel"},
            parameters = {
                    @ApiParameter(name = Proxy.HEADER_CLIENT_CHANNEL_ID, in = ParameterIn.HEADER, required = true,
                            description = OpenApiDescriptions.CLIENT_CHANNEL_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> report() {
        String channelId = context.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID);
        if (channelId == null) {
            context.respond(HttpStatus.BAD_REQUEST, "Channel ID is missed");
            return Future.succeededFuture();
        }
        context.getRequest()
                .body()
                .compose(json -> {
                    RpcResponse response = ProxyUtil.convertToObject(json, RpcResponse.class);
                    return taskExecutor.submit(() -> {
                        log.debug("Client reports response {}  to channel {}. User {}. Project {}",
                                response.getId().asText(), channelId, context.getUserId(), context.getProject());
                        clientChannelService.report(channelId, response, context);
                        return null;
                    });
                }).onSuccess(ignored -> context.respond(HttpStatus.OK)).onFailure(this::handleServiceError);
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/client-channel/unsubscribe",
            operationId = "unsubscribeClientChannel",
            tags = {"Client channel"},
            parameters = {
                    @ApiParameter(name = Proxy.HEADER_CLIENT_CHANNEL_ID, in = ParameterIn.HEADER, required = true,
                            description = OpenApiDescriptions.CLIENT_CHANNEL_ID)
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success"),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 404),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> unsubscribe() {
        String channelId = context.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID);
        if (channelId == null) {
            context.respond(HttpStatus.BAD_REQUEST, "Channel ID is missed");
            return Future.succeededFuture();
        }
        taskExecutor.submit(() -> clientChannelService.deleteChannel(channelId, context))
                .onSuccess(deleted -> {
                    log.info("Client unsubscribes on channel {}. User {}. Project {}",
                            channelId, context.getUserId(), context.getProject());
                    if (deleted) {
                        context.respond(HttpStatus.OK);
                    } else {
                        context.respond(HttpStatus.NOT_FOUND, "Channel is not found");
                    }
                })
                .onFailure(this::handleServiceError);
        return Future.succeededFuture();
    }

    @ApiOperation(
            method = "POST",
            path = "/v1/ops/client-channel/interact",
            operationId = "interactClientChannel",
            requestBody = @ApiSchema(oneOf = {RpcRequest.class, RpcRequest[].class}),
            contentType = "application/json",

            tags = {"Client channel"},
            parameters = {
                    @ApiParameter(name = Proxy.HEADER_CLIENT_CHANNEL_ID, in = ParameterIn.HEADER, required = false,
                            description = OpenApiDescriptions.CLIENT_CHANNEL_ID + ". Ignored for `resource/consent` sent with a per-request key: "
                                    + "the channel of the key is used")
            },
            responses = {
                    @ApiResponse(code = 200, description = "Success", contentTypes = "text/event-stream", body = @ApiSchema(implementation = String.class)),
                    @ApiResponse(code = 400),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            }
    )
    public Future<?> interact() {
        HttpServerResponse response = context.getResponse();
        setupEventStreamResponse(response);
        String channelId = context.getRequest().getHeader(Proxy.HEADER_CLIENT_CHANNEL_ID);
        // a question of resource/consent goes to the channel of the key, whatever the header
        if (channelId == null && context.getApiKeyData().getClientChannelId() == null) {
            handleRpcError(new HttpException(HttpStatus.BAD_REQUEST, "Channel ID is missed"), null);
            return Future.succeededFuture();
        }
        MutableObject<String> effectiveChannelIdRef = new MutableObject<>(channelId);
        context.getRequest()
                .body()
                .compose(json -> createResponseSubscriptions(channelId, json, effectiveChannelIdRef))
                .onSuccess(interaction -> {
                    Runnable heartbeat = () -> sendHeartbeat(response);
                    heartbeatService.subscribe(heartbeat);
                    response.closeHandler(event -> {
                        log.debug("Deployment closes channel {}. User {}. Project {}",
                                interaction.channelId(), context.getUserId(), context.getProject());
                        heartbeatService.unsubscribe(heartbeat);
                        for (RpcResponseTopic.RpcResponseSubscription subscription : interaction.subscriptions()) {
                            subscription.close();
                        }
                    });
                })
                .onFailure(error -> handleRpcError(error, effectiveChannelIdRef.get()));

        return Future.succeededFuture();
    }

    private static void setupEventStreamResponse(HttpServerResponse response) {
        response.setChunked(true)
                .setStatusCode(200)
                .putHeader(HttpHeaders.CONTENT_TYPE, "text/event-stream")
                .write(""); // to force writing header
    }

    /**
     * @param channelId the channel the request went to: the header's, or for a question the key's
     */
    private record Interaction(@Nullable String channelId, List<RpcResponseTopic.RpcResponseSubscription> subscriptions) {
    }

    private Future<Interaction> createResponseSubscriptions(@Nullable String headerChannelId, Buffer json, MutableObject<String> effectiveChannelIdRef) {
        RpcResponseSubscriber subscriber;
        try {
            subscriber = parseRpcRequest(json, headerChannelId);
        } catch (RpcParsingException e) {
            return sendRejection(e, headerChannelId);
        }
        if (subscriber.ready()) {
            subscriber.sendResponse();
            return Future.succeededFuture(new Interaction(headerChannelId, List.of()));
        }
        String channelId = subscriber.isQuestion() ? context.getApiKeyData().getClientChannelId() : headerChannelId;
        effectiveChannelIdRef.setValue(channelId);
        if (channelId == null) {
            return Future.failedFuture(new HttpException(HttpStatus.BAD_REQUEST, "Channel ID is missed"));
        }
        return taskExecutor.submit(() -> new Interaction(channelId, subscriber.isQuestion()
                        ? askQuestion(channelId, subscriber)
                        : clientChannelService.interact(channelId, subscriber.requestsToBeSent, subscriber, context)))
                .recover(error -> error instanceof RpcParsingException e ? sendRejection(e, channelId) : Future.failedFuture(error));
    }

    private Future<Interaction> sendRejection(RpcParsingException e, @Nullable String channelId) {
        sendMessage(context.getResponse(), new RpcResponse(e.errorMessage));
        return Future.succeededFuture(new Interaction(channelId, List.of()));
    }

    /** Runs off the event loop: reads the application, the user's star, the user's No and the channel. */
    private List<RpcResponseTopic.RpcResponseSubscription> askQuestion(String channelId, RpcResponseSubscriber subscriber) {
        ApiKeyData key = context.getApiKeyData();
        String applicationId = key.getSourceDeployment();
        if (!accessService.isStarWidenableByConsent(context)) {
            throw rejectQuestion(QUESTION_NOT_ALLOWED);
        }
        if (resourceConsentDeclineService.isDeclined(context, applicationId)) {
            ResourceDependencyAuditLog.consentAsked(context, applicationId, "DENIED");
            subscriber.answerDenied();
            return List.of();
        }
        List<RpcResponseTopic.RpcResponseSubscription> subscriptions =
                clientChannelService.ask(channelId, subscriber.requestsToBeSent.getFirst(), subscriber.questionIdPrefix, subscriber, context);
        ResourceDependencyAuditLog.consentAsked(context, applicationId, "ASKED");
        return subscriptions;
    }

    private RpcResponseSubscriber parseRpcRequest(Buffer buffer, @Nullable String channelId) {
        JsonNode root;
        try {
            String text = buffer.toString(StandardCharsets.UTF_8);
            root = ProxyUtil.MAPPER.readTree(text);
            String prefix = getRequestIdPrefix();
            log.info("Deployment {} sends request to channel {}. User {}. Project {}", prefix,
                    channelId, context.getUserId(), context.getProject());
            HttpServerResponse response = context.getResponse();
            String sourceDeployment = context.getSourceDeployment();
            if (root.isArray()) {
                List<RpcRequest> requests = ProxyUtil.MAPPER.treeToValue(root, REQ_BATCH_REF);
                if (requests.stream().anyMatch(ClientChannelController::isQuestion)) {
                    throw rejectQuestion("resource/consent is not allowed in a batch");
                }
                return new RpcResponseSubscriber(response, sourceDeployment, requests, true, prefix, null);
            } else {
                RpcRequest request = ProxyUtil.MAPPER.treeToValue(root, RpcRequest.class);
                return new RpcResponseSubscriber(response, sourceDeployment, List.of(request), false, prefix,
                        isQuestion(request) ? buildQuestionParams(request) : null);
            }
        } catch (RpcParsingException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Unable to parse RPC request", e);
            ErrorMessage message = new ErrorMessage(-32700, "Parse error", null);
            throw new RpcParsingException(message);
        }
    }

    private static boolean isQuestion(RpcRequest request) {
        return RESOURCE_CONSENT_METHOD.equals(request.getMethod());
    }

    /** The params of the question Core asks for the application of the key; the request's own params are dropped. */
    private JsonNode buildQuestionParams(RpcRequest request) {
        if (!AccessService.isConsentAsker(context)) {
            throw rejectQuestion(QUESTION_NOT_ALLOWED);
        }
        if (request.getId().isNull()) {
            throw rejectQuestion("resource/consent needs an id");
        }
        ApiKeyData key = context.getApiKeyData();
        ObjectNode params = ProxyUtil.MAPPER.createObjectNode();
        params.put("application", key.resolveConsentApplicationId());
        ArrayNode path = params.putArray("path");
        key.getExecutionPath().forEach(path::add);
        return params;
    }

    private static RpcParsingException rejectQuestion(String message) {
        return new RpcParsingException(new ErrorMessage(-32000, message, null));
    }

    private String getRequestIdPrefix() {
        String requester = context.getSourceDeployment();
        if (requester == null) {
            if (context.getUserId() != null) {
                return context.getUserId();
            } else {
                return context.getProject();
            }
        }
        return requester;
    }

    /**
     * The subscriber is shared for multiple Redis topic listeners. The listeners handle messages from Redis topic RPC Responses.
     * The subscriber waits for all requests receive responses in a batch request.
     */
    private static class RpcResponseSubscriber implements Consumer<RpcResponse> {
        final Map<String, ValueNode> compositeToOriginalRequestId = new HashMap<>();
        final List<RpcResponse> responses = new ArrayList<>();
        final List<RpcRequest> requestsToBeSent = new ArrayList<>();
        final boolean isBatch;
        private final HttpServerResponse response;
        private final String sourceDeployment;
        // the id of the question under the application, fresh for each question, when the only request is a resource/consent
        private final String questionIdPrefix;
        private final String questionId;

        /**
         * @param questionParams the params Core asks the question with, when the only request is a {@code resource/consent}: it
         *                       goes under a fresh id of the application, which a question asked while it waits shares
         */
        RpcResponseSubscriber(HttpServerResponse response, String sourceDeployment, List<RpcRequest> requests,
                              boolean isBatch, String prefix, @Nullable JsonNode questionParams) {
            this.response = response;
            this.sourceDeployment = sourceDeployment;
            this.questionIdPrefix = questionParams == null ? null : prefix + "/" + QUESTION_ID + "-";
            this.questionId = questionParams == null ? null : questionIdPrefix + UUID.randomUUID().toString().replace("-", "");
            for (RpcRequest request : requests) {
                ErrorMessage error = request.validate();
                if (error != null) {
                    RpcResponse rpcResponse = new RpcResponse(error);
                    responses.add(rpcResponse);
                } else {
                    if (questionParams != null) {
                        compositeToOriginalRequestId.put(questionId, request.getId());
                        RpcRequest question = request.copyWith(questionId);
                        question.setParams(questionParams);
                        requestsToBeSent.add(question);
                    } else if (!request.getId().isNull()) {
                        String id = prefix + "/" + request.getId().asText();
                        compositeToOriginalRequestId.put(id, request.getId());
                        requestsToBeSent.add(request.copyWith(id));
                    } else {
                        requestsToBeSent.add(request);
                    }
                }
            }
            this.isBatch = isBatch;
        }

        boolean isQuestion() {
            return questionId != null;
        }

        /** The user said No to the application: the answer is at once, and nothing is asked. */
        void answerDenied() {
            RpcResponse denied = new RpcResponse();
            denied.setJsonrpc(RpcResponse.VERSION);
            denied.setId(new TextNode(questionId));
            denied.setResult("denied");
            accept(denied);
        }

        public void accept(RpcResponse response) {
            log.debug("Deployment subscriber {} received response ID {}", sourceDeployment, response.getId());
            boolean isReadyToSentResponse;
            synchronized (this) {
                ValueNode originalId = compositeToOriginalRequestId.remove(response.getId().asText());
                if (originalId == null) {
                    return;
                }
                responses.add(response.copyWith(originalId));
                isReadyToSentResponse = ready();
            }
            if (isReadyToSentResponse) {
                sendResponse();
            }
        }

        void sendResponse() {
            Object message;
            synchronized (this) {
                if (isBatch) {
                    message = responses;
                } else {
                    message = responses.getFirst();
                }
            }
            sendMessage(response, message);
            log.debug("Response was sent to deployment subscriber {}", sourceDeployment);
        }

        /**
         * Determines if the subscriber is ready to send a response.
         */
        synchronized boolean ready() {
            return compositeToOriginalRequestId.isEmpty();
        }
    }

    private static class RpcParsingException extends RuntimeException {
        private final ErrorMessage errorMessage;

        public RpcParsingException(ErrorMessage errorMessage) {
            this.errorMessage = errorMessage;
        }
    }

    private void handleServiceError(Throwable error) {
        switch (error) {
            case IllegalArgumentException ignored ->
                    context.respond(HttpStatus.BAD_REQUEST, error.getMessage());
            case PermissionDeniedException httpException ->
                    context.respond(HttpStatus.FORBIDDEN, httpException.getMessage());
            case HttpException httpException -> context.respond(httpException.getStatus(), httpException.getMessage());
            default -> context.respond(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        }
    }

    private void handleRpcError(Throwable error, @Nullable String channelId) {
        log.warn("RPC error on client-channel {} interact", channelId, error);
        ErrorMessage errorMessage = new ErrorMessage(-32000, error.getMessage(), null);
        RpcResponse message = new RpcResponse(errorMessage);
        HttpServerResponse httpServerResponse = context.getResponse();
        sendMessage(httpServerResponse, message);
    }

    private static void sendMessage(HttpServerResponse response, Object message) {
        try {
            String json = ProxyUtil.convertToString(message);
            response.write("data: " + json + "\n\n");
        } catch (Throwable e) {
            log.warn("Can't send resource event", e);
            response.reset();
        }
    }

    private static void sendHeartbeat(HttpServerResponse response) {
        try {
            response.write(": heartbeat\n\n");
        } catch (Throwable e) {
            log.warn("Can't send a heartbeat", e);
            response.reset();
        }
    }
}