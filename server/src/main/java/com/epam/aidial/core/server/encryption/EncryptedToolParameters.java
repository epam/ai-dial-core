package com.epam.aidial.core.server.encryption;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeSet;
import javax.annotation.Nullable;

/**
 * The top-level parameters of Responses API function tools whose schema marks them {@code "encrypted": true}: the
 * model writes ciphertext into these arguments of a {@code function_call}. Read from the {@code tools} of a request or
 * of a response object, including the functions of a {@code namespace} tool. Kept in a response mapping as a list of
 * {@link Tool} in JSON, so a stored response read back is stamped like the answer that created it.
 */
public final class EncryptedToolParameters {

    public static final EncryptedToolParameters EMPTY = new EncryptedToolParameters(Map.of());

    private record ToolKey(@Nullable String namespace, String name) {
    }

    /**
     * One tool's encrypted parameters, the JSON shape of this class. Unknown fields are ignored, so a node reads the
     * mapping of a newer one.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Tool(@Nullable String namespace, String name, Set<String> parameters) {
    }

    private final Map<ToolKey, Set<String>> parametersByTool;

    private EncryptedToolParameters(Map<ToolKey, Set<String>> parametersByTool) {
        this.parametersByTool = parametersByTool;
    }

    public static EncryptedToolParameters from(@Nullable JsonNode tools) {
        if (tools == null || !tools.isArray()) {
            return EMPTY;
        }
        Map<ToolKey, Set<String>> parametersByTool = new HashMap<>();
        for (JsonNode tool : tools) {
            String type = tool.path("type").asText();
            if ("function".equals(type)) {
                collect(parametersByTool, null, tool);
            } else if ("namespace".equals(type) && tool.path("name").isTextual()) {
                for (JsonNode function : tool.path("tools")) {
                    if ("function".equals(function.path("type").asText())) {
                        collect(parametersByTool, tool.path("name").asText(), function);
                    }
                }
            }
        }
        return parametersByTool.isEmpty() ? EMPTY : new EncryptedToolParameters(parametersByTool);
    }

    private static void collect(Map<ToolKey, Set<String>> parametersByTool, @Nullable String namespace, JsonNode function) {
        if (!function.path("name").isTextual()) {
            return;
        }
        Set<String> encrypted = null;
        for (Entry<String, JsonNode> property : function.path("parameters").path("properties").properties()) {
            if (property.getValue().path("encrypted").asBoolean(false)) {
                if (encrypted == null) {
                    encrypted = new TreeSet<>();
                }
                encrypted.add(property.getKey());
            }
        }
        if (encrypted != null) {
            parametersByTool.put(new ToolKey(namespace, function.path("name").asText()), encrypted);
        }
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static EncryptedToolParameters fromTools(@Nullable List<Tool> tools) {
        if (tools == null || tools.isEmpty()) {
            return EMPTY;
        }
        Map<ToolKey, Set<String>> parametersByTool = new HashMap<>();
        for (Tool tool : tools) {
            if (tool.name() != null && tool.parameters() != null && !tool.parameters().isEmpty()) {
                parametersByTool.put(new ToolKey(tool.namespace(), tool.name()), new TreeSet<>(tool.parameters()));
            }
        }
        return parametersByTool.isEmpty() ? EMPTY : new EncryptedToolParameters(parametersByTool);
    }

    @JsonValue
    public List<Tool> toTools() {
        return parametersByTool.entrySet().stream()
                .map(entry -> new Tool(entry.getKey().namespace(), entry.getKey().name(), entry.getValue()))
                .sorted(Comparator.comparing((Tool tool) -> String.valueOf(tool.namespace())).thenComparing(Tool::name))
                .toList();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EncryptedToolParameters parameters && parametersByTool.equals(parameters.parametersByTool);
    }

    @Override
    public int hashCode() {
        return parametersByTool.hashCode();
    }

    public boolean isEmpty() {
        return parametersByTool.isEmpty();
    }

    /**
     * Returns the parameters of both; a tool both have gets the parameters either marks.
     */
    public EncryptedToolParameters merge(EncryptedToolParameters other) {
        if (other.isEmpty()) {
            return this;
        }
        if (isEmpty()) {
            return other;
        }
        Map<ToolKey, Set<String>> merged = new HashMap<>(parametersByTool);
        other.parametersByTool.forEach((tool, parameters) -> merged.merge(tool, parameters, (mine, theirs) -> {
            Set<String> union = new TreeSet<>(mine);
            union.addAll(theirs);
            return union;
        }));
        return new EncryptedToolParameters(merged);
    }

    /**
     * Returns the encrypted parameters of the tool a {@code function_call} item calls, by its {@code namespace} and
     * {@code name}; empty for any other item.
     */
    public Set<String> resolveFor(JsonNode item) {
        if (isEmpty() || !"function_call".equals(item.path("type").asText()) || !item.path("name").isTextual()) {
            return Set.of();
        }
        String namespace = item.path("namespace").isTextual() ? item.path("namespace").asText() : null;
        return parametersByTool.getOrDefault(new ToolKey(namespace, item.path("name").asText()), Set.of());
    }
}
