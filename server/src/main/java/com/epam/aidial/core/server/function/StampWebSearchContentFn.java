package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.encryption.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;

import java.nio.charset.StandardCharsets;
import javax.annotation.Nullable;

/**
 * Stamps the web search results and citations of a Messages or chat completions answer with the model and the upstream
 * that produced them, for a model with {@code webSearchAffinity}, so that a later turn that echoes them can be routed back
 * to that upstream. See {@link EncryptedContentAffinityUtil}.
 */
public class StampWebSearchContentFn extends BaseResponseFunction {

    public StampWebSearchContentFn(Proxy proxy, ProxyContext context) {
        super(proxy, context);
    }

    @Override
    public Future<JsonNode> apply(JsonNode tree) {
        if (isEnabled()) {
            stampTree(tree);
        }
        return Future.succeededFuture(tree);
    }

    /**
     * A buffered answer stamped, or the same bytes when the model does not set the field or the body holds no value to stamp.
     */
    public Buffer stampBody(Buffer body) {
        if (!isEnabled() || !holdsStampableValue(body)) {
            return body;
        }
        JsonNode tree = JsonUtil.tryParse(body.getBytes());
        return stampTree(tree) ? Buffer.buffer(JsonUtil.serialize(tree)) : body;
    }

    private boolean isEnabled() {
        return context.getDeployment() instanceof Model model && model.isWebSearchAffinity();
    }

    private static boolean holdsStampableValue(Buffer body) {
        String text = body.toString(StandardCharsets.ISO_8859_1);
        return text.contains("\"encrypted_content\"") || text.contains("\"encrypted_index\"");
    }

    private boolean stampTree(JsonNode tree) {
        boolean changed = false;
        switch (tree.path("type").asText()) {
            case "content_block_start" -> changed = hasType(tree.get("content_block"), "web_search_tool_result")
                    && stampNode(tree.get("content_block"));
            case "content_block_delta" -> changed = hasType(tree.get("delta"), "citations_delta") && stampNode(tree.get("delta"));
            case "message" -> changed = stampNode(tree.get("content"));
            default -> {
            }
        }
        for (JsonNode choice : tree.path("choices")) {
            changed |= stampNode(choice.path("message").path("custom_content").get("state"));
            changed |= stampNode(choice.path("delta").path("custom_content").get("state"));
        }
        return changed;
    }

    private static boolean hasType(@Nullable JsonNode node, String type) {
        return node != null && type.equals(node.path("type").asText());
    }

    private boolean stampNode(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return false;
        }
        Model model = (Model) context.getDeployment();
        return EncryptedContentAffinityUtil.stampWebSearch(node, upstreamId(model), model.getName(),
                EncryptedContentAffinityUtil.upstreamHasher(proxy.getEncryptionService()));
    }

    @Nullable
    private String upstreamId(Model model) {
        if (!EncryptedContentAffinityUtil.hasConfiguredUpstreams(model)) {
            return null;
        }
        UpstreamRoute route = context.getUpstreamRoute();
        Upstream upstream = route == null ? null : route.get();
        return upstream == null ? null : upstream.getId();
    }
}
