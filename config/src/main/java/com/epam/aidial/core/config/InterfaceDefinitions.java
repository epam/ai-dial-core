package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import jakarta.annotation.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * The {@link InterfaceDefinition}s Core serves. Adding one to {@link #ALL} is all it takes to serve an API: its routes, its
 * {@code interfaces} key, its upstream path, its usage and its cached prefix follow from the definition.
 */
public final class InterfaceDefinitions {

    /** <a href="https://developers.openai.com/api/docs/guides/decisions">OpenAI Decisions API</a>, also served by Azure OpenAI. */
    public static final InterfaceDefinition OPENAI_DECISIONS = InterfaceDefinition.builder()
            .value("openaiDecisions")
            .title("OpenAI decisions")
            .operation("decisions")
            .endpoint(InterfaceDefinition.Endpoint.post("postOpenaiDecisions", "/openai/v1/decisions"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1/decisions")
            .usage(InterfaceDefinition.Usage.RESPONSES)
            .fieldsHashingOrder(List.of("prefix.body.input"))
            .build();

    /** <a href="https://aistudio.google.com/api-reference/decisions">Gemini Decisions API</a>. */
    public static final InterfaceDefinition GEMINI_DECISIONS = InterfaceDefinition.builder()
            .value("geminiDecisions")
            .title("Gemini decisions")
            .operation("decisions")
            .endpoint(InterfaceDefinition.Endpoint.post("postGeminiDecisions", "/gemini/v1beta/decisions"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1beta/decisions")
            .usage(new InterfaceDefinition.Usage("/usage/total_input_tokens", "/usage/total_output_tokens", "/usage/total_tokens",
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
            .title("TypeSafe System One")
            .operation("decisions")
            .endpoint(InterfaceDefinition.Endpoint.post("postTypesafeSystemOne", "/typesafe/v1/systemone"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1/systemone")
            .usage(new InterfaceDefinition.Usage("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens", null, null))
            .build();

    public static final List<InterfaceDefinition> ALL = List.of(OPENAI_DECISIONS, GEMINI_DECISIONS, TYPESAFE_SYSTEM_ONE);

    static final List<KnownInterface> INTERFACES = Stream.concat(Arrays.stream(InterfaceType.values()), ALL.stream())
            .map(KnownInterface.class::cast)
            .toList();

    private InterfaceDefinitions() {
    }

    /** The definition serving the request path, or null when none does. */
    @Nullable
    public static InterfaceDefinition findByPath(String requestPath) {
        for (InterfaceDefinition definition : ALL) {
            if (definition.findEndpoint(requestPath) != null) {
                return definition;
            }
        }
        return null;
    }
}
