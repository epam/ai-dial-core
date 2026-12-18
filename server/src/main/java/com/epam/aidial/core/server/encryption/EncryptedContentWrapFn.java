package com.epam.aidial.core.server.encryption;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.function.BaseResponseFunction;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Stamps every encrypted content of streaming Responses API events (and reasoning ids, and the encrypted arguments of
 * function calls) with the serving upstream's config id, so a client-echoed item on a later turn can be routed back
 * to the same upstream. See {@link EncryptedContentAffinityUtil}.
 *
 * <p>One instance serves one answer, and its events arrive one at a time. The argument deltas of a call to a tool
 * with encrypted parameters are held back: in their place, one delta with the whole stamped arguments goes out just
 * before {@code response.function_call_arguments.done} (or {@code response.output_item.done} when the origin sends no
 * arguments {@code done}), so the deltas still join to the stamped arguments.
 */
public class EncryptedContentWrapFn extends BaseResponseFunction {

    private static final String DELTA = "response.function_call_arguments.delta";

    /**
     * A call whose argument deltas are held back.
     */
    private static final class HeldCall {
        // the tool's encrypted parameters
        private final Set<String> parameters;
        @Nullable
        private JsonNode lastDelta;
        private boolean flushed;

        private HeldCall(Set<String> parameters) {
            this.parameters = parameters;
        }
    }

    private final String explicitEncryptedUpstreamId;
    private final Map<String, HeldCall> heldCalls = new HashMap<>();
    private EncryptedToolParameters toolParameters;
    private boolean answerToolsRead;
    /**
     * The events to send in place of the one {@link #apply} handled last; {@code null} for that event alone.
     */
    @Nullable
    private List<JsonNode> expansion;

    /**
     * @param toolParameters the encrypted parameters of the request's tools; the answer's own {@code response.tools}
     *                       are added to them when they first arrive
     */
    public EncryptedContentWrapFn(Proxy proxy, ProxyContext context, EncryptedToolParameters toolParameters) {
        this(proxy, context, null, toolParameters);
    }

    public EncryptedContentWrapFn(Proxy proxy, ProxyContext context, String explicitEncryptedUpstreamId, EncryptedToolParameters toolParameters) {
        super(proxy, context);
        this.explicitEncryptedUpstreamId = explicitEncryptedUpstreamId;
        this.toolParameters = toolParameters;
    }

    @Override
    public Future<JsonNode> apply(JsonNode tree) {
        expansion = null;
        if (!EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            return Future.succeededFuture(tree);
        }
        String encryptedUpstreamId = explicitEncryptedUpstreamId != null
                ? explicitEncryptedUpstreamId
                : context.getUpstreamRoute().get().getId();
        String deploymentName = context.getDeployment().getName();

        if (tree.get("response") instanceof ObjectNode response) {
            // response.created/completed/...: only the output items, not the echoed request fields
            if (!answerToolsRead && response.path("tools").isArray()) {
                // the same tools come with every such event: read them once
                toolParameters = toolParameters.merge(EncryptedToolParameters.from(response.get("tools")));
                answerToolsRead = true;
            }
            EncryptedContentAffinityUtil.wrapOutputArray(response.path("output"), encryptedUpstreamId, deploymentName, toolParameters);
            return Future.succeededFuture(tree);
        }
        String type = tree.path("type").asText();
        JsonNode item = tree.path("item");
        switch (type) {
            case "response.output_item.added" -> {
                EncryptedContentAffinityUtil.wrapReasoningId(item, encryptedUpstreamId, deploymentName);
                holdArguments(tree, item);
            }
            case DELTA -> {
                HeldCall call = heldCalls.get(callKey(tree, tree.path("item_id")));
                if (call != null && !call.flushed) {
                    call.lastDelta = tree;
                    expansion = List.of();
                }
            }
            case "response.function_call_arguments.done" -> {
                HeldCall call = heldCalls.get(callKey(tree, tree.path("item_id")));
                if (call != null && !call.flushed && tree.path("arguments").isTextual() && tree instanceof ObjectNode event) {
                    event.put("arguments", EncryptedContentAffinityUtil.wrapArguments(event.path("arguments").asText(), call.parameters,
                            encryptedUpstreamId, deploymentName));
                    flush(call, tree, event.path("arguments").asText());
                }
            }
            case "response.output_item.done" -> {
                EncryptedContentAffinityUtil.wrapReasoningId(item, encryptedUpstreamId, deploymentName);
                EncryptedContentAffinityUtil.wrapArguments(item, encryptedUpstreamId, deploymentName, toolParameters);
                HeldCall call = heldCalls.remove(callKey(tree, item.path("id")));
                if (call != null && !call.flushed) {
                    flush(call, tree, item.path("arguments").asText());
                }
            }
            case "response.reasoning_summary_part.added", "response.reasoning_summary_text.delta", "response.reasoning_summary_text.done",
                    "response.reasoning_summary_part.done" -> {
                if (tree instanceof ObjectNode event) {
                    EncryptedContentAffinityUtil.wrapSseItemId(event, encryptedUpstreamId, deploymentName);
                }
            }
            default -> {
                // no id or arguments to stamp
            }
        }
        // any other place of the event: the item, a part, or a field of an event type not known yet
        EncryptedContentAffinityUtil.wrapEncryptedContent(tree, encryptedUpstreamId, deploymentName);
        return Future.succeededFuture(tree);
    }

    @Override
    public List<JsonNode> expand(JsonNode result) {
        return expansion == null ? super.expand(result) : expansion;
    }

    private void holdArguments(JsonNode event, JsonNode item) {
        Set<String> parameters = toolParameters.resolveFor(item);
        String key = callKey(event, item.path("id"));
        if (parameters.isEmpty() || key == null) {
            return;
        }
        heldCalls.put(key, new HeldCall(parameters));
        if (!item.path("arguments").asText().isEmpty() && item instanceof ObjectNode object) {
            // the whole arguments go out in the one delta
            object.put("arguments", "");
        }
    }

    /**
     * Sends, before {@code event}, one delta with the whole stamped {@code arguments}: a copy of the last held delta,
     * or a new one when none came.
     */
    private void flush(HeldCall call, JsonNode event, String arguments) {
        call.flushed = true;
        ObjectNode delta;
        if (call.lastDelta instanceof ObjectNode lastDelta) {
            delta = lastDelta.deepCopy();
        } else {
            delta = JsonNodeFactory.instance.objectNode();
            delta.put("type", DELTA);
            JsonNode itemId = event.has("item_id") ? event.get("item_id") : event.path("item").get("id");
            if (itemId != null) {
                delta.set("item_id", itemId);
            }
            if (event.has("output_index")) {
                delta.set("output_index", event.get("output_index"));
            }
        }
        delta.put("delta", arguments);
        expansion = List.of(delta, event);
    }

    /**
     * Identifies a call across its events: by {@code output_index}, which every one of them carries, or else by
     * the item id.
     */
    @Nullable
    private static String callKey(JsonNode event, JsonNode itemId) {
        if (event.path("output_index").canConvertToInt()) {
            return "#" + event.path("output_index").asInt();
        }
        return itemId.isTextual() ? itemId.asText() : null;
    }
}
