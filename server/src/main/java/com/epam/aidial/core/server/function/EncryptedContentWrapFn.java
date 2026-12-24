package com.epam.aidial.core.server.function;

import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import lombok.Getter;

import java.util.function.Function;

/**
 * Wraps response IDs and stamps streamed encrypted content and reasoning IDs with configured upstream affinity.
 * The optional callback publishes the first response ID; persistence remains the controller's responsibility.
 */
public class EncryptedContentWrapFn extends BaseResponseFunction {
    private final String explicitUpstreamId;
    private final ResponseIdUtil.DecodedResponseId storedResponseId;
    private final Function<String, Future<Void>> onResponseIdAvailable;
    @Getter
    private String dialResponseId;

    public EncryptedContentWrapFn(Proxy proxy, ProxyContext context) {
        this(proxy, context, null, ignored -> Future.succeededFuture());
    }

    public EncryptedContentWrapFn(Proxy proxy, ProxyContext context, String upstreamId, Function<String, Future<Void>> onResponseIdAvailable) {
        super(proxy, context);
        this.explicitUpstreamId = upstreamId;
        this.storedResponseId = null;
        this.onResponseIdAvailable = onResponseIdAvailable;
    }

    /** Reuses the existing encoded ID when fetching a stored response instead of creating another wrapper. */
    public EncryptedContentWrapFn(Proxy proxy, ProxyContext context, String dialResponseId, ResponseIdUtil.DecodedResponseId storedResponseId) {
        super(proxy, context);
        this.explicitUpstreamId = storedResponseId.upstreamId();
        this.storedResponseId = storedResponseId;
        this.dialResponseId = dialResponseId;
        this.onResponseIdAvailable = ignored -> Future.succeededFuture();
    }

    @Override
    public Future<JsonNode> apply(JsonNode tree) {
        boolean hasConfiguredUpstreams = EncryptedContentAffinityUtil.hasConfiguredUpstreams(context.getDeployment());
        String upstreamId = explicitUpstreamId;
        if (hasConfiguredUpstreams && upstreamId == null) {
            upstreamId = context.getUpstreamRoute().get().getId();
        }
        String deploymentName = storedResponseId == null ? context.getDeployment().getName() : storedResponseId.deploymentName();
        String type = tree.path("type").asText();
        if (tree.get("response") instanceof ObjectNode response) {
            if (hasConfiguredUpstreams) {
                EncryptedContentAffinityUtil.wrapOutputArray(response.path("output"), upstreamId, deploymentName);
            }
            return wrapResponseId(response, tree, hasConfiguredUpstreams ? upstreamId : null, deploymentName);
        }
        if (hasConfiguredUpstreams && ("response.output_item.done".equals(type) || "response.output_item.added".equals(type))) {
            EncryptedContentAffinityUtil.wrapReasoningId(tree.path("item"), upstreamId, deploymentName);
        } else if (hasConfiguredUpstreams && tree instanceof ObjectNode event
                && ("response.reasoning_summary_part.added".equals(type)
                        || "response.reasoning_summary_text.delta".equals(type)
                        || "response.reasoning_summary_text.done".equals(type)
                        || "response.reasoning_summary_part.done".equals(type))) {
            EncryptedContentAffinityUtil.wrapSseItemId(event, upstreamId, deploymentName);
        }
        // any other place of the event: the item, a part, or a field of an event type not known yet
        if (hasConfiguredUpstreams) {
            EncryptedContentAffinityUtil.wrapEncryptedContent(tree, upstreamId, deploymentName);
        }
        return Future.succeededFuture(tree);
    }

    private Future<JsonNode> wrapResponseId(ObjectNode response, JsonNode tree, String upstreamId, String deploymentName) {
        JsonNode id = response.path("id");
        if (!id.isTextual()) {
            return Future.succeededFuture(tree);
        }
        if (storedResponseId != null) {
            if (storedResponseId.originalId().equals(id.asText())) {
                response.put("id", dialResponseId);
            }
            return Future.succeededFuture(tree);
        }
        boolean firstResponseId = dialResponseId == null;
        dialResponseId = ResponseIdUtil.createResponseId(deploymentName, id.asText(), upstreamId);
        response.put("id", dialResponseId);
        return firstResponseId ? onResponseIdAvailable.apply(dialResponseId).map(tree) : Future.succeededFuture(tree);
    }
}
