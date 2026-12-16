package com.epam.aidial.core.server.function;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.EncryptedArgumentsStamper;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.EncryptedToolParameters;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Stamps every encrypted content of streaming Responses API events (and reasoning ids, and the encrypted arguments of
 * function calls) with the serving upstream's config id, so a client-echoed item on a later turn can be routed back
 * to the same upstream. See {@link EncryptedContentAffinityUtil}.
 *
 * <p>One instance serves one answer, and its events arrive one at a time. The argument deltas of a function call
 * are stamped as they pass, by a stamper per call kept from {@code response.output_item.added} to
 * {@code response.output_item.done}, so they concatenate to the stamped full arguments.
 */
public class EncryptedContentWrapFn extends BaseResponseFunction {

    private final String explicitEncryptedUpstreamId;
    private final Map<String, EncryptedArgumentsStamper> stampersByItemId = new HashMap<>();
    private EncryptedToolParameters toolParameters;

    /**
     * @param toolParameters the encrypted parameters of the request's tools; the answer's own {@code response.tools}
     *                       are added to them as they arrive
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
        if (!EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment())) {
            return Future.succeededFuture(tree);
        }
        String encryptedUpstreamId = explicitEncryptedUpstreamId != null
                ? explicitEncryptedUpstreamId
                : context.getUpstreamRoute().get().getId();
        String deploymentName = context.getDeployment().getName();

        if (tree.get("response") instanceof ObjectNode response) {
            // response.created/completed/...: only the output items, not the echoed request fields
            toolParameters = toolParameters.merge(EncryptedToolParameters.from(response.get("tools")));
            EncryptedContentAffinityUtil.wrapOutputArray(response.path("output"), encryptedUpstreamId, deploymentName, toolParameters);
            return Future.succeededFuture(tree);
        }
        String type = tree.path("type").asText();
        JsonNode item = tree.path("item");
        switch (type) {
            case "response.output_item.added" -> {
                EncryptedContentAffinityUtil.wrapReasoningId(item, encryptedUpstreamId, deploymentName);
                startArguments(item, encryptedUpstreamId, deploymentName);
            }
            case "response.output_item.done" -> {
                EncryptedContentAffinityUtil.wrapReasoningId(item, encryptedUpstreamId, deploymentName);
                EncryptedContentAffinityUtil.wrapArguments(item, encryptedUpstreamId, deploymentName, toolParameters);
                stampersByItemId.remove(item.path("id").asText());
            }
            case "response.function_call_arguments.delta" -> stampField(tree, "delta", stampersByItemId.get(tree.path("item_id").asText()));
            case "response.function_call_arguments.done" -> {
                EncryptedArgumentsStamper stamper = stampersByItemId.get(tree.path("item_id").asText());
                if (stamper != null) {
                    // a new stamper with the same parameters: the full text starts from the beginning
                    stampField(tree, "arguments", stamper.restart());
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

    private void startArguments(JsonNode item, String encryptedUpstreamId, String deploymentName) {
        Set<String> parameters = toolParameters.resolveFor(item);
        if (parameters.isEmpty() || !item.path("id").isTextual()) {
            return;
        }
        EncryptedArgumentsStamper stamper = new EncryptedArgumentsStamper(parameters, encryptedUpstreamId, deploymentName);
        stampersByItemId.put(item.path("id").asText(), stamper);
        // the arguments are usually empty here; any text is the start of what the deltas continue
        stampField(item, "arguments", stamper);
    }

    private static void stampField(JsonNode node, String field, EncryptedArgumentsStamper stamper) {
        if (stamper != null && node.path(field).isTextual() && node instanceof ObjectNode object) {
            object.put(field, stamper.stamp(object.path(field).asText()));
        }
    }
}
