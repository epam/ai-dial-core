package com.epam.aidial.core.server.function.request;

import com.epam.aidial.core.server.data.cache.CachePrefixPath;
import com.epam.aidial.core.server.util.ChatUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OpenAI Decisions API request. Pass-through: the body is forwarded as it came, except for the model-name override
 * and the defaults. The answer is never streamed, and the request names no DIAL files.
 */
@Slf4j
@RequiredArgsConstructor
public class DecisionsApiRequest implements RequestObject {

    /**
     * Fed into the digest ahead of the first {@code input} item, so a Decisions prefix never equals a Responses one
     * built over the same items.
     */
    private static final String PREFIX_SEED = "openaiDecisions";

    @Getter
    private final ObjectNode tree;

    @Override
    public String getModel() {
        return tree.path("model").asText();
    }

    @Override
    public void setModel(String model) {
        tree.put("model", model);
    }

    @Override
    public boolean isStreaming() {
        return false;
    }

    @Override
    public Set<String> collectAttachments() {
        return Set.of();
    }

    @Override
    public Set<String> collectAppAttachments(List<String> paths) {
        return Set.of();
    }

    /**
     * {@code input[i]}: one candidate per item, a string input being one item. {@code questions} and the other
     * fields are not part of the prefix.
     */
    @Override
    public List<CacheKey> buildCacheKeys(List<String> nodeOrder) {
        CacheKeyBuilder builder = new CacheKeyBuilder();
        builder.update(TextNode.valueOf(PREFIX_SEED));
        List<CacheKey> result = new ArrayList<>();
        for (String designator : nodeOrder) {
            String node = CachePrefixPath.parseNode(designator);
            if (!"input".equals(node)) {
                log.warn("Unsupported prefix path: {}", designator);
                continue;
            }
            List<JsonNode> items = CacheKeyBuilder.elements(tree.get(node));
            for (int index = 0; index < items.size(); index++) {
                builder.update(items.get(index));
                result.add(builder.buildKey(CachePrefixPath.node(node, index), false));
            }
        }
        return result;
    }

    @Override
    public void clearInterceptorSettings() {
        ChatUtil.removeInterceptorConfiguration(tree);
    }

    @Override
    public void applyDefaults(Map<String, Object> defaults) {
        ChatUtil.applyDefaults(tree, defaults);
    }

    @Override
    public byte[] serialize() throws JsonProcessingException {
        return ProxyUtil.MAPPER.writeValueAsBytes(tree);
    }
}
