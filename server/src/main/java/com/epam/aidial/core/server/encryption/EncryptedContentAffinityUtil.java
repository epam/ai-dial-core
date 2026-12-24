package com.epam.aidial.core.server.encryption;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import javax.annotation.Nullable;

/**
 * Cross-upstream affinity for OpenAI Responses API items that carry encrypted content. When a deployment has at
 * least one explicitly configured upstream, a follow-up turn that echoes an earlier turn's item holding an
 * {@code encrypted_content} string (a {@code reasoning}, a {@code compaction}, an {@code agent_message} part, or any
 * other item that has the field at any depth), a {@code function_call} whose arguments hold ciphertext in parameters
 * marked encrypted (see {@link EncryptedToolParameters}), or a {@code reasoning} item by its {@code id}, must be routed back to
 * the exact upstream that produced it, otherwise the provider rejects the whole request. Outgoing items are stamped
 * with the originating {@link Model#getUpstreams()} entry's {@link com.epam.aidial.core.config.Upstream#getId()}
 * ("upstream config id" below - not to be confused with the provider's own response id string); incoming items are
 * decoded back to that id to force routing, then restored to their original, provider-native shape before forwarding
 * upstream. Items the winning upstream could not decrypt are dropped.
 *
 * <p>The same stamp format also carries the web search results and citations of Anthropic answers
 * ({@link #stampWebSearch}, {@link #resolveWebSearch}).
 */
@Slf4j
@UtilityClass
public class EncryptedContentAffinityUtil {

    private static final String ENCRYPTED_CONTENT = "encrypted_content";
    // token log probabilities of output_text: can be thousands of entries and never hold encrypted content
    private static final String LOGPROBS = "logprobs";
    private static final String ID_WRAP_PREFIX = "dialenc_";
    private static final String CONTENT_WRAP_PREFIX = "dialenc:";
    private static final String WEB_SEARCH_RESULT = "web_search_result";
    private static final String WEB_SEARCH_RESULT_LOCATION = "web_search_result_location";
    private static final String WEB_SEARCH_TOOL_RESULT = "web_search_tool_result";
    private static final String SERVER_TOOL_USE = "server_tool_use";
    private static final String UPSTREAM_HASH_PURPOSE = "web-search-affinity";
    private static final int UPSTREAM_HASH_BYTES = 12;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private record ResolvedAffinity(@Nullable String upstreamId, @Nullable String deploymentName) {
        private static final ResolvedAffinity EMPTY = new ResolvedAffinity(null, null);
    }

    /**
     * A content stamp found in a text: its affinity and the length of the {@code dialenc:<payload>;} prefix.
     */
    private record ContentStamp(ResolvedAffinity affinity, int length) {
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
        wrapOutputItem(item, encryptedUpstreamId, deploymentName, EncryptedToolParameters.EMPTY);
    }

    /**
     * Same as {@link #wrapOutputItem(JsonNode, String, String)}, and also wraps the values of the encrypted parameters
     * in the {@code arguments} of a {@code function_call} item.
     */
    public void wrapOutputItem(JsonNode item, String encryptedUpstreamId, String deploymentName, EncryptedToolParameters toolParameters) {
        wrapReasoningId(item, encryptedUpstreamId, deploymentName);
        wrapEncryptedContent(item, encryptedUpstreamId, deploymentName);
        wrapArguments(item, encryptedUpstreamId, deploymentName, toolParameters);
    }

    /**
     * Wraps, in place, the values of the encrypted parameters in the {@code arguments} of a {@code function_call}
     * item. The text of {@code arguments} is kept as it is except for the inserted prefixes, so it equals the
     * concatenation of the argument deltas stamped by {@link EncryptedArgumentsStamper}.
     */
    public void wrapArguments(JsonNode item, String encryptedUpstreamId, String deploymentName, EncryptedToolParameters toolParameters) {
        Set<String> parameters = toolParameters.resolveFor(item);
        if (!parameters.isEmpty() && item.path("arguments").isTextual() && item instanceof ObjectNode object) {
            String arguments = object.path("arguments").asText();
            object.put("arguments", new EncryptedArgumentsStamper(parameters, encryptedUpstreamId, deploymentName).stamp(arguments));
        }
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

    public void wrapOutputArray(JsonNode output, String encryptedUpstreamId, String deploymentName, EncryptedToolParameters toolParameters) {
        if (!(output instanceof ArrayNode array)) {
            return;
        }
        for (JsonNode item : array) {
            wrapOutputItem(item, encryptedUpstreamId, deploymentName, toolParameters);
        }
    }

    /**
     * Unwraps every wrapped reasoning {@code id}, every wrapped {@code encrypted_content} found at any depth of the
     * items in {@code input} and every wrapped string value of a top-level member of a {@code function_call}'s
     * {@code arguments}, mutating them in place back to the provider-native shape, and picks the upstream the
     * request is routed to.
     *
     * <p>The winner is the upstream config id of the first kept stamped item. An item is removed from {@code input}
     * when the winning upstream could not decrypt it: it is stamped by an upstream that is not in
     * {@code configuredUpstreamIds}, by an upstream other than the winner, or by two different upstreams (its stamps
     * disagree). This happens when a client drops reasoning items from a turn, so that turn is routed to an arbitrary
     * upstream whose items are then echoed together with the earlier turns' items, or when an upstream was removed
     * from the model. A removed {@code function_call} takes the {@code function_call_output} items with its
     * {@code call_id} with it, which the provider would reject alone. One warning is logged per request, counting
     * every removed item.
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
        Set<String> droppedCallIds = new LinkedHashSet<>();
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
            unwrapArguments(object, stamps);
            Set<String> stampedUpstreamIds = stamps.stream()
                    .map(ResolvedAffinity::upstreamId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            String stamped = stampedUpstreamIds.isEmpty() ? null : stampedUpstreamIds.iterator().next();
            boolean keep = stampedUpstreamIds.size() <= 1 && (stamped == null
                    || configuredUpstreamIds.contains(stamped) && (winningUpstreamId == null || winningUpstreamId.equals(stamped)));
            if (!keep) {
                dropped++;
                droppedUpstreamIds.addAll(stampedUpstreamIds);
                if ("function_call".equals(object.path("type").asText()) && object.path("call_id").isTextual()) {
                    droppedCallIds.add(object.path("call_id").asText());
                }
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
        if (!droppedCallIds.isEmpty()) {
            for (int i = 0; i < input.size(); i++) {
                JsonNode item = input.get(i);
                if ("function_call_output".equals(item.path("type").asText()) && droppedCallIds.contains(item.path("call_id").asText())) {
                    dropped++;
                    input.remove(i--);
                }
            }
        }
        if (dropped > 0) {
            String outputs = droppedCallIds.isEmpty() ? "" : ", with the outputs of their function calls " + droppedCallIds;
            log.warn("Dropped {} item(s) with encrypted content stamped by upstreams {}{}: the request is routed to upstream '{}', which cannot decrypt them",
                    dropped, droppedUpstreamIds, outputs, winningUpstreamId);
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
        ContentStamp stamp = parseContentStamp(content, 0);
        if (stamp == null) {
            return ResolvedAffinity.EMPTY;
        }
        field.setValue(TextNode.valueOf(content.substring(stamp.length())));
        return stamp.affinity();
    }

    private void unwrapArguments(ObjectNode item, List<ResolvedAffinity> stamps) {
        if (!"function_call".equals(item.path("type").asText()) || !item.path("arguments").isTextual()) {
            return;
        }
        String arguments = item.path("arguments").asText();
        if (!arguments.contains(CONTENT_WRAP_PREFIX)) {
            return;
        }
        StringBuilder restored = new StringBuilder(arguments.length());
        int[] copied = {0};
        new JsonTopLevelStringScanner().feed(arguments, (key, index) -> {
            ContentStamp stamp = parseContentStamp(arguments, index);
            if (stamp != null) {
                restored.append(arguments, copied[0], index);
                copied[0] = index + stamp.length();
                stamps.add(stamp.affinity());
            }
        });
        if (copied[0] > 0) {
            restored.append(arguments, copied[0], arguments.length());
            item.put("arguments", restored.toString());
        }
    }

    /**
     * Parses a {@code dialenc:<payload>;} prefix starting at {@code start} of {@code text}.
     *
     * @return the stamp; {@code null} when there is none or it is malformed, which leaves the text as it is
     */
    @Nullable
    private ContentStamp parseContentStamp(String text, int start) {
        if (!text.startsWith(CONTENT_WRAP_PREFIX, start)) {
            return null;
        }
        int payloadStart = start + CONTENT_WRAP_PREFIX.length();
        int separator = text.indexOf(';', payloadStart);
        if (separator < 0) {
            return null;
        }
        try {
            byte[] decoded = DECODER.decode(text.substring(payloadStart, separator));
            JsonNode payload = ProxyUtil.MAPPER.readTree(decoded);
            String encryptedUpstreamId = payload.path("u").asText(null);
            if (encryptedUpstreamId == null) {
                return null;
            }
            return new ContentStamp(new ResolvedAffinity(encryptedUpstreamId, payload.path("d").asText(null)), separator + 1 - start);
        } catch (Exception e) {
            // malformed/garbage wrapper - treat as not wrapped, pass through untouched
            return null;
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

    private String wrapContent(String encryptedUpstreamId, String deploymentName, String originalContent) {
        return buildContentStamp(encryptedUpstreamId, deploymentName) + originalContent;
    }

    /**
     * Builds the {@code dialenc:<payload>;} prefix that stamps an encrypted value; the same for the same arguments.
     */
    @SneakyThrows
    String buildContentStamp(String encryptedUpstreamId, String deploymentName) {
        ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
        payload.put("u", encryptedUpstreamId);
        payload.put("d", deploymentName);
        return encodeContentStamp(payload, "");
    }

    @SneakyThrows
    private String encodeContentStamp(ObjectNode payload, String originalContent) {
        return CONTENT_WRAP_PREFIX
                + ENCODER.encodeToString(ProxyUtil.MAPPER.writeValueAsBytes(payload))
                + ";" + originalContent;
    }

    /**
     * Reads the stamp of a web search value, which carries the model and an optional upstream hash rather than an upstream id.
     */
    @Nullable
    private WebSearchValue readWebSearchValue(String value) {
        if (!value.startsWith(CONTENT_WRAP_PREFIX)) {
            return null;
        }
        String wrapped = value.substring(CONTENT_WRAP_PREFIX.length());
        int separator = wrapped.indexOf(';');
        if (separator < 0) {
            return null;
        }
        try {
            return new WebSearchValue(ProxyUtil.MAPPER.readTree(DECODER.decode(wrapped.substring(0, separator))), wrapped.substring(separator + 1));
        } catch (Exception e) {
            // malformed/garbage wrapper - treat as not wrapped, pass through untouched
            return null;
        }
    }

    /**
     * The tag of an upstream id that a web search stamp carries as {@code h}: the first 12 bytes of its keyed hash, in
     * base64url. The key comes from the encryption settings, so a holder of the tag cannot find the id by hashing likely names.
     */
    public UnaryOperator<String> upstreamHasher(EncryptionService encryptionService) {
        return upstreamId -> ENCODER.encodeToString(
                Arrays.copyOf(encryptionService.hmac(UPSTREAM_HASH_PURPOSE, upstreamId), UPSTREAM_HASH_BYTES));
    }

    /**
     * Stamps each {@code encrypted_content} of a {@code web_search_result} and each {@code encrypted_index} of a
     * {@code web_search_result_location} found anywhere in {@code tree} with the model name and a hash of the upstream
     * that produced it. The hash is left out when {@code upstreamId} is {@code null}.
     *
     * @return whether a value was stamped
     */
    public boolean stampWebSearch(JsonNode tree, @Nullable String upstreamId, String deploymentName, UnaryOperator<String> upstreamHash) {
        String hash = upstreamId == null ? null : upstreamHash.apply(upstreamId);
        return stampWebSearch(tree, hash, deploymentName);
    }

    private boolean stampWebSearch(JsonNode node, @Nullable String hash, String deploymentName) {
        boolean changed = false;
        if (node instanceof ObjectNode object) {
            String field = webSearchValueField(object);
            if (field != null && object.path(field).isTextual()) {
                ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
                if (hash != null) {
                    payload.put("h", hash);
                }
                payload.put("d", deploymentName);
                object.put(field, encodeContentStamp(payload, object.path(field).asText()));
                changed = true;
            }
        }
        for (JsonNode child : node) {
            changed |= stampWebSearch(child, hash, deploymentName);
        }
        return changed;
    }

    /**
     * Restores the stamped web search values in {@code roots}, chooses the upstream for the request and removes the
     * web search content that this upstream cannot read, all in place. The upstream is {@code preferredUpstreamId}, else
     * the upstream of the last stamp of this model that {@code isAvailable} accepts, else none.
     *
     * <p>A stamp is unreadable when it names another model, an upstream that the model does not have, or an upstream
     * other than the chosen one (any upstream when none is chosen). A {@code web_search_tool_result} with such a result
     * is removed with each {@code server_tool_use} of its {@code tool_use_id}; such a citation is removed alone, and
     * a {@code citations} list left empty with it. Unstamped values and stamps of this model without an upstream are
     * kept. One warning is logged per request that removed content.
     */
    public WebSearchResolution resolveWebSearch(List<? extends JsonNode> roots, Model model, @Nullable String preferredUpstreamId,
                                                Predicate<String> isAvailable, UnaryOperator<String> upstreamHash) {
        List<WebSearchStamp> stamps = new ArrayList<>();
        roots.forEach(root -> collectWebSearchStamps(root, stamps));
        if (stamps.isEmpty()) {
            return new WebSearchResolution(preferredUpstreamId, false);
        }
        Map<String, String> upstreamByHash = new HashMap<>();
        for (Upstream upstream : model.getUpstreams()) {
            if (upstream.getId() != null) {
                upstreamByHash.put(upstreamHash.apply(upstream.getId()), upstream.getId());
            }
        }
        List<String> stampedUpstreams = new ArrayList<>();
        Map<ObjectNode, WebSearchStamp> stampByNode = new IdentityHashMap<>();
        for (WebSearchStamp stamp : stamps) {
            stampByNode.put(stamp.node(), stamp);
            if (model.getName().equals(stamp.deployment()) && upstreamByHash.containsKey(stamp.hash())) {
                stampedUpstreams.add(upstreamByHash.get(stamp.hash()));
            }
        }
        String chosen = preferredUpstreamId;
        for (int i = stampedUpstreams.size() - 1; chosen == null && i >= 0; i--) {
            if (isAvailable.test(stampedUpstreams.get(i))) {
                chosen = stampedUpstreams.get(i);
            }
        }
        WebSearchPruner pruner = new WebSearchPruner(model.getName(), upstreamByHash, stampByNode, chosen);
        roots.forEach(pruner::collectDroppedToolUses);
        for (JsonNode root : roots) {
            pruner.prune(root);
        }
        if (pruner.removed > 0) {
            log.warn("Removed {} web search block(s) that upstream '{}' of model '{}' cannot read", pruner.removed, chosen, model.getName());
        }
        return new WebSearchResolution(chosen, pruner.changed);
    }

    private void collectWebSearchStamps(JsonNode node, List<WebSearchStamp> out) {
        if (node instanceof ObjectNode object) {
            WebSearchStamp stamp = readWebSearchStamp(object);
            if (stamp != null) {
                out.add(stamp);
            }
        }
        for (JsonNode child : node) {
            collectWebSearchStamps(child, out);
        }
    }

    @Nullable
    private String webSearchValueField(ObjectNode object) {
        return switch (object.path("type").asText()) {
            case WEB_SEARCH_RESULT -> "encrypted_content";
            case WEB_SEARCH_RESULT_LOCATION -> "encrypted_index";
            default -> null;
        };
    }

    @Nullable
    private WebSearchStamp readWebSearchStamp(ObjectNode object) {
        String field = webSearchValueField(object);
        if (field == null || !object.path(field).isTextual()) {
            return null;
        }
        WebSearchValue stamp = readWebSearchValue(object.path(field).asText());
        if (stamp == null || !stamp.payload().path("d").isTextual()) {
            return null;
        }
        return new WebSearchStamp(object, field, stamp.payload().path("h").asText(null), stamp.payload().path("d").asText(), stamp.original());
    }

    public record WebSearchResolution(@Nullable String upstreamId, boolean changed) {
    }

    private record WebSearchValue(JsonNode payload, String original) {
    }

    private record WebSearchStamp(ObjectNode node, String field, @Nullable String hash, String deployment, String original) {
    }

    private static final class WebSearchPruner {
        private final String deploymentName;
        private final Map<String, String> upstreamByHash;
        private final Map<ObjectNode, WebSearchStamp> stampByNode;
        private final String chosen;
        private final Set<String> droppedToolUseIds = new HashSet<>();
        private int removed;
        private boolean changed;

        private WebSearchPruner(String deploymentName, Map<String, String> upstreamByHash, Map<ObjectNode, WebSearchStamp> stampByNode,
                                @Nullable String chosen) {
            this.deploymentName = deploymentName;
            this.upstreamByHash = upstreamByHash;
            this.stampByNode = stampByNode;
            this.chosen = chosen;
        }

        private boolean isReadable(WebSearchStamp stamp) {
            if (!deploymentName.equals(stamp.deployment())) {
                return false;
            }
            if (stamp.hash() == null) {
                return true;
            }
            String upstream = upstreamByHash.get(stamp.hash());
            return upstream != null && upstream.equals(chosen);
        }

        private void collectDroppedToolUses(JsonNode node) {
            if (node instanceof ObjectNode object && WEB_SEARCH_TOOL_RESULT.equals(object.path("type").asText())
                    && hasUnreadableResult(object.path("content"))) {
                droppedToolUseIds.add(object.path("tool_use_id").asText());
            }
            for (JsonNode child : node) {
                collectDroppedToolUses(child);
            }
        }

        private boolean hasUnreadableResult(JsonNode content) {
            for (JsonNode item : content) {
                if (item instanceof ObjectNode result && WEB_SEARCH_RESULT.equals(result.path("type").asText())) {
                    WebSearchStamp stamp = stampByNode.get(result);
                    if (stamp != null && !isReadable(stamp)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private void prune(JsonNode node) {
            if (node instanceof ArrayNode array) {
                pruneArray(array);
            } else if (node instanceof ObjectNode object) {
                pruneObject(object);
            }
        }

        private void pruneArray(ArrayNode array) {
            List<JsonNode> kept = new ArrayList<>(array.size());
            for (JsonNode element : array) {
                if (isRemoved(element)) {
                    removed++;
                    changed = true;
                } else {
                    kept.add(element);
                }
            }
            if (kept.size() < array.size()) {
                array.removeAll();
                array.addAll(kept);
            }
            array.forEach(this::prune);
        }

        private void pruneObject(ObjectNode object) {
            WebSearchStamp stamp = stampByNode.get(object);
            if (stamp != null && isReadable(stamp)) {
                object.put(stamp.field(), stamp.original());
                changed = true;
            }
            List<String> emptied = new ArrayList<>();
            object.properties().forEach(entry -> {
                if (entry.getValue() instanceof ArrayNode array) {
                    int before = removed;
                    pruneArray(array);
                    if (removed > before && array.isEmpty() && "citations".equals(entry.getKey())) {
                        emptied.add(entry.getKey());
                    }
                } else {
                    prune(entry.getValue());
                }
            });
            emptied.forEach(object::remove);
        }

        private boolean isRemoved(JsonNode element) {
            if (!(element instanceof ObjectNode object)) {
                return false;
            }
            return switch (object.path("type").asText()) {
                case WEB_SEARCH_TOOL_RESULT -> droppedToolUseIds.contains(object.path("tool_use_id").asText());
                case SERVER_TOOL_USE -> droppedToolUseIds.contains(object.path("id").asText());
                case WEB_SEARCH_RESULT_LOCATION -> {
                    WebSearchStamp stamp = stampByNode.get(object);
                    yield stamp != null && !isReadable(stamp);
                }
                default -> false;
            };
        }
    }
}
