package com.epam.aidial.core.server.tracing;

import com.epam.aidial.core.config.InterfaceDefinitions;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.server.proxy.embedded.EmbeddedServerRequest;
import com.epam.aidial.core.server.token.CompletionTokensDetails;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static io.opentelemetry.api.common.AttributeKey.longKey;
import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GenAiTraceAttributesTest {

    @Test
    void initializeCollectsConversationAndIncomingParentSpan() {
        Proxy proxy = proxy(enabledSettings());
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add("thread-id", "conversation-1");
        when(request.headers()).thenReturn(headers);
        when(request.getHeader("traceparent"))
                .thenReturn("00-11111111111111111111111111111111-2222222222222222-01");
        ProxyContext context = context(proxy, request);

        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.initialize(context);

            assertEquals("conversation-1", context.getTracingAttributes().get("gen_ai.conversation.id"));
            assertEquals("2222222222222222",
                    context.getTracingAttributes().get("dial.request.parent_span.id"));
            verify(span).setAttribute(stringKey("gen_ai.conversation.id"), "conversation-1");
            verify(span).setAttribute(stringKey("dial.request.parent_span.id"), "2222222222222222");
        }
    }

    @Test
    void initializeDoesNothingWhenGenAiAttributesAreDisabled() {
        Proxy proxy = proxy(TracingSettings.from(new JsonObject()));
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(request.getHeader("thread-id")).thenReturn("conversation-1");
        when(request.getHeader("traceparent"))
                .thenReturn("00-11111111111111111111111111111111-2222222222222222-01");
        ProxyContext context = context(proxy, request);

        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.initialize(context);

            assertTrue(context.getTracingAttributes().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "x-claude-code-session-id",
            "thread-id",
            "x-session-id",
            "x-dial-client-channel-id",
            "X-CONVERSATION-ID"
    })
    void initializeMapsEveryDefaultConversationHeader(String header) {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add(header, " conversation-1 ");
        when(request.headers()).thenReturn(headers);
        ProxyContext context = context(proxy(enabledSettings()), request);

        GenAiTraceAttributes.initialize(context);

        assertEquals("conversation-1", context.getTracingAttributes().get("gen_ai.conversation.id"));
    }

    @Test
    void initializeOmitsOversizedConversationHeader() {
        HttpServerRequest oversized = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap oversizedHeaders = MultiMap.caseInsensitiveMultiMap();
        oversizedHeaders.add("thread-id", "x".repeat(257));
        when(oversized.headers()).thenReturn(oversizedHeaders);
        ProxyContext context = context(proxy(enabledSettings()), oversized);

        GenAiTraceAttributes.initialize(context);

        assertFalse(context.getTracingAttributes().containsKey("gen_ai.conversation.id"));
    }

    @Test
    void resolveConversationIdFallsBackToTheNextHeaderPastAnOversizedOne() {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add("x-claude-code-session-id", "x".repeat(257));
        headers.add("thread-id", " ");
        headers.add("x-session-id", "session-1");
        when(request.headers()).thenReturn(headers);

        assertEquals("session-1", GenAiTraceAttributes.resolveConversationId(context(proxy(enabledSettings()), request)));
    }

    @Test
    void resolveConversationIdIgnoresTheSpanAttributesSwitch() {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add("thread-id", "conversation-1");
        when(request.headers()).thenReturn(headers);
        TracingSettings settings = TracingSettings.from(new JsonObject()
                .put("conversationIdHeaders", new JsonArray().add("thread-id")));

        assertEquals("conversation-1", GenAiTraceAttributes.resolveConversationId(context(proxy(settings), request)));
    }

    @Test
    void resolveConversationIdIsNullWithoutTracingSettings() {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add("thread-id", "conversation-1");
        when(request.headers()).thenReturn(headers);

        assertNull(GenAiTraceAttributes.resolveConversationId(context(proxy(null), request)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"00-invalid", "00-00000000000000000000000000000000-2222222222222222-01",
            "ff-11111111111111111111111111111111-2222222222222222-01"})
    void initializeOmitsInvalidTraceparent(String traceparent) {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        when(request.headers()).thenReturn(headers);
        when(request.getHeader("traceparent")).thenReturn(traceparent);
        ProxyContext context = context(proxy(enabledSettings()), request);

        GenAiTraceAttributes.initialize(context);

        assertFalse(context.getTracingAttributes().containsKey("dial.request.parent_span.id"));
    }

    @Test
    void setRequestAttributesCoversChatCompletions() throws Exception {
        ProxyContext context = context(proxy(enabledSettings()));
        var tree = ProxyUtil.MAPPER.readTree("""
                {"model":"gpt-4","stream":true,"max_tokens":100,"temperature":0.2,"top_p":0.8,
                 "stop":["stop","length"],"n":2,"frequency_penalty":0.1,"presence_penalty":0.2,
                 "seed":42,"reasoning_effort":"high"}
                """);

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, (ObjectNode) tree);

        assertEquals("chat", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_chat_completions", context.getTracingAttributes().get("dial.api"));
        assertEquals("gpt-4", context.getTracingAttributes().get("gen_ai.request.model"));
        assertEquals(Boolean.TRUE, context.getTracingAttributes().get("gen_ai.request.stream"));
        assertEquals(100L, context.getTracingAttributes().get("gen_ai.request.max_tokens"));
        assertEquals(0.2D, context.getTracingAttributes().get("gen_ai.request.temperature"));
        assertEquals(0.8D, context.getTracingAttributes().get("gen_ai.request.top_p"));
        assertEquals(List.of("stop", "length"), context.getTracingAttributes().get("gen_ai.request.stop_sequences"));
        assertEquals(2L, context.getTracingAttributes().get("gen_ai.request.choice.count"));
        assertEquals(0.1D, context.getTracingAttributes().get("gen_ai.request.frequency_penalty"));
        assertEquals(0.2D, context.getTracingAttributes().get("gen_ai.request.presence_penalty"));
        assertEquals(42L, context.getTracingAttributes().get("gen_ai.request.seed"));
        assertEquals("high", context.getTracingAttributes().get("gen_ai.request.reasoning.level"));
    }

    @Test
    void setRequestAttributesCoversEmbeddings() throws Exception {
        ProxyContext context = context(proxy(enabledSettings()));
        var tree = ProxyUtil.MAPPER.readTree("{\"model\":\"embedding\",\"encoding_format\":\"base64\"}");

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_EMBEDDINGS, (ObjectNode) tree);

        assertEquals("embeddings", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_embeddings", context.getTracingAttributes().get("dial.api"));
        assertEquals("embedding", context.getTracingAttributes().get("gen_ai.request.model"));
        assertEquals(List.of("base64"), context.getTracingAttributes().get("gen_ai.request.encoding_formats"));
    }

    @Test
    void setRequestAttributesCoversResponsesCreate() throws Exception {
        ProxyContext context = context(proxy(enabledSettings()));
        var tree = ProxyUtil.MAPPER.readTree("""
                {"model":"gpt-4","stream":true,"max_output_tokens":100,"temperature":0.2,
                 "top_p":0.8,"previous_response_id":"resp_1","reasoning":{"effort":"low"}}
                """);

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_RESPONSES, (ObjectNode) tree);

        assertEquals("generate_content", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_responses", context.getTracingAttributes().get("dial.api"));
        assertEquals(100L, context.getTracingAttributes().get("gen_ai.request.max_tokens"));
        assertEquals("resp_1", context.getTracingAttributes().get("gen_ai.request.previous_response.id"));
        assertEquals("low", context.getTracingAttributes().get("gen_ai.request.reasoning.level"));
    }

    @Test
    void setRequestAttributesCoversAnthropicMessages() throws Exception {
        ProxyContext context = context(proxy(enabledSettings()));
        var tree = ProxyUtil.MAPPER.readTree("""
                {"model":"claude","stream":true,"max_tokens":100,"temperature":0.2,
                 "top_p":0.8,"stop_sequences":["end_turn"]}
                """);

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.ANTHROPIC_MESSAGES, (ObjectNode) tree);

        assertEquals("chat", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("anthropic_messages", context.getTracingAttributes().get("dial.api"));
        assertEquals(List.of("end_turn"), context.getTracingAttributes().get("gen_ai.request.stop_sequences"));
    }

    @Test
    void setRequestAttributesCoversDecisionsWithTheCommonAttributesOnly() throws Exception {
        ProxyContext context = context(proxy(enabledSettings()));
        var tree = ProxyUtil.MAPPER.readTree("""
                {"model":"gpt-6-luna","input":"hi","questions":[{"type":"predicate","name":"q","instructions":"ok?"}]}
                """);

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceDefinitions.OPENAI_DECISIONS, (ObjectNode) tree);

        assertEquals("decisions", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_decisions", context.getTracingAttributes().get("dial.api"));
        assertEquals("gpt-6-luna", context.getTracingAttributes().get("gen_ai.request.model"));
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.request.max_tokens"));
    }

    @Test
    void setResponseAttributesPublishesOperationAndClientStatusOnly() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals("chat", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_chat_completions", context.getTracingAttributes().get("dial.api"));
        assertEquals("completed", context.getTracingAttributes().get("gen_ai.response.status"));
        // these would need the response body parsed
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.id"));
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.model"));
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.finish_reasons"));
    }

    @Test
    void setResponseAttributesPublishesTheClientFacingId() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, "dial-1");

        assertEquals("dial-1", context.getTracingAttributes().get("gen_ai.response.id"));
    }

    @Test
    void setResponseAttributesClampsOversizedResponseId() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, "r".repeat(1000));

        assertEquals("r".repeat(256), context.getTracingAttributes().get("gen_ai.response.id"));
    }

    @Test
    void setResponseAttributesPublishesWhatTheUpstreamAskedToCacheAndWhetherCoreStoredIt() {
        ProxyContext context = context(proxy(enabledSettings()));
        UpstreamRoute route = mock(UpstreamRoute.class);
        when(route.getCacheBreakpointPath()).thenReturn("prefix.body.messages[1]");
        when(route.isCacheEntryStored()).thenReturn(true);
        context.setUpstreamRoute(route);

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals("prefix.body.messages[1]", context.getTracingAttributes().get("dial.upstream.cache.breakpoint_path"));
        assertEquals(true, context.getTracingAttributes().get("dial.upstream.cache.stored"));
    }

    @Test
    void setResponseAttributesOmitsCacheAttributesWhenTheUpstreamAskedForNoCache() {
        ProxyContext context = context(proxy(enabledSettings()));
        context.setUpstreamRoute(mock(UpstreamRoute.class));

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        // "stored: false" against a path the upstream never reported would read as a failure to cache
        assertFalse(context.getTracingAttributes().containsKey("dial.upstream.cache.breakpoint_path"));
        assertFalse(context.getTracingAttributes().containsKey("dial.upstream.cache.stored"));
    }

    @Test
    void enrichmentFailureNeverPropagatesToTheRequest() {
        // the headline safety property: this runs before the client response is completed
        ProxyContext context = context(proxy(enabledSettings()));
        UpstreamRoute route = mock(UpstreamRoute.class);
        when(route.getCacheBreakpointPath()).thenThrow(new IllegalStateException("boom"));
        context.setUpstreamRoute(route);

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        // contained, not skipped: what was set before the throw survives
        assertEquals("completed", context.getTracingAttributes().get("gen_ai.response.status"));
    }

    @Test
    void setLatencyAttributesPublishesEachPhase() {
        ProxyContext context = context(proxy(enabledSettings()));
        context.setRequestTimestamp(1_000L);
        context.setRequestBodyTimestamp(1_030L);
        context.setProxyConnectTimestamp(1_050L);
        context.setProxyResponseTimestamp(1_400L);
        context.setResponseBodyTimestamp(2_600L);

        GenAiTraceAttributes.setLatencyAttributes(context);

        assertEquals(30L, context.getTracingAttributes().get("dial.latency.client_body_ms"));
        assertEquals(20L, context.getTracingAttributes().get("dial.latency.upstream_connect_ms"));
        assertEquals(350L, context.getTracingAttributes().get("dial.latency.upstream_header_ms"));
        assertEquals(1200L, context.getTracingAttributes().get("dial.latency.upstream_body_ms"));
    }

    @Test
    void setLatencyAttributesOmitsPhasesThatNeverHappened() {
        // a request rejected before any upstream: connect and response bounds are still 0
        ProxyContext context = context(proxy(enabledSettings()));
        context.setRequestTimestamp(1_000L);
        context.setRequestBodyTimestamp(1_030L);

        GenAiTraceAttributes.setLatencyAttributes(context);

        assertEquals(30L, context.getTracingAttributes().get("dial.latency.client_body_ms"));
        assertFalse(context.getTracingAttributes().containsKey("dial.latency.upstream_connect_ms"));
        assertFalse(context.getTracingAttributes().containsKey("dial.latency.upstream_header_ms"));
        assertFalse(context.getTracingAttributes().containsKey("dial.latency.upstream_body_ms"));
    }

    @Test
    void setLatencyAttributesOmitsPhasesWhoseClockSteppedBackwards() {
        ProxyContext context = context(proxy(enabledSettings()));
        context.setRequestTimestamp(1_000L);
        context.setRequestBodyTimestamp(900L);

        GenAiTraceAttributes.setLatencyAttributes(context);

        assertFalse(context.getTracingAttributes().containsKey("dial.latency.client_body_ms"));
    }

    @Test
    void setUpstreamAttemptsMirrorsTheResponseHeader() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setUpstreamAttempts(context, 3);

        assertEquals(3L, context.getTracingAttributes().get("dial.upstream.attempts"));
    }

    @Test
    void setUpstreamAttemptsDoesNothingWhenDisabled() {
        ProxyContext context = context(proxy(TracingSettings.from(new JsonObject())));

        GenAiTraceAttributes.setUpstreamAttempts(context, 3);

        assertTrue(context.getTracingAttributes().isEmpty());
    }

    @Test
    void setResponseAttributesReportsFailedStatusOnErrorResponse() {
        ProxyContext context = context(proxy(enabledSettings()));
        when(context.getResponse().getStatusCode()).thenReturn(500);

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals("failed", context.getTracingAttributes().get("gen_ai.response.status"));
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.id"));
    }

    @Test
    void setResponseAttributesReportsTheClientStatusNotTheUpstreamOne() {
        ProxyContext context = context(proxy(enabledSettings()));
        ProxyResponse proxyResponse = mock(ProxyResponse.class);
        when(proxyResponse.statusCode()).thenReturn(200);
        context.setProxyResponse(proxyResponse);
        // DIAL rewrote the status after a 200 upstream
        when(context.getResponse().getStatusCode()).thenReturn(502);

        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);

        assertEquals("failed", context.getTracingAttributes().get("gen_ai.response.status"));
    }

    @Test
    void setFailureStatusReportsFailedWhenNoUpstreamWasReached() {
        // a rate-limit rejection never reaches setResponseAttributes, so this is the only outcome it gets
        ProxyContext context = context(proxy(enabledSettings()));
        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS,
                ProxyUtil.MAPPER.createObjectNode());

        GenAiTraceAttributes.setFailureStatus(context, 429);

        assertEquals("failed", context.getTracingAttributes().get("gen_ai.response.status"));
    }

    @Test
    void setFailureStatusKeepsTheStatusAlreadyPublished() {
        ProxyContext context = context(proxy(enabledSettings()));
        GenAiTraceAttributes.setResponseAttributes(context, InterfaceType.OPENAI_RESPONSES, "resp-1");

        GenAiTraceAttributes.setFailureStatus(context, 500);

        assertEquals("completed", context.getTracingAttributes().get("gen_ai.response.status"));
    }

    @Test
    void setFailureStatusIgnoresSuccessfulResponses() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setFailureStatus(context, 200);

        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.status"));
    }

    @Test
    void setResponseAttributesClampsOversizedCallerControlledText() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS,
                (ObjectNode) ProxyUtil.MAPPER.valueToTree(Map.of("model", "m".repeat(1000))));

        assertEquals("m".repeat(256), context.getTracingAttributes().get("gen_ai.request.model"));
    }

    @Test
    void setRequestAttributesCapsUnboundedStopSequences() {
        ProxyContext context = context(proxy(enabledSettings()));
        List<String> stop = IntStream.range(0, 100).mapToObj(Integer::toString).toList();

        GenAiTraceAttributes.setRequestAttributes(context, InterfaceType.OPENAI_CHAT_COMPLETIONS,
                (ObjectNode) ProxyUtil.MAPPER.valueToTree(Map.of("stop", stop)));

        assertEquals(32, ((List<?>) context.getTracingAttributes().get("gen_ai.request.stop_sequences")).size());
    }

    @Test
    void setFetchResponseAttributesUsesFetchOperationAndDialResponseId() {
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setFetchResponseAttributes(context, "dial-1");

        assertEquals("fetch_response", context.getTracingAttributes().get("gen_ai.operation.name"));
        assertEquals("openai_responses", context.getTracingAttributes().get("dial.api"));
        assertEquals("dial-1", context.getTracingAttributes().get("gen_ai.response.id"));
        assertEquals("completed", context.getTracingAttributes().get("gen_ai.response.status"));
        // the fetched body is not parsed, so it contributes no model, finish reason or usage
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.model"));
        assertFalse(context.getTracingAttributes().containsKey("gen_ai.usage.input_tokens"));
        assertFalse(context.getTracingAttributes().containsKey("dial.usage.total_tokens"));
    }

    @Test
    void setFetchResponseAttributesReportsFailedStatusOnErrorResponse() {
        ProxyContext context = context(proxy(enabledSettings()));
        when(context.getResponse().getStatusCode()).thenReturn(404);

        GenAiTraceAttributes.setFetchResponseAttributes(context, "dial-1");

        assertEquals("failed", context.getTracingAttributes().get("gen_ai.response.status"));
    }

    @Test
    void setUsageAttributesUsesTypedValues() {
        ProxyContext context = context(proxy(enabledSettings()));
        TokenUsage usage = new TokenUsage();
        usage.setPromptTokens(10);
        usage.setCompletionTokens(20);
        usage.setTotalTokens(30);
        PromptTokensDetails promptDetails = new PromptTokensDetails();
        promptDetails.setCachedTokens(2);
        promptDetails.setCacheWriteTokens(3);
        usage.setPromptTokensDetails(promptDetails);
        CompletionTokensDetails completionDetails = new CompletionTokensDetails();
        completionDetails.setReasoningTokens(4);
        usage.setCompletionTokensDetails(completionDetails);

        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.setUsageAttributes(context, usage);

            verify(span).setAttribute(longKey("gen_ai.usage.input_tokens"), 10L);
            verify(span).setAttribute(longKey("gen_ai.usage.output_tokens"), 20L);
            verify(span).setAttribute(longKey("gen_ai.usage.cache_read.input_tokens"), 2L);
            verify(span).setAttribute(longKey("gen_ai.usage.cache_write.input_tokens"), 3L);
            verify(span).setAttribute(longKey("gen_ai.usage.reasoning.output_tokens"), 4L);
            verify(span).setAttribute(longKey("dial.usage.total_tokens"), 30L);
        }
    }

    // alias-in-process-hop design D6: the target pass of an alias call writes on the current span, the alias pass's,
    // and the pass of an origin plugin's call does not write on its plugin's span

    @Test
    void aliasTargetPassWritesOnTheCurrentSpan() {
        ProxyContext context = childContext(true);
        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.setUsageAttributes(context, usage());

            verify(span).setAttribute(longKey("gen_ai.usage.input_tokens"), 1L);
        }
    }

    @Test
    void pluginCallPassWritesNoSpanAttribute() {
        ProxyContext context = childContext(false);
        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.setUsageAttributes(context, usage());

            verifyNoInteractions(span);
            assertEquals(1L, context.getTracingAttributes().get("gen_ai.usage.input_tokens"));
        }
    }

    // plugin-call-user-info design D3: the pass of a plugin's user info call has no body tree, and writes nothing on
    // its plugin's span either

    @Test
    void pluginCallPassWithoutBodyWritesNoSpanAttribute() {
        HttpServerRequest request = mock(EmbeddedServerRequest.class, RETURNS_DEEP_STUBS);
        when(request.getHeader("traceparent"))
                .thenReturn("00-11111111111111111111111111111111-2222222222222222-01");
        ProxyContext context = context(proxy(enabledSettings()), request);
        try (var ignored = mockStatic(Span.class)) {
            Span span = mock(Span.class);
            when(span.isRecording()).thenReturn(true);
            when(Span.current()).thenReturn(span);

            GenAiTraceAttributes.initialize(context);

            verifyNoInteractions(span);
            assertEquals("2222222222222222", context.getTracingAttributes().get("dial.request.parent_span.id"));
        }
    }

    private static ProxyContext childContext(boolean aliasTarget) {
        ProxyContext context = context(proxy(enabledSettings()), mock(EmbeddedServerRequest.class, RETURNS_DEEP_STUBS));
        context.setCallTree(ProxyUtil.MAPPER.createObjectNode());
        context.setAliasTargetPass(aliasTarget);
        return context;
    }

    private static TokenUsage usage() {
        TokenUsage usage = new TokenUsage();
        usage.setPromptTokens(1);
        usage.setCompletionTokens(2);
        usage.setTotalTokens(3);
        return usage;
    }

    @Test
    void setFailureStatusIgnoresRequestsWithoutGenAiOperation() {
        // every endpoint shares respond(...) - a resource 404 is not a failed GenAI operation
        ProxyContext context = context(proxy(enabledSettings()));

        GenAiTraceAttributes.setFailureStatus(context, 404);

        assertFalse(context.getTracingAttributes().containsKey("gen_ai.response.status"));
    }

    @Test
    void initializeFallsThroughAnOversizedConversationHeader() {
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        headers.add("thread-id", "x".repeat(257));
        headers.add("x-session-id", "session-1");
        when(request.headers()).thenReturn(headers);
        ProxyContext context = context(proxy(enabledSettings()), request);

        GenAiTraceAttributes.initialize(context);

        assertEquals("session-1", context.getTracingAttributes().get("gen_ai.conversation.id"));
    }

    @Test
    void initializeReadsTraceparentOfUnknownVersion() {
        // a higher version still carries the ids in the first three fields, and may append more
        HttpServerRequest request = mock(HttpServerRequest.class, RETURNS_DEEP_STUBS);
        when(request.headers()).thenReturn(MultiMap.caseInsensitiveMultiMap());
        when(request.getHeader("traceparent"))
                .thenReturn("02-11111111111111111111111111111111-2222222222222222-01-what-comes-next");
        ProxyContext context = context(proxy(enabledSettings()), request);

        GenAiTraceAttributes.initialize(context);

        assertEquals("2222222222222222", context.getTracingAttributes().get("dial.request.parent_span.id"));
    }

    private static ProxyContext context(Proxy proxy, HttpServerRequest request) {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(new Key());
        ProxyContext context = new ProxyContext(proxy, request, apiKeyData, null,
                "11111111111111111111111111111111", "3333333333333333", "01");
        // gen_ai.response.status is derived from the status the client sees
        when(context.getResponse().getStatusCode()).thenReturn(200);
        return context;
    }

    private static ProxyContext context(Proxy proxy) {
        return context(proxy, mock(HttpServerRequest.class, RETURNS_DEEP_STUBS));
    }

    private static Proxy proxy(TracingSettings settings) {
        Proxy proxy = mock(Proxy.class, RETURNS_DEEP_STUBS);
        when(proxy.getTracingSettings()).thenReturn(settings);
        return proxy;
    }

    private static TracingSettings enabledSettings() {
        return TracingSettings.from(new JsonObject()
                .put("genAiSpanAttributes", true)
                .put("conversationIdHeaders", new JsonArray()
                        .add("x-claude-code-session-id")
                        .add("thread-id")
                        .add("x-session-id")
                        .add("x-dial-client-channel-id")
                        .add("X-CONVERSATION-ID")));
    }
}
