package com.epam.aidial.core.server.tracing;

import com.epam.aidial.core.config.InterfaceDefinition;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.token.CompletionTokensDetails;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.opentelemetry.api.common.AttributeKey.booleanKey;
import static io.opentelemetry.api.common.AttributeKey.doubleKey;
import static io.opentelemetry.api.common.AttributeKey.longKey;
import static io.opentelemetry.api.common.AttributeKey.stringArrayKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;

@Slf4j
public final class GenAiTraceAttributes {
    /**
     * Any version but the invalid {@code ff}: a version Core does not know still carries the trace and the
     * parent id in the first three fields, and W3C requires a parser to read those and ignore what follows.
     */
    private static final Pattern TRACEPARENT_PATTERN = Pattern.compile(
            "(?!ff)[0-9a-f]{2}-(?!0{32})([0-9a-f]{32})-(?!0{16})([0-9a-f]{16})-[0-9a-f]{2}(?:-.*)?");
    private static final String CONVERSATION_ID_ATTRIBUTE = "gen_ai.conversation.id";
    private static final String PARENT_SPAN_ATTRIBUTE = "dial.request.parent_span.id";
    private static final String RESPONSE_STATUS_ATTRIBUTE = "gen_ai.response.status";
    private static final String API_ATTRIBUTE = "dial.api";
    private static final Pattern CAMEL_HUMP = Pattern.compile("(?<=[a-z0-9])([A-Z])");
    private static final int MAX_ATTRIBUTE_LENGTH = 256;
    private static final int MAX_ATTRIBUTE_VALUES = 32;

    private GenAiTraceAttributes() {
    }

    public static void initialize(ProxyContext context) {
        enrich(context, () -> {
            set(context, stringKey(CONVERSATION_ID_ATTRIBUTE), resolveConversationId(context));
            set(context, stringKey(PARENT_SPAN_ATTRIBUTE), parseParentSpanId(context));
        });
    }

    public static void setRequestAttributes(ProxyContext context, KnownInterface type, ObjectNode request) {
        enrich(context, () -> collectRequestAttributes(context, type, request));
    }

    private static void collectRequestAttributes(ProxyContext context, KnownInterface type, ObjectNode request) {
        setOperationAttributes(context, type, operationName(type));
        JsonNode model = type instanceof InterfaceDefinition definition ? request.at(definition.modelPointer()) : request.get("model");
        set(context, stringKey("gen_ai.request.model"), text(model));
        set(context, booleanKey("gen_ai.request.stream"), booleanValue(request.get("stream")));
        switch (type) {
            case InterfaceType.OPENAI_CHAT_COMPLETIONS -> {
                set(context, longKey("gen_ai.request.max_tokens"),
                        longValue(firstNode(request, "max_tokens", "max_completion_tokens")));
                set(context, doubleKey("gen_ai.request.temperature"), doubleValue(request.get("temperature")));
                set(context, doubleKey("gen_ai.request.top_p"), doubleValue(request.get("top_p")));
                set(context, stringArrayKey("gen_ai.request.stop_sequences"), stringList(request.get("stop")));
                set(context, longKey("gen_ai.request.choice.count"), longValue(request.get("n")));
                set(context, doubleKey("gen_ai.request.frequency_penalty"), doubleValue(request.get("frequency_penalty")));
                set(context, doubleKey("gen_ai.request.presence_penalty"), doubleValue(request.get("presence_penalty")));
                set(context, longKey("gen_ai.request.seed"), longValue(request.get("seed")));
                set(context, stringKey("gen_ai.request.reasoning.level"), text(request.get("reasoning_effort")));
            }
            case InterfaceType.OPENAI_EMBEDDINGS -> set(context, stringArrayKey("gen_ai.request.encoding_formats"),
                    stringList(firstNode(request, "encoding_format", "encoding_formats")));
            case InterfaceType.OPENAI_RESPONSES -> {
                set(context, longKey("gen_ai.request.max_tokens"), longValue(request.get("max_output_tokens")));
                set(context, doubleKey("gen_ai.request.temperature"), doubleValue(request.get("temperature")));
                set(context, doubleKey("gen_ai.request.top_p"), doubleValue(request.get("top_p")));
                set(context, stringKey("gen_ai.request.previous_response.id"),
                        text(request.get("previous_response_id")));
                set(context, stringKey("gen_ai.request.reasoning.level"),
                        text(request.path("reasoning").get("effort")));
            }
            case InterfaceType.ANTHROPIC_MESSAGES -> {
                set(context, longKey("gen_ai.request.max_tokens"), longValue(request.get("max_tokens")));
                set(context, doubleKey("gen_ai.request.temperature"), doubleValue(request.get("temperature")));
                set(context, doubleKey("gen_ai.request.top_p"), doubleValue(request.get("top_p")));
                set(context, stringArrayKey("gen_ai.request.stop_sequences"), stringList(request.get("stop_sequences")));
            }
            case InterfaceDefinition definition -> {
                // a definition gets the common attributes only
            }
        }
    }

    /**
     * @param responseId DIAL's own response id, or null when there is none to publish. The body is never parsed
     *                   for tracing: an upstream id is not what the client sees, and the outcome comes from the
     *                   client-facing status.
     */
    public static void setResponseAttributes(ProxyContext context, KnownInterface type, String responseId) {
        enrich(context, () -> {
            setOperationAttributes(context, type, operationName(type));
            collectResponseAttributes(context, responseId);
            collectUpstreamCacheAttributes(context);
        });
    }

    private static void collectResponseAttributes(ProxyContext context, String responseId) {
        set(context, stringKey("gen_ai.response.id"), responseId == null ? null : clamp(responseId));
        set(context, stringKey(RESPONSE_STATUS_ATTRIBUTE), responseStatus(context));
    }

    /**
     * What the upstream asked Core to cache, and whether Core acted on it. The upstream reporting a breakpoint path
     * is not enough on its own - Core also has to hold a hash for that path, so the two are separate facts.
     */
    private static void collectUpstreamCacheAttributes(ProxyContext context) {
        UpstreamRoute route = context.getUpstreamRoute();
        String breakpointPath = route == null ? null : route.getCacheBreakpointPath();
        if (breakpointPath == null) {
            // the upstream asked for nothing to be cached, so "stored" would be noise rather than a false
            return;
        }
        set(context, stringKey("dial.upstream.cache.breakpoint_path"), clamp(breakpointPath));
        set(context, booleanKey("dial.upstream.cache.stored"), route.isCacheEntryStored());
    }

    public static void setFetchResponseAttributes(ProxyContext context, String responseId) {
        enrich(context, () -> {
            setOperationAttributes(context, InterfaceType.OPENAI_RESPONSES, "fetch_response");
            collectResponseAttributes(context, responseId);
        });
    }

    /**
     * The outcome of a GenAI request that ended before any upstream response was collected - a rate-limit
     * rejection, a connect failure. Those paths never reach {@link #setResponseAttributes}, so without this the
     * span carries request attributes and no outcome at all, which reads the same as a request that never
     * finished. A status published from a real response always wins.
     *
     * <p>Gated on {@code dial.api}, which is published as soon as the request body is parsed: every endpoint
     * shares {@code respond}, and a {@code gen_ai.response.status} on a resource 404 or on a request rejected
     * before its GenAI surface was known describes an operation that never existed.</p>
     */
    public static void setFailureStatus(ProxyContext context, int statusCode) {
        if (statusCode >= 200 && statusCode < 300) {
            return;
        }
        enrich(context, () -> {
            Map<String, Object> attributes = context.getTracingAttributes();
            if (attributes.containsKey(API_ATTRIBUTE) && !attributes.containsKey(RESPONSE_STATUS_ATTRIBUTE)) {
                set(context, stringKey(RESPONSE_STATUS_ATTRIBUTE), "failed");
            }
        });
    }

    /**
     * The phases Core already times per request. {@code upstream_header_ms} is time to the upstream's response
     * headers, not to its first token - a DIAL application or interceptor flushes headers immediately and only
     * then starts generating, so the two differ exactly where it matters. Real time-to-first-chunk would need
     * the first SSE data frame timed, and belongs in {@code gen_ai.response.time_to_first_chunk}.
     */
    public static void setLatencyAttributes(ProxyContext context) {
        enrich(context, () -> {
            set(context, longKey("dial.latency.client_body_ms"),
                    phaseMs(context.getRequestTimestamp(), context.getRequestBodyTimestamp()));
            set(context, longKey("dial.latency.upstream_connect_ms"),
                    phaseMs(context.getRequestBodyTimestamp(), context.getProxyConnectTimestamp()));
            set(context, longKey("dial.latency.upstream_header_ms"),
                    phaseMs(context.getProxyConnectTimestamp(), context.getProxyResponseTimestamp()));
            set(context, longKey("dial.latency.upstream_body_ms"),
                    phaseMs(context.getProxyResponseTimestamp(), context.getResponseBodyTimestamp()));
        });
    }

    /**
     * @return null when the phase never happened - a request rejected before an upstream leaves its bound at 0 -
     *         or when the clock stepped backwards, as {@code calculateOperationDurationMs} also guards against.
     */
    private static Long phaseMs(long from, long to) {
        return from == 0 || to == 0 || to < from ? null : to - from;
    }

    /**
     * Mirrors the {@code X-UPSTREAM-ATTEMPTS} response header onto Core's own span, so a retried request is
     * visible in a trace without correlating it back to the client's headers.
     */
    public static void setUpstreamAttempts(ProxyContext context, int attemptCount) {
        enrich(context, () -> set(context, longKey("dial.upstream.attempts"), (long) attemptCount));
    }

    public static void setUsageAttributes(ProxyContext context, TokenUsage usage) {
        enrich(context, () -> collectUsageAttributes(context, usage));
    }

    private static void collectUsageAttributes(ProxyContext context, TokenUsage usage) {
        if (usage == null || usage.isEmpty()) {
            return;
        }
        set(context, longKey("gen_ai.usage.input_tokens"), usage.getPromptTokens());
        set(context, longKey("gen_ai.usage.output_tokens"), usage.getCompletionTokens());
        PromptTokensDetails promptDetails = usage.getPromptTokensDetails();
        if (promptDetails != null) {
            set(context, longKey("gen_ai.usage.cache_read.input_tokens"), promptDetails.getCachedTokens());
            set(context, longKey("gen_ai.usage.cache_write.input_tokens"), promptDetails.getCacheWriteTokens());
        }
        CompletionTokensDetails completionDetails = usage.getCompletionTokensDetails();
        if (completionDetails != null) {
            set(context, longKey("gen_ai.usage.reasoning.output_tokens"), completionDetails.getReasoningTokens());
        }
        set(context, longKey("dial.usage.total_tokens"), usage.getTotalTokens());
    }

    private static void setOperationAttributes(ProxyContext context, KnownInterface type, String operation) {
        set(context, stringKey("gen_ai.operation.name"), operation);
        set(context, stringKey(API_ATTRIBUTE), switch (type) {
            case InterfaceType.OPENAI_CHAT_COMPLETIONS -> "openai_chat_completions";
            case InterfaceType.OPENAI_EMBEDDINGS -> "openai_embeddings";
            case InterfaceType.OPENAI_RESPONSES -> "openai_responses";
            case InterfaceType.ANTHROPIC_MESSAGES -> "anthropic_messages";
            case InterfaceDefinition definition -> snakeCase(definition.value());
        });
        set(context, stringKey("gen_ai.provider.name"), "dial");
    }

    private static String operationName(KnownInterface type) {
        return switch (type) {
            case InterfaceType.OPENAI_CHAT_COMPLETIONS, InterfaceType.ANTHROPIC_MESSAGES -> "chat";
            case InterfaceType.OPENAI_EMBEDDINGS -> "embeddings";
            case InterfaceType.OPENAI_RESPONSES -> "generate_content";
            case InterfaceDefinition definition -> definition.genAiOperation();
        };
    }

    // openaiDecisions -> openai_decisions, the spelling of the built-in types' values
    private static String snakeCase(String value) {
        return CAMEL_HUMP.matcher(value).replaceAll("_$1").toLowerCase(Locale.ROOT);
    }

    private static String responseStatus(ProxyContext context) {
        // the client-facing status, as everywhere else on this path: DIAL may rewrite a 200 upstream,
        // and a request short-circuited before any upstream call must not read as a success
        int statusCode = context.getResponse().getStatusCode();
        return statusCode < 200 || statusCode >= 300 ? "failed" : "completed";
    }

    /**
     * Shared with the analytics log, so it must not depend on whether span enrichment is enabled.
     */
    public static String resolveConversationId(ProxyContext context) {
        TracingSettings settings = context.getTracingSettings();
        if (settings == null) {
            return null;
        }
        // TracingSettings drops blank and credential header names
        for (String header : settings.conversationIdHeaders()) {
            String value = context.getRequest().headers().get(header);
            if (value != null && !value.isBlank()) {
                String conversationId = value.trim();
                if (conversationId.length() <= MAX_ATTRIBUTE_LENGTH) {
                    return conversationId;
                }
                // an oversized value is no usable id, and truncating one would correlate unrelated requests,
                // so the next header on the priority list still gets its turn
            }
        }
        return null;
    }

    private static String parseParentSpanId(ProxyContext context) {
        String traceparent = context.getRequest().getHeader("traceparent");
        if (traceparent == null) {
            return null;
        }
        Matcher matcher = TRACEPARENT_PATTERN.matcher(traceparent);
        return matcher.matches() ? matcher.group(2) : null;
    }

    public static boolean isEnabled(ProxyContext context) {
        TracingSettings settings = context.getTracingSettings();
        return settings != null && settings.genAiSpanAttributes();
    }

    /**
     * Opt-in observability runs on the critical path - {@code collectTokenUsage} is called synchronously
     * before the client response is completed - so a tracing failure must never fail a request.
     */
    private static void enrich(ProxyContext context, Runnable enrichment) {
        if (!isEnabled(context)) {
            return;
        }
        try {
            enrichment.run();
        } catch (Throwable e) {
            log.warn("Failed to set GenAI trace attributes", e);
        }
    }

    private static <T> void set(ProxyContext context, AttributeKey<T> key, T value) {
        if (value == null) {
            return;
        }
        context.getTracingAttributes().put(key.getKey(), value);
        if (context.isChildPass() && !context.isAliasTargetPass()) {
            // a pass served in process has no server span of its own: the current one is its plugin's pass. The target
            // pass of an alias call writes on the alias pass's span, which then shows the target's values
            return;
        }
        Span span = Span.current();
        if (span.isRecording()) {
            span.setAttribute(key, value);
        }
    }

    private static Long longValue(JsonNode node) {
        return node != null && node.isNumber() && node.canConvertToLong() ? node.longValue() : null;
    }

    private static Double doubleValue(JsonNode node) {
        return node != null && node.isNumber() ? node.doubleValue() : null;
    }

    private static Boolean booleanValue(JsonNode node) {
        return node != null && node.isBoolean() ? node.booleanValue() : null;
    }

    private static List<String> stringList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                if (values.size() >= MAX_ATTRIBUTE_VALUES) {
                    break;
                }
                addText(values, item);
            }
        } else {
            addText(values, node);
        }
        return values.isEmpty() ? null : values;
    }

    private static JsonNode firstNode(ObjectNode request, String... names) {
        for (String name : names) {
            JsonNode node = request.get(name);
            if (node != null && !node.isNull()) {
                return node;
            }
        }
        return null;
    }

    private static String text(JsonNode node) {
        String value = node == null || !node.isTextual() ? null : node.asText();
        return value == null || value.isBlank() ? null : clamp(value);
    }

    /**
     * Model names, response ids and stop sequences are caller- or upstream-controlled and unbounded,
     * and every attribute is replayed onto each log record of the request.
     */
    private static String clamp(String value) {
        return value.length() <= MAX_ATTRIBUTE_LENGTH ? value : value.substring(0, MAX_ATTRIBUTE_LENGTH);
    }

    private static void addText(List<String> values, JsonNode node) {
        String value = text(node);
        if (value != null) {
            values.add(value);
        }
    }
}
