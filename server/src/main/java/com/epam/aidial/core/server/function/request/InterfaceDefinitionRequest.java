package com.epam.aidial.core.server.function.request;

import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.server.data.cache.CachePrefixPath;
import com.epam.aidial.core.server.util.ChatUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The request of an {@link InterfaceDefinition}. Pass-through: the body is forwarded as it came, except for the model-name
 * override and the defaults. The answer is never streamed, and no file the body names is shared with the deployment.
 */
@Slf4j
public class InterfaceDefinitionRequest implements RequestObject {

    private final InterfaceDefinition.Definition definition;

    @Getter
    private final ObjectNode tree;

    public InterfaceDefinitionRequest(InterfaceDefinition definition, ObjectNode tree) {
        this(definition.getDefinition(), tree);
    }

    InterfaceDefinitionRequest(InterfaceDefinition.Definition definition, ObjectNode tree) {
        this.definition = definition;
        this.tree = tree;
    }

    /** Empty when the body names no deployment, as text, where the definition says it does: a JSON null or a number is none. */
    @Override
    public String getModel() {
        JsonNode model = tree.at(definition.modelPointer());
        return model.isTextual() ? model.asText() : "";
    }

    @Override
    public void setModel(String model) {
        JsonPointer pointer = definition.modelPointer();
        tree.withObject(pointer.head()).put(pointer.last().getMatchingProperty(), model);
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
     * One candidate per item of each node in {@code nodeOrder}, a node that is no array being one item. The digest starts
     * from the definition's value, so a prefix of one API never equals a prefix of another built over the same items.
     */
    @Override
    public List<CacheKey> buildCacheKeys(List<String> nodeOrder) {
        CacheKeyBuilder builder = new CacheKeyBuilder();
        builder.update(TextNode.valueOf(definition.value()));
        List<CacheKey> result = new ArrayList<>();
        for (String designator : nodeOrder) {
            String node = CachePrefixPath.parseNode(designator);
            if (node == null) {
                log.warn("Unsupported prefix path of {}: {}", definition.value(), designator);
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
