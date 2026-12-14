package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import jakarta.annotation.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * The {@link ApiDefinition}s Core serves. Adding one to {@link #ALL} is all it takes to serve an API: its routes, its
 * {@code interfaces} key, its upstream path, its usage and its cached prefix follow from the definition.
 */
public final class ApiDefinitions {

    /** <a href="https://developers.openai.com/api/docs/guides/decisions">OpenAI Decisions API</a>, also served by Azure OpenAI. */
    public static final ApiDefinition OPENAI_DECISIONS = ApiDefinition.builder()
            .value("openaiDecisions")
            .title("OpenAI decisions")
            .operation("decisions")
            .endpoint(ApiDefinition.Endpoint.post("postOpenaiDecisions", "/openai/v1/decisions"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1/decisions")
            .usage(ApiDefinition.Usage.RESPONSES)
            .fieldsHashingOrder(List.of("prefix.body.input"))
            .build();

    /** <a href="https://aistudio.google.com/api-reference/decisions">Gemini Decisions API</a>. */
    public static final ApiDefinition GEMINI_DECISIONS = ApiDefinition.builder()
            .value("geminiDecisions")
            .title("Gemini decisions")
            .operation("decisions")
            .endpoint(ApiDefinition.Endpoint.post("postGeminiDecisions", "/gemini/v1beta/decisions"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1beta/decisions")
            .usage(new ApiDefinition.Usage("/usage/total_input_tokens", "/usage/total_output_tokens", "/usage/total_tokens",
                    "/usage/total_cached_tokens", null))
            .fieldsHashingOrder(List.of("prefix.body.input"))
            .build();

    /**
     * <a href="https://docs.typesafe.ai/api/system-one">TypeSafe System One API</a>. Microsoft Foundry serves it under
     * {@code /providers/microsoft} and Databricks under {@code /ai-gateway/typesafe}: an upstream whose {@code baseUrl}
     * ends in that prefix reaches either.
     */
    public static final ApiDefinition TYPESAFE_SYSTEM_ONE = ApiDefinition.builder()
            .value("typesafeSystemOne")
            .title("TypeSafe System One")
            .operation("decisions")
            .endpoint(ApiDefinition.Endpoint.post("postTypesafeSystemOne", "/typesafe/v1/systemone"))
            .model(JsonPointer.compile("/model"))
            .apiPath("/v1/systemone")
            .usage(new ApiDefinition.Usage("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens", null, null))
            .build();

    public static final List<ApiDefinition> ALL = List.of(OPENAI_DECISIONS, GEMINI_DECISIONS, TYPESAFE_SYSTEM_ONE);

    static final List<ApiInterface> INTERFACES = Stream.concat(Arrays.stream(InterfaceType.values()), ALL.stream())
            .map(ApiInterface.class::cast)
            .toList();

    private ApiDefinitions() {
    }

    /** The definition serving the request path, or null when none does. */
    @Nullable
    public static ApiDefinition findByPath(String requestPath) {
        for (ApiDefinition definition : ALL) {
            if (definition.findEndpoint(requestPath) != null) {
                return definition;
            }
        }
        return null;
    }
}
