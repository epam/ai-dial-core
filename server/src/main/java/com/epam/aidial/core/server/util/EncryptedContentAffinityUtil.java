package com.epam.aidial.core.server.util;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Cross-upstream affinity for OpenAI Responses API items that carry encrypted content. When a deployment has at
 * least one explicitly configured upstream, a follow-up turn that echoes an earlier turn's item holding an
 * {@code encrypted_content} string (a {@code reasoning}, a {@code compaction}, an {@code agent_message} part, or any
 * other item that has the field at any depth), or a {@code reasoning} item by its {@code id}, must be routed back to
 * the exact upstream that produced it, otherwise the provider rejects the whole request. Outgoing items are stamped
 * with the originating {@link Model#getUpstreams()} entry's {@link com.epam.aidial.core.config.Upstream#getId()}
 * ("upstream config id" below - not to be confused with the provider's own response id string); incoming items are
 * decoded back to that id to force routing, then restored to their original, provider-native shape before forwarding
 * upstream. Items the winning upstream could not decrypt are dropped.
 */
@Slf4j
@UtilityClass
public class EncryptedContentAffinityUtil {

    private static final String ENCRYPTED_CONTENT = "encrypted_content";
    // token log probabilities of output_text: can be thousands of entries and never hold encrypted content
    private static final String LOGPROBS = "logprobs";
    private static final String ID_WRAP_PREFIX = "dialenc_";
    private static final String CONTENT_WRAP_PREFIX = "dialenc:";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private record ResolvedAffinity(@Nullable String upstreamId, @Nullable String deploymentName) {
        private static final ResolvedAffinity EMPTY = new ResolvedAffinity(null, null);
    }

    public boolean hasConfiguredUpstreams(Deployment deployment) {
        // Even though there is no ambiguity when there is only one upstream,
        // we still require the upstream to be explicitly configured
        // in case the upstream list grows.
        return deployment instanceof Model model && !model.getUpstreams().isEmpty();
    }

    public boolean isReasoningItem(JsonNode item) {
        return item != null && item.isObject() && "reasoning".equals(item.path("type").asText());
    }

    /**
     * Wraps, in place, every {@code encrypted_content} string of an output item at any depth, and the {@code id} of a
     * reasoning item. The reasoning {@code id} is wrapped even without {@code encrypted_content} (e.g. when
     * {@code include=reasoning.encrypted_content} was not requested) so a later turn that echoes the item back
     * by id alone still carries affinity.
     */
    public void wrapOutputItem(JsonNode item, String encryptedUpstreamId, String deploymentName) {
        wrapReasoningId(item, encryptedUpstreamId, deploymentName);
        wrapEncryptedContent(item, encryptedUpstreamId, deploymentName);
    }

    /**
     * Wraps the {@code id} of a reasoning item in place. No-op for any other node.
     */
    public void wrapReasoningId(JsonNode item, String encryptedUpstreamId, String deploymentName) {
        if (isReasoningItem(item) && item.path("id").isTextual() && item instanceof ObjectNode object) {
            object.put("id", wrapId(encryptedUpstreamId, deploymentName, object.path("id").asText()));
        }
    }

    /**
     * Wraps, in place, every {@code encrypted_content} string found at any depth of {@code node}, skipping
     * {@code logprobs} subtrees.
     */
    public void wrapEncryptedContent(@Nullable JsonNode node, String encryptedUpstreamId, String deploymentName) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                if (ENCRYPTED_CONTENT.equals(field.getKey()) && field.getValue().isTextual()) {
                    field.setValue(TextNode.valueOf(wrapContent(encryptedUpstreamId, deploymentName, field.getValue().asText())));
                } else if (!LOGPROBS.equals(field.getKey())) {
                    wrapEncryptedContent(field.getValue(), encryptedUpstreamId, deploymentName);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode element : array) {
                wrapEncryptedContent(element, encryptedUpstreamId, deploymentName);
            }
        }
    }

    public void wrapSseItemId(ObjectNode event, String encryptedUpstreamId, String deploymentName) {
        JsonNode itemIdNode = event.path("item_id");
        if (itemIdNode.isTextual()) {
            event.put("item_id", wrapId(encryptedUpstreamId, deploymentName, itemIdNode.asText()));
        }
    }

    public void wrapOutputArray(JsonNode output, String encryptedUpstreamId, String deploymentName) {
        if (!(output instanceof ArrayNode array)) {
            return;
        }
        for (JsonNode item : array) {
            wrapOutputItem(item, encryptedUpstreamId, deploymentName);
        }
    }

    /**
     * Unwraps every wrapped reasoning {@code id} and every wrapped {@code encrypted_content} found at any depth of the
     * items in {@code input}, mutating them in place back to the provider-native shape, and picks the upstream the
     * request is routed to.
     *
     * <p>The winner is the upstream config id of the first kept stamped item. An item is removed from {@code input}
     * when the winning upstream could not decrypt it: it is stamped by an upstream that is not in
     * {@code configuredUpstreamIds}, by an upstream other than the winner, or by two different upstreams (its stamps
     * disagree). This happens when a client drops reasoning items from a turn, so that turn is routed to an arbitrary
     * upstream whose items are then echoed together with the earlier turns' items, or when an upstream was removed
     * from the model. One warning is logged per request.
     *
     * @param model the model the request is for; its {@code upstreams} are the configured upstream ids
     * @return the upstream config id to route to; {@code null} if no kept item is stamped
     */
    @Nullable
    public String resolveAndUnwrap(ArrayNode input, Model model) {
        Set<String> configuredUpstreamIds = model.getUpstreams().stream()
                .map(Upstream::getId)
                .collect(Collectors.toSet());
        Set<String> deploymentNames = new LinkedHashSet<>();
        Set<String> droppedUpstreamIds = new LinkedHashSet<>();
        String winningUpstreamId = null;
        int dropped = 0;
        for (int i = 0; i < input.size(); i++) {
            if (!(input.get(i) instanceof ObjectNode object)) {
                continue;
            }
            List<ResolvedAffinity> stamps = new ArrayList<>();
            if (isReasoningItem(object)) {
                addIfStamped(stamps, unwrapId(object));
            }
            unwrapEncryptedContent(object, stamps);
            Set<String> stampedUpstreamIds = stamps.stream()
                    .map(ResolvedAffinity::upstreamId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            String stamped = stampedUpstreamIds.isEmpty() ? null : stampedUpstreamIds.iterator().next();
            boolean keep = stampedUpstreamIds.size() <= 1 && (stamped == null
                    || configuredUpstreamIds.contains(stamped) && (winningUpstreamId == null || winningUpstreamId.equals(stamped)));
            if (!keep) {
                dropped++;
                droppedUpstreamIds.addAll(stampedUpstreamIds);
                input.remove(i--);
                continue;
            }
            if (stamped != null) {
                winningUpstreamId = stamped;
                for (ResolvedAffinity stamp : stamps) {
                    addIfNotNull(deploymentNames, stamp.deploymentName());
                }
            }
        }
        if (dropped > 0) {
            log.warn("Dropped {} item(s) with encrypted content stamped by upstreams {}: the request is routed to upstream '{}', which cannot decrypt them",
                    dropped, droppedUpstreamIds, winningUpstreamId);
        }
        for (String deploymentName : deploymentNames) {
            if (!deploymentName.equals(model.getName())) {
                log.info("Deployment mismatch: encrypted content was produced by '{}' but current deployment is '{}'",
                        deploymentName, model.getName());
            }
        }
        return winningUpstreamId;
    }

    private void addIfNotNull(Set<String> set, @Nullable String value) {
        if (value != null) {
            set.add(value);
        }
    }

    private void addIfStamped(List<ResolvedAffinity> stamps, ResolvedAffinity stamp) {
        if (stamp.upstreamId() != null) {
            stamps.add(stamp);
        }
    }

    private ResolvedAffinity unwrapId(ObjectNode object) {
        JsonNode idNode = object.path("id");
        if (!idNode.isTextual() || !idNode.asText().startsWith(ID_WRAP_PREFIX)) {
            return ResolvedAffinity.EMPTY;
        }
        String wrapped = idNode.asText().substring(ID_WRAP_PREFIX.length());
        try {
            byte[] decoded = DECODER.decode(wrapped);
            JsonNode payload = ProxyUtil.MAPPER.readTree(decoded);
            String encryptedUpstreamId = payload.path("u").asText(null);
            String originalId = payload.path("o").asText(null);
            if (encryptedUpstreamId == null || originalId == null) {
                return ResolvedAffinity.EMPTY;
            }
            object.put("id", originalId);
            return new ResolvedAffinity(encryptedUpstreamId, payload.path("d").asText(null));
        } catch (Exception e) {
            // malformed/garbage wrapper - treat as not wrapped, pass through untouched
            return ResolvedAffinity.EMPTY;
        }
    }

    private void unwrapEncryptedContent(JsonNode node, List<ResolvedAffinity> stamps) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                if (ENCRYPTED_CONTENT.equals(field.getKey()) && field.getValue().isTextual()) {
                    addIfStamped(stamps, unwrapContent(field));
                } else if (!LOGPROBS.equals(field.getKey())) {
                    unwrapEncryptedContent(field.getValue(), stamps);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode element : array) {
                unwrapEncryptedContent(element, stamps);
            }
        }
    }

    private ResolvedAffinity unwrapContent(Map.Entry<String, JsonNode> field) {
        String content = field.getValue().asText();
        if (!content.startsWith(CONTENT_WRAP_PREFIX)) {
            return ResolvedAffinity.EMPTY;
        }
        String wrapped = content.substring(CONTENT_WRAP_PREFIX.length());
        int separator = wrapped.indexOf(';');
        if (separator < 0) {
            return ResolvedAffinity.EMPTY;
        }
        String encodedPayload = wrapped.substring(0, separator);
        String originalContent = wrapped.substring(separator + 1);
        try {
            byte[] decoded = DECODER.decode(encodedPayload);
            JsonNode payload = ProxyUtil.MAPPER.readTree(decoded);
            String encryptedUpstreamId = payload.path("u").asText(null);
            if (encryptedUpstreamId == null) {
                return ResolvedAffinity.EMPTY;
            }
            field.setValue(TextNode.valueOf(originalContent));
            return new ResolvedAffinity(encryptedUpstreamId, payload.path("d").asText(null));
        } catch (Exception e) {
            // malformed/garbage wrapper - treat as not wrapped, pass through untouched
            return ResolvedAffinity.EMPTY;
        }
    }

    @SneakyThrows
    private String wrapId(String encryptedUpstreamId, String deploymentName, String originalId) {
        ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
        payload.put("u", encryptedUpstreamId);
        payload.put("d", deploymentName);
        payload.put("o", originalId);
        return ID_WRAP_PREFIX + ENCODER.encodeToString(ProxyUtil.MAPPER.writeValueAsBytes(payload));
    }

    @SneakyThrows
    private String wrapContent(String encryptedUpstreamId, String deploymentName, String originalContent) {
        ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
        payload.put("u", encryptedUpstreamId);
        payload.put("d", deploymentName);
        return CONTENT_WRAP_PREFIX
                + ENCODER.encodeToString(ProxyUtil.MAPPER.writeValueAsBytes(payload))
                + ";" + originalContent;
    }
}
