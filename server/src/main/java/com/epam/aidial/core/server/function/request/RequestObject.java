package com.epam.aidial.core.server.function.request;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Common interface for Chat Completions API and Responses API requests.
 */
public interface RequestObject {
    /**
     * Returns the model name used by this request.
     *
     * @return the model name
     */
    String getModel();

    /**
     * Sets the model name for this request.
     *
     * @param model the model name to set
     */
    void setModel(String model);

    /**
     * Indicates whether this request is configured for streaming.
     *
     * @return {@code true} if streaming is enabled; {@code false} otherwise
     */
    boolean isStreaming();

    /**
     * Collects image and file URLs present in the request body.
     *
     * @return a set of attachment URLs found in the request body
     */
    Set<String> collectAttachments();

    /**
     * Collects skill resource URLs present in the request body.
     *
     * @return a set of skill URLs found in the request body, or an empty set if this request shape doesn't support it
     */
    default Set<String> collectSkills() {
        return Set.of();
    }

    /**
     * Collects image and file URLs located at the specified paths.
     *
     * @param paths the paths to inspect
     * @return a set of attachment URLs found at the specified paths
     */
    Set<String> collectAppAttachments(List<String> paths);

    /**
     * Builds upstream cache keys for the given node order (e.g. {@code prefix.body.tools},
     * {@code prefix.body.messages}), one rolling hash cumulative across all nodes in order.
     *
     * @param nodeOrder the node designators to hash, in order
     * @return a list of pathed cache keys, or an empty list if this request shape has no cacheable nodes
     */
    default List<CacheKey> buildCacheKeys(List<String> nodeOrder) {
        return List.of();
    }

    /**
     * Clears interceptor-related settings from this request.
     */
    void clearInterceptorSettings();

    /**
     * Applies default body parameters to this request, under every key it does not already carry. Which
     * defaults are in force is {@link com.epam.aidial.core.config.Deployment#resolveDefaults}' to decide -
     * it depends on the interface the request arrived on, not on the shape of the request.
     *
     * @param defaults the default values to apply
     */
    void applyDefaults(Map<String, Object> defaults);

    /**
     * Serializes this request to a byte array.
     *
     * @return the serialized request
     * @throws JsonProcessingException if the request cannot be serialized
     */
    byte[] serialize() throws JsonProcessingException;

    /**
     * The request's JSON tree, which the enhancement chain changes in place.
     */
    ObjectNode getTree();

    /**
     * Indicates whether the response should be stored server-side.
     *
     * @return {@code true} if the response should be stored; {@code false} otherwise
     */
    default boolean isStore() {
        return false;
    }

    /**
     * Indicates whether the request should be processed in the background (asynchronously).
     *
     * @return {@code true} if background processing is requested; {@code false} otherwise
     */
    default boolean isBackground() {
        return false;
    }

    /**
     * Returns the id of the upstream config this request must be routed back to, resolved from the request
     * body (e.g. echoed encrypted content affinity), if any.
     *
     * @return the upstream config id, or {@code null} if this request carries no such affinity
     */
    @Nullable
    default String getEncryptedUpstreamId() {
        return null;
    }

    /**
     * Sets the id of the upstream config this request must be routed back to.
     *
     * @param encryptedUpstreamId the upstream config id to set
     */
    default void setEncryptedUpstreamId(String encryptedUpstreamId) {
    }

    /**
     * The parts of the request that can hold Anthropic web search blocks, in message order.
     *
     * @return the content arrays or state objects of the messages, or an empty list if this request shape holds none
     */
    default List<JsonNode> webSearchRoots() {
        return List.of();
    }

    /**
     * Removes the messages whose content is one of {@code emptiedRoots}, the roots that a removal of web search blocks
     * left empty, because the provider rejects a message without content.
     */
    default void removeWebSearchRoots(List<JsonNode> emptiedRoots) {
    }
}
