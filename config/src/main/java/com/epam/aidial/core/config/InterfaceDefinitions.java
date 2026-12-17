package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import jakarta.annotation.Nullable;

import java.util.List;

/**
 * The {@link InterfaceDefinition}s Core serves. Adding one to {@link #values()} is all it takes to serve an API: its routes, its
 * {@code interfaces} key, its upstream path, its usage and its cached prefix follow from the definition.
 */
public final class InterfaceDefinitions {

    /** <a href="https://developers.openai.com/api/docs/guides/decisions">OpenAI Decisions API</a>, also served by Azure OpenAI. */
    public static final InterfaceDefinition OPENAI_DECISIONS = InterfaceDefinition.builder()
            .value("openaiDecisions")
            .displayName("OpenAI decisions")
            .genAiOperation("decisions")
            .operation(InterfaceDefinition.Operation.post("postOpenaiDecisions", "/openai/v1/decisions", "/v1/decisions"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(InterfaceDefinition.UsagePaths.RESPONSES)
            .fieldsHashingOrder(List.of("prefix.body.input"))
            .build();

    /** <a href="https://aistudio.google.com/api-reference/decisions">Gemini Decisions API</a>. */
    public static final InterfaceDefinition GEMINI_DECISIONS = InterfaceDefinition.builder()
            .value("geminiDecisions")
            .displayName("Gemini decisions")
            .genAiOperation("decisions")
            .operation(InterfaceDefinition.Operation.post("postGeminiDecisions", "/gemini/v1beta/decisions", "/v1beta/decisions"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(new InterfaceDefinition.UsagePaths("/usage/total_input_tokens", "/usage/total_output_tokens", "/usage/total_tokens",
                    "/usage/total_cached_tokens", null))
            .fieldsHashingOrder(List.of("prefix.body.input"))
            .build();

    /**
     * <a href="https://docs.typesafe.ai/api/system-one">TypeSafe System One API</a>. Microsoft Foundry serves it under
     * {@code /providers/microsoft} and Databricks under {@code /ai-gateway/typesafe}: an upstream whose {@code baseUrl}
     * ends in that prefix reaches either.
     */
    public static final InterfaceDefinition TYPESAFE_SYSTEM_ONE = InterfaceDefinition.builder()
            .value("typesafeSystemOne")
            .displayName("TypeSafe System One")
            .genAiOperation("decisions")
            .operation(InterfaceDefinition.Operation.post("postTypesafeSystemOne", "/typesafe/v1/systemone", "/v1/systemone"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(new InterfaceDefinition.UsagePaths("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens", null, null))
            .build();

    private static final List<InterfaceDefinition> ALL = List.of(OPENAI_DECISIONS, GEMINI_DECISIONS, TYPESAFE_SYSTEM_ONE);

    private InterfaceDefinitions() {
    }

    /** Every definition Core serves. */
    public static List<InterfaceDefinition> values() {
        return ALL;
    }

    /** The definition serving the request path, or null when none does. */
    @Nullable
    public static InterfaceDefinition findByPath(String requestPath) {
        for (InterfaceDefinition definition : ALL) {
            if (definition.findOperation(requestPath) != null) {
                return definition;
            }
        }
        return null;
    }
}
