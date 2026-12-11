package com.epam.aidial.core.server.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import lombok.experimental.UtilityClass;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Stack;

/**
 * The utility merges chunks received from a streaming response. The original reference implementation is provided
 * <a href="https://github.com/epam/ai-dial-sdk/blob/0.10.1/aidial_sdk/utils/merge_chunks.py">here</a>.
 */
@UtilityClass
public class MergeChunks {

    public static final String LIST_OF_DICTS_ERROR_MESSAGE = "Lists could be merged only if their elements are dictionaries";

    public static final String INDEX_ERROR_MESSAGE = "A list element must have 'index' field to identify position of the element in the list";

    public static final String INCONSISTENT_INDEXED_LIST_ERROR_MESSAGE = "All elements of a list must be either indexed or not indexed";


    public static final String CANNOT_MERGE_NON_INDEXED_LIST_ERROR_MESSAGE = "Cannot merge non-indexed array";

    public JsonNode merge(List<JsonNode> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return null;
        }
        Merger merger = new Merger(chunks.get(0));
        for (int i = 1; i < chunks.size(); i++) {
            merger.add(chunks.get(i));
        }
        JsonNode res = merger.result();
        removeIndices(res, false);
        return res;
    }

    public JsonNode merge(JsonNode target, JsonNode source) {
        Merger merger = new Merger(target);
        merger.add(source);
        return merger.result();
    }

    /**
     * Merges chunks one by one into a single value. Text of an object field is collected in a {@link StringBuilder} until
     * {@link #result()} is called, so merging a long stream is linear. The value returned by {@link #result()} is the same
     * as when each chunk is merged with {@link MergeChunks#merge(JsonNode, JsonNode)}.
     */
    public static final class Merger {

        private final Stack<String> path = new Stack<>();
        private JsonNode result;
        private Map<ObjectNode, Map<String, StringBuilder>> texts;

        public Merger() {
            this(null);
        }

        public Merger(JsonNode initial) {
            this.result = initial;
        }

        public void add(JsonNode source) {
            result = merge(result, source);
        }

        public JsonNode result() {
            flushTexts();
            return result;
        }

        private JsonNode merge(JsonNode target, JsonNode source) {
            if (source == null || source.isNull()) {
                return target;
            }
            if (target == null || target.isNull()) {
                if (source.isObject()) {
                    target = ProxyUtil.MAPPER.createObjectNode();
                } else if (source.isArray()) {
                    target = ProxyUtil.MAPPER.createArrayNode();
                } else {
                    return source;
                }
            }
            if (target.isArray() && source.isArray()) {
                return mergeArrays((ArrayNode) target, (ArrayNode) source);
            } else if (target.isObject() && source.isObject()) {
                return mergeObjects((ObjectNode) target, (ObjectNode) source);
            } else if (target.isIntegralNumber() && source.isIntegralNumber()) {
                return source;
            } else if (target.isFloatingPointNumber() && source.isFloatingPointNumber()) {
                return source;
            } else if (target.isBoolean() && source.isBoolean()) {
                return source;
            } else if (isText(target) && isText(source)) {
                return new TextNode(target.textValue() + source.textValue());
            }

            throw new IllegalArgumentException(String.format("Can't merge %s into %s at path %s", source.asText(), target.asText(), String.join(".", path)));
        }

        private JsonNode mergeObjects(ObjectNode target, ObjectNode source) {
            for (Map.Entry<String, JsonNode> entry : source.properties()) {
                String name = entry.getKey();
                JsonNode value = entry.getValue();
                JsonNode current = target.get(name);
                if (current != null && isText(current)) {
                    if (value == null || value.isNull()) {
                        continue;
                    }
                    if (isText(value)) {
                        appendText(target, name, current, value);
                        continue;
                    }
                    flushText(target, name);
                    current = target.get(name);
                }
                path.push(name);
                target.set(name, merge(current, value));
                path.pop();
            }
            return target;
        }

        private ArrayNode mergeArrays(ArrayNode target, ArrayNode source) {
            if (source.isEmpty()) {
                return target;
            }
            boolean isSourceIndexed = isIndexedArray(source);
            if (target.isEmpty()) {
                if (isSourceIndexed) {
                    return mergeIndexedArrays(target, source);
                } else {
                    return source;
                }
            }
            boolean isTargetIndexed = isIndexedArray(target);
            if (!isTargetIndexed || !isSourceIndexed) {
                throw new IllegalArgumentException(CANNOT_MERGE_NON_INDEXED_LIST_ERROR_MESSAGE);
            }

            return mergeIndexedArrays(target, source);
        }

        private ArrayNode mergeIndexedArrays(ArrayNode target, ArrayNode source) {
            for (int i = 0; i < source.size(); i++) {
                JsonNode elem = source.get(i);
                if (!elem.isObject()) {
                    throw new IllegalArgumentException(LIST_OF_DICTS_ERROR_MESSAGE);
                }
                JsonNode indexNode = elem.get("index");
                if (!indexNode.isInt()) {
                    throw new IllegalArgumentException(INDEX_ERROR_MESSAGE);
                }
                int index = indexNode.asInt();
                if (index < target.size()) {
                    path.push("[" + i + "]");
                    merge(target.get(index), elem);
                    path.pop();
                } else {
                    for (int j = target.size(); j < index; j++) {
                        ObjectNode objectNode = ProxyUtil.MAPPER.createObjectNode();
                        objectNode.put("index", j);
                        target.add(objectNode);
                    }
                    target.add(elem);
                }
            }
            return target;
        }

        private void appendText(ObjectNode target, String name, JsonNode current, JsonNode value) {
            if (texts == null) {
                texts = new IdentityHashMap<>();
            }
            Map<String, StringBuilder> fields = texts.computeIfAbsent(target, k -> new HashMap<>());
            StringBuilder text = fields.get(name);
            if (text == null) {
                text = new StringBuilder(current.textValue());
                fields.put(name, text);
            }
            text.append(value.textValue());
        }

        private void flushText(ObjectNode target, String name) {
            Map<String, StringBuilder> fields = texts == null ? null : texts.get(target);
            StringBuilder text = fields == null ? null : fields.remove(name);
            if (text != null) {
                target.set(name, new TextNode(text.toString()));
            }
        }

        private void flushTexts() {
            if (texts == null) {
                return;
            }
            texts.forEach((object, fields) -> fields.forEach((name, text) -> object.set(name, new TextNode(text.toString()))));
            texts.clear();
        }

        private static boolean isText(JsonNode node) {
            return node.getNodeType() == JsonNodeType.STRING;
        }
    }

    private boolean isIndexedArray(ArrayNode array) {
        if (array.isEmpty()) {
            return false;
        }
        boolean allIndexed = true;
        boolean anyIndexed = false;

        for (JsonNode node : array) {
            if (node.isObject() && node.has("index")) {
                anyIndexed = true;
            } else {
                allIndexed = false;
            }
        }

        if (anyIndexed && !allIndexed) {
            throw new IllegalArgumentException(INCONSISTENT_INDEXED_LIST_ERROR_MESSAGE);
        }
        return allIndexed;
    }

    public void removeIndices(JsonNode node) {
        if (node == null) {
            return;
        }
        removeIndices(node, false);
    }

    private void removeIndices(JsonNode node, boolean remove) {
        if (!node.isObject() && !node.isArray()) {
            return;
        }
        boolean isArray = node.isArray();
        if (!isArray) {
            if (remove) {
                ObjectNode objectNode = (ObjectNode) node;
                objectNode.remove("index");
            }
        }

        for (var child : node) {
            removeIndices(child, isArray);
        }
    }
}
