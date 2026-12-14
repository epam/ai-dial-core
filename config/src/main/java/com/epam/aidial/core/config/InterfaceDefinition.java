package com.epam.aidial.core.config;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.Singular;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An API Core serves from this declaration alone, with no controller of its own: a JSON request naming the deployment
 * in its body, answered with one JSON body. Core selects the deployment, checks access, consent and limits, forwards the
 * request pass-through to the url the deployment's {@code interfaces} entry resolves to, with the upstream in the
 * {@code X-UPSTREAM-*} headers, charges the usage the answer reports, prices it by the deployment's {@code pricing} and
 * writes the analytics row. The answer is never streamed, no interceptor runs, and no DIAL file the body names is
 * shared with the deployment.
 *
 * <p>A definition is registered in {@link InterfaceDefinitions#values()}.
 *
 * @param value              the key in {@code interfaces}, e.g. {@code openaiDecisions}
 * @param title              names the API in the messages Core answers with, e.g. {@code OpenAI decisions}
 * @param operation          the {@code gen_ai.operation.name} of the request's span
 * @param endpoints          the routes Core serves the API at, each with the path the provider serves it at
 * @param model              where the request body names the deployment, e.g. {@code /model}; required
 * @param usage              where the answer reports what the call is charged for; required, as a wrong default would bill wrongly
 * @param fieldsHashingOrder the request nodes a cached prefix is built from, see {@link KnownInterface#getFieldsHashingOrder()}:
 *                           none unless given, so no request of the API is pinned to an upstream
 */
@Builder
public record InterfaceDefinition(
        String value,
        String title,
        String operation,
        @Singular List<Endpoint> endpoints,
        JsonPointer model,
        Usage usage,
        List<String> fieldsHashingOrder) implements KnownInterface {

    public InterfaceDefinition {
        endpoints = List.copyOf(endpoints);
        Objects.requireNonNull(model, () -> "API definition " + value + " declares no model");
        Objects.requireNonNull(usage, () -> "API definition " + value + " declares no usage");
        fieldsHashingOrder = fieldsHashingOrder == null ? List.of() : List.copyOf(fieldsHashingOrder);
    }

    @Override
    public String getValue() {
        return value;
    }

    @Override
    public List<String> getFieldsHashingOrder() {
        return fieldsHashingOrder;
    }

    /** The endpoint serving the request path, or null when none does. */
    @Nullable
    public Endpoint findEndpoint(String requestPath) {
        for (Endpoint endpoint : endpoints) {
            if (endpoint.matches(requestPath)) {
                return endpoint;
            }
        }
        return null;
    }

    /**
     * A route of the API and where the provider serves it.
     *
     * @param name    the key of the operation in {@code interfaces.<value>.overridePaths}, e.g. {@code postOpenaiDecisions}
     * @param method  the HTTP method
     * @param path    the request path Core serves the operation at, e.g. {@code /openai/v1/decisions}
     * @param apiPath the path the API's own spec serves the operation at, with no DIAL ingress keyword in front of it,
     *                e.g. {@code /v1/decisions}: appended to {@code Upstream#baseUrl}, it addresses a provider that hosts
     *                the API where its spec says it should be
     */
    public record Endpoint(String name, String method, String path, String apiPath) {

        // Core's routes take a path with any number of leading slashes
        private static final Pattern LEADING_SLASHES = Pattern.compile("^/+");

        public static Endpoint post(String name, String path, String apiPath) {
            return new Endpoint(name, "POST", path, apiPath);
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
    public record Usage(JsonPointer promptTokens, JsonPointer completionTokens, JsonPointer totalTokens,
                        @Nullable JsonPointer cachedReadTokens, @Nullable JsonPointer cachedWriteTokens) {

        /** The counters of an OpenAI Responses API and OpenAI Decisions API {@code usage}. */
        public static final Usage RESPONSES = new Usage("/usage/input_tokens", "/usage/output_tokens", "/usage/total_tokens",
                "/usage/input_tokens_details/cached_tokens", "/usage/input_tokens_details/cache_write_tokens");

        public Usage(String promptTokens, String completionTokens, String totalTokens,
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
