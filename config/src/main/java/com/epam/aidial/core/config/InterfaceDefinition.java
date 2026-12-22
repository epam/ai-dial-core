package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.Getter;
import lombok.Singular;
import lombok.experimental.Delegate;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The APIs Core serves from a {@link Definition} alone, with no controller of its own: a JSON request naming the
 * deployment in its body, answered with one JSON body. Core selects the deployment, checks access, consent and limits,
 * forwards the request pass-through to the url the deployment's {@code interfaces} entry resolves to, with the upstream
 * in the {@code X-UPSTREAM-*} headers, charges the usage the answer reports, prices it by the deployment's
 * {@code pricing} and writes the analytics row. The answer is never streamed, no interceptor runs, and no DIAL file the
 * body names is shared with the deployment.
 *
 * <p>Adding a constant is all it takes to serve an API: its routes, its {@code interfaces} key, its upstream path, its
 * usage and its cached prefix follow from the definition, whose accessors a constant offers as its own.
 */
public enum InterfaceDefinition implements KnownInterface {

    /** <a href="https://developers.openai.com/api/docs/guides/decisions">OpenAI Decisions API</a>, also served by Azure OpenAI. */
    OPENAI_DECISIONS(builder()
            .value("openaiDecisions")
            .displayName("OpenAI decisions")
            .genAiOperation("decisions")
            .operation(Operation.post("postOpenaiDecisions", "/openai/v1/decisions", "/v1/decisions"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(UsagePaths.RESPONSES)
            .fieldsHashingOrder(List.of("prefix.body.input"))),

    /** <a href="https://aistudio.google.com/api-reference/decisions">Gemini Decisions API</a>. */
    GEMINI_DECISIONS(builder()
            .value("geminiDecisions")
            .displayName("Gemini decisions")
            .genAiOperation("decisions")
            .operation(Operation.post("postGeminiDecisions", "/gemini/v1beta/decisions", "/v1beta/decisions"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(new UsagePaths("/usage/total_input_tokens", "/usage/total_output_tokens", "/usage/total_tokens",
                    "/usage/total_cached_tokens", null))
            .fieldsHashingOrder(List.of("prefix.body.input"))),

    /**
     * <a href="https://docs.typesafe.ai/api/system-one">TypeSafe System One API</a>. Microsoft Foundry serves it under
     * {@code /providers/microsoft} and Databricks under {@code /ai-gateway/typesafe}: an upstream whose {@code baseUrl}
     * ends in that prefix reaches either.
     */
    TYPESAFE_SYSTEM_ONE(builder()
            .value("typesafeSystemOne")
            .displayName("TypeSafe System One")
            .genAiOperation("decisions")
            .operation(Operation.post("postTypesafeSystemOne", "/typesafe/v1/systemone", "/v1/systemone"))
            .modelPointer(JsonPointer.compile("/model"))
            .usagePaths(new UsagePaths("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens", null, null)));

    @Getter
    @Delegate
    private final Definition definition;

    InterfaceDefinition(Definition.DefinitionBuilder builder) {
        this.definition = builder.build();
    }

    private static Definition.DefinitionBuilder builder() {
        return Definition.builder();
    }

    @Override
    public String getValue() {
        return definition.value();
    }

    @Override
    public List<String> getFieldsHashingOrder() {
        return definition.fieldsHashingOrder();
    }

    /** The definition serving the request path, or null when none does. */
    @Nullable
    public static InterfaceDefinition findByPath(String requestPath) {
        for (InterfaceDefinition definition : values()) {
            if (definition.findOperation(requestPath) != null) {
                return definition;
            }
        }
        return null;
    }

    /**
     * What distinguishes one API from another.
     *
     * @param value              the key in {@code interfaces}, e.g. {@code openaiDecisions}
     * @param displayName        names the API in the messages Core answers with, e.g. {@code OpenAI decisions}
     * @param genAiOperation     the {@code gen_ai.operation.name} of the request's span
     * @param operations         the operations Core serves the API with, each at a route of Core and the path the provider serves it at
     * @param modelPointer       where the request body names the deployment, e.g. {@code /model}; required
     * @param usagePaths         where the answer reports what the call is charged for; required, as a wrong default would bill wrongly
     * @param fieldsHashingOrder the request nodes a cached prefix is built from, see {@link KnownInterface#getFieldsHashingOrder()}:
     *                           none unless given, so no request of the API is pinned to an upstream
     */
    @Builder
    public record Definition(
            String value,
            String displayName,
            String genAiOperation,
            @Singular List<Operation> operations,
            JsonPointer modelPointer,
            UsagePaths usagePaths,
            List<String> fieldsHashingOrder) {

        public Definition {
            operations = List.copyOf(operations);
            Objects.requireNonNull(modelPointer, () -> "Interface definition " + value + " declares no model");
            Objects.requireNonNull(usagePaths, () -> "Interface definition " + value + " declares no usage");
            fieldsHashingOrder = fieldsHashingOrder == null ? List.of() : List.copyOf(fieldsHashingOrder);
        }

        /** The operation served at the request path, or null when none is. */
        @Nullable
        public Operation findOperation(String requestPath) {
            for (Operation operation : operations) {
                if (operation.matches(requestPath)) {
                    return operation;
                }
            }
            return null;
        }
    }

    /**
     * An operation of the API: the route Core serves it at and the path the provider serves it at.
     *
     * @param name    the key of the operation in {@code interfaces.<value>.overridePaths}, e.g. {@code postOpenaiDecisions}
     * @param method  the HTTP method
     * @param path    the request path Core serves the operation at, e.g. {@code /openai/v1/decisions}
     * @param apiPath the path the API's own spec serves the operation at, with no DIAL ingress keyword in front of it,
     *                e.g. {@code /v1/decisions}: appended to {@code Upstream#baseUrl}, it addresses a provider that hosts
     *                the API where its spec says it should be
     */
    public record Operation(String name, String method, String path, String apiPath) {

        // Core's routes take a path with any number of leading slashes
        private static final Pattern LEADING_SLASHES = Pattern.compile("^/+");

        public static Operation post(String name, String path, String apiPath) {
            return new Operation(name, "POST", path, apiPath);
        }

        public boolean matches(String requestPath) {
            return path.equals(LEADING_SLASHES.matcher(requestPath).replaceFirst("/"));
        }
    }

    /**
     * Where the answer reports the token counters of a call. A counter the answer lacks counts as {@code 0}, and a total
     * it lacks as the prompt and the completion tokens together: an API that reports no total is still charged to token
     * limits.
     *
     * @param cachedReadTokens  null for an API that reports no cache reads
     * @param cachedWriteTokens null for an API that reports no cache writes
     */
    public record UsagePaths(JsonPointer promptTokens, JsonPointer completionTokens, JsonPointer totalTokens,
                             @Nullable JsonPointer cachedReadTokens, @Nullable JsonPointer cachedWriteTokens) {

        /** The counters of an OpenAI Responses API and OpenAI Decisions API {@code usage}. */
        public static final UsagePaths RESPONSES = new UsagePaths("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens",
                "/usage/input_tokens_details/cached_tokens", "/usage/input_tokens_details/cache_write_tokens");

        public UsagePaths(String promptTokens, String completionTokens, String totalTokens,
                          @Nullable String cachedReadTokens, @Nullable String cachedWriteTokens) {
            this(JsonPointer.compile(promptTokens), JsonPointer.compile(completionTokens), JsonPointer.compile(totalTokens),
                    cachedReadTokens == null ? null : JsonPointer.compile(cachedReadTokens),
                    cachedWriteTokens == null ? null : JsonPointer.compile(cachedWriteTokens));
        }

        public long promptTokens(JsonNode answer) {
            return count(promptTokens, answer);
        }

        public long completionTokens(JsonNode answer) {
            return count(completionTokens, answer);
        }

        public long totalTokens(JsonNode answer) {
            JsonNode total = answer.at(totalTokens);
            return total.isNumber() ? total.asLong() : promptTokens(answer) + completionTokens(answer);
        }

        public long cachedReadTokens(JsonNode answer) {
            return count(cachedReadTokens, answer);
        }

        public long cachedWriteTokens(JsonNode answer) {
            return count(cachedWriteTokens, answer);
        }

        private static long count(@Nullable JsonPointer pointer, JsonNode answer) {
            return pointer == null ? 0 : answer.at(pointer).asLong(0);
        }
    }
}
