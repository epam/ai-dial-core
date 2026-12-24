package com.epam.aidial.core.server.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.server.data.BackgroundJobRecord;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.BudgetPayer;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.service.ResponsesApiClient;
import com.epam.aidial.core.server.token.AppliedRates;
import com.epam.aidial.core.server.token.CompletionTokensDetails;
import com.epam.aidial.core.server.token.PromptTokensDetails;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.deltix.gflog.api.LogEntry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyChar;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GfLogStoreTest {

    private static final String PENDING_BODY_BYTES = "dial_analytics_log_pending_body_bytes";
    private static final String BODIES_SKIPPED = "dial_analytics_log_bodies_skipped_total";
    private static final long HEAP_BYTES = 10_000;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @BeforeEach
    public void addMeterRegistry() {
        Metrics.addRegistry(meters);
    }

    @AfterEach
    public void removeMeterRegistry() {
        Metrics.removeRegistry(meters);
    }

    @Test
    public void testGetParentDeployment_NoInterceptors() {
        String result = AnalyticsLogContext.getParentDeployment("app", null, null);

        assertEquals("app", result);
    }

    @Test
    public void testGetParentDeployment_DeploymentWithInterceptors1() {
        // app calls model with interceptors
        List<String> interceptors = List.of("interceptor1", "interceptor2");
        List<String> executionPath = List.of("app", "interceptor1", "interceptor2", "model");

        String result = AnalyticsLogContext.getParentDeployment(null, interceptors, executionPath);

        assertEquals("app", result);
    }

    @Test
    public void testGetParentDeployment_DeploymentWithInterceptors2() {
        // chat calls model with interceptors
        List<String> interceptors = List.of("interceptor1", "interceptor2");
        List<String> executionPath = List.of("interceptor1", "interceptor2", "model");

        String result = AnalyticsLogContext.getParentDeployment(null, interceptors, executionPath);

        assertNull(result);
    }

    @Test
    public void testGetParentDeployment_InterceptorPathMismatch() {
        // app calls model with interceptors but interceptor1 calls some dep1 in the middle using the same per request key
        List<String> interceptors = List.of("interceptor1", "interceptor2");
        List<String> executionPath = List.of("app", "interceptor1", "dep1", "interceptor2", "model");

        String result = AnalyticsLogContext.getParentDeployment(null, interceptors, executionPath);

        assertNull(result);
    }

    @SneakyThrows
    @Test
    public void testAppendAndEscape() {
        final int len = 120;
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append((char) i);
        }
        String s = sb.toString();
        LogEntry entry = mock(LogEntry.class);
        StringBuilder buffer = new StringBuilder();
        when(entry.append(anyChar())).thenAnswer(cb -> {
            buffer.append((char) cb.getArgument(0));
            return null;
        });
        when(entry.append(anyString(), anyInt(), anyInt())).thenAnswer(cb -> {
            buffer.append((String) cb.getArgument(0), cb.getArgument(1), cb.getArgument(2));
            return null;
        });
        when(entry.append(anyString())).thenAnswer(cb -> {
            buffer.append((String) cb.getArgument(0));
            return null;
        });
        GfLogStore.append(entry, s, true);
        String expected = "\\u0000\\u0001\\u0002\\u0003\\u0004\\u0005\\u0006\\u0007\\b\\t\\n\\u000B\\f\\r\\u000E\\u000F"
                + "\\u0010\\u0011\\u0012\\u0013\\u0014\\u0015\\u0016\\u0017\\u0018\\u0019\\u001A\\u001B\\u001C\\"
                + "u001D\\u001E\\u001F !\\\"#$%&'()*+,-.\\/0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\\\]^_`abcdefghijklmnopqrstuvw";
        String actual = buffer.toString();
        assertEquals(expected, actual);
        assertDoesNotThrow(() -> ProxyUtil.MAPPER.readValue("\"" + actual + "\"", String.class));
    }

    @SneakyThrows
    @Test
    public void testAppendClaims() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserRoles()).thenReturn(List.of("admin", "reader"));
        when(context.getUserDisplayName()).thenReturn("Jane \"Doe\"");

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(true)).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
        assertEquals("admin", claims.get("roles").get(0).asText());
        assertEquals("reader", claims.get("roles").get(1).asText());
        assertEquals("Jane \"Doe\"", claims.get("user_display_name").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendClaimsSkipsNullFields() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserRoles()).thenReturn(null);
        when(context.getUserDisplayName()).thenReturn(null);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(true)).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
        assertFalse(claims.has("roles"));
        assertFalse(claims.has("user_display_name"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaims() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getUserDisplayName()).thenReturn("Jane Doe");
        when(context.getUserClaims()).thenReturn(userClaims(
                "{\"email\":\"jane.doe@example.com\",\"resource_access\":{\"roles\":[\"a\",\"b\"]},\"sub\":\"s-1\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(true, "email", "resource_access.roles")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
        assertEquals("admin", claims.get("roles").get(0).asText());
        assertEquals("Jane Doe", claims.get("user_display_name").asText());
        assertEquals("jane.doe@example.com", claims.get("email").asText());
        assertEquals("[\"a\",\"b\"]", claims.get("resource_access.roles").toString());
        assertFalse(claims.has("sub"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsWildcardCollectsEverything() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserClaims()).thenReturn(userClaims(
                "{\"email\":\"jane.doe@example.com\",\"exp\":1712345678,\"groups\":[\"g1\"]}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(false, "*")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("jane.doe@example.com", claims.get("email").asText());
        assertEquals(1712345678L, claims.get("exp").asLong());
        assertEquals("g1", claims.get("groups").get(0).asText());
        assertFalse(claims.has("user_id"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsOmitsMissingOnes() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserClaims()).thenReturn(userClaims("{\"email\":null,\"sub\":\"s-1\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        // upn is absent, email is explicitly null, resource_access has no such parent object at all
        new GfLogStore(settings(true, "email", "upn", "resource_access.roles")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
        assertFalse(claims.has("email"));
        assertFalse(claims.has("upn"));
        assertFalse(claims.has("resource_access.roles"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsIsIndependentOfCollectClaims() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getUserDisplayName()).thenReturn("Jane Doe");
        when(context.getUserClaims()).thenReturn(userClaims("{\"email\":\"jane.doe@example.com\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(false, "email")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("jane.doe@example.com", claims.get("email").asText());
        assertFalse(claims.has("user_id"));
        assertFalse(claims.has("roles"));
        assertFalse(claims.has("user_display_name"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsSkipsFixedMemberCollision() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserClaims()).thenReturn(userClaims("{\"user_id\":\"claim-value\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(true, "user_id")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsFallsBackToClaimWhenFixedMemberIsAbsent() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn(null);
        when(context.getUserClaims()).thenReturn(userClaims("{\"user_id\":\"claim-value\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        // nothing was written for the fixed user_id member, so the allowed claim must not be suppressed
        new GfLogStore(settings(true, "user_id")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("claim-value", claims.get("user_id").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsTruncatesOversizedValue() {
        String longValue = "x".repeat(8 * 1024);
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserClaims()).thenReturn(userClaims(
                ProxyUtil.MAPPER.createObjectNode().put("groups", longValue).toString()));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(false, "groups")).appendClaims(context, entry);

        // the line stays parseable and the value is reported as a truncated string
        JsonNode claims = parseWrapped(buffer.toString());
        String written = claims.get("groups").asText();
        assertEquals(4 * 1024 + ">>".length(), written.length());
        assertTrue(written.endsWith(">>"), "Missing truncation marker: " + written);
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsTruncatesWithoutSplittingSurrogatePair() {
        // the serialized value opens with a quote, so the emoji straddles the 4 KB cut
        String value = "x".repeat(4 * 1024 - 2) + "😀" + "x".repeat(64);
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserClaims()).thenReturn(userClaims(
                ProxyUtil.MAPPER.createObjectNode().put("groups", value).toString()));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(false, "groups")).appendClaims(context, entry);

        assertCutBeforeSurrogatePair(parseWrapped(buffer.toString()).get("groups").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendHeadersTruncatesWithoutSplittingSurrogatePair() {
        String value = "x".repeat(4 * 1024 - 1) + "😀" + "x".repeat(64);
        AnalyticsLogContext context = mockHeaders(Map.of("X-Custom", List.of(value)));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(headerSettings(List.of(), null)).appendHeaders(context, entry);

        assertCutBeforeSurrogatePair(parseWrapped(buffer.toString()).get("X-Custom").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsIgnoresMalformedPath() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserClaims()).thenReturn(userClaims("{\"email\":\"jane.doe@example.com\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        // "." resolves to the root of the payload, which would dump every claim without the explicit "*" opt-in
        new GfLogStore(settings(false, ".")).appendClaims(context, entry);

        assertEquals("{}", parseWrapped(buffer.toString()).toString());
    }

    @SneakyThrows
    @Test
    public void testClaimsAreOmittedWhenNothingIsCollected() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserClaims()).thenReturn(userClaims("{\"email\":\"jane.doe@example.com\"}"));

        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));

        assertFalse(ProxyUtil.MAPPER.readTree(buffer.toString()).has("claims"));
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsEscapesNamesAndValues() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserClaims()).thenReturn(userClaims("{\"na\\\"me\":\"va\\\"lue\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(false, "*")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("va\"lue", claims.get("na\"me").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendAllowedClaimsWithoutClaimsNode() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserClaims()).thenReturn(null);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(settings(true, "email")).appendClaims(context, entry);

        JsonNode claims = parseWrapped(buffer.toString());
        assertEquals("user-1", claims.get("user_id").asText());
        assertFalse(claims.has("email"));
    }

    @SneakyThrows
    @Test
    public void testAppendHeadersAppliesBlacklistAndJoinsMultiValues() {
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        headers.put("Authorization", List.of("Bearer secret"));
        headers.put("API-KEY", List.of("key-secret"));
        headers.put("X-Conversation-Id", List.of("conv-1"));
        headers.put("Accept", List.of("text/plain", "application/json"));

        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRequestHeaders()).thenReturn(headers);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(headerSettings(List.of("authorization", "api-key"), null)).appendHeaders(context, entry);

        JsonNode headerNode = parseWrapped(buffer.toString());
        assertFalse(headerNode.has("Authorization"));
        assertFalse(headerNode.has("API-KEY"));
        assertEquals("conv-1", headerNode.get("X-Conversation-Id").asText());
        assertEquals("text/plain, application/json", headerNode.get("Accept").asText());
    }

    @SneakyThrows
    @Test
    public void testClaimsAndHeadersComposeIntoValidLogJson() {
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        headers.put("Authorization", List.of("Bearer secret"));
        headers.put("X-Conversation-Id", List.of("conv-1"));

        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRequestHeaders()).thenReturn(headers);
        when(context.getUserId()).thenReturn("user-1");
        when(context.getUserRoles()).thenReturn(List.of("admin"));
        when(context.getUserClaims()).thenReturn(userClaims("{\"email\":\"jane.doe@example.com\"}"));

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        GfLogStore store = new GfLogStore(AnalyticsSettings.from(new JsonObject()
                .put("collectClaims", true)
                .put("claimsAllowlist", new JsonArray(List.of("email")))
                .put("collectHeaders", true)
                .put("headersBlacklist", new JsonArray(List.of("authorization")))));
        // mirror the order/position used by the real log line: both sections follow a preceding object member
        store.appendClaims(context, entry);
        store.appendHeaders(context, entry);

        JsonNode root = ProxyUtil.MAPPER.readTree("{\"user\":{}" + buffer + "}");
        assertEquals("user-1", root.get("claims").get("user_id").asText());
        assertEquals("admin", root.get("claims").get("roles").get(0).asText());
        assertEquals("jane.doe@example.com", root.get("claims").get("email").asText());
        assertFalse(root.get("headers").has("Authorization"));
        assertEquals("conv-1", root.get("headers").get("X-Conversation-Id").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendHeadersRegexBlacklistDropsFamily() {
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        headers.put("X-Stainless-Lang", List.of("python"));
        headers.put("X-Stainless-OS", List.of("Linux"));
        headers.put("traceparent", List.of("00-abc-def-01"));
        headers.put("User-Agent", List.of("AsyncAzureOpenAI/Python"));

        AnalyticsLogContext context = mockHeaders(headers);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(headerSettings(List.of("x-stainless-.*"), null)).appendHeaders(context, entry);

        JsonNode headerNode = parseWrapped(buffer.toString());
        assertFalse(headerNode.has("X-Stainless-Lang"));
        assertFalse(headerNode.has("X-Stainless-OS"));
        assertEquals("00-abc-def-01", headerNode.get("traceparent").asText());
        assertEquals("AsyncAzureOpenAI/Python", headerNode.get("User-Agent").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendHeadersAllowlistCollectsOnlyMatching() {
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        headers.put("traceparent", List.of("00-abc-def-01"));
        headers.put("User-Agent", List.of("AsyncAzureOpenAI/Python"));
        headers.put("X-Stainless-Lang", List.of("python"));
        headers.put("Accept", List.of("application/json"));

        AnalyticsLogContext context = mockHeaders(headers);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        new GfLogStore(headerSettings(List.of(), List.of("traceparent", "user-agent"))).appendHeaders(context, entry);

        JsonNode headerNode = parseWrapped(buffer.toString());
        assertEquals("00-abc-def-01", headerNode.get("traceparent").asText());
        assertEquals("AsyncAzureOpenAI/Python", headerNode.get("User-Agent").asText());
        assertFalse(headerNode.has("X-Stainless-Lang"));
        assertFalse(headerNode.has("Accept"));
    }

    @SneakyThrows
    @Test
    public void testAppendHeadersBlacklistWinsOverAllowlist() {
        Map<String, List<String>> headers = new java.util.LinkedHashMap<>();
        headers.put("Authorization", List.of("Bearer secret"));
        headers.put("traceparent", List.of("00-abc-def-01"));

        AnalyticsLogContext context = mockHeaders(headers);

        StringBuilder buffer = new StringBuilder();
        LogEntry entry = capturingEntry(buffer);

        // "authorization" matches both lists; the blacklist must win
        new GfLogStore(headerSettings(List.of("authorization"), List.of(".*"))).appendHeaders(context, entry);

        JsonNode headerNode = parseWrapped(buffer.toString());
        assertFalse(headerNode.has("Authorization"));
        assertEquals("00-abc-def-01", headerNode.get("traceparent").asText());
    }

    @SneakyThrows
    @Test
    public void testAppendTokenUsage() {
        PromptTokensDetails promptDetails = new PromptTokensDetails();
        promptDetails.setCachedTokens(11);
        promptDetails.setCacheWriteTokens(22);

        CompletionTokensDetails completionDetails = new CompletionTokensDetails();
        completionDetails.setReasoningTokens(33);

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100);
        tokenUsage.setCompletionTokens(200);
        tokenUsage.setTotalTokens(300);
        tokenUsage.setPromptTokensDetails(promptDetails);
        tokenUsage.setCompletionTokensDetails(completionDetails);
        tokenUsage.setCost(new BigDecimal("1.5"));
        tokenUsage.setAggCost(new BigDecimal("2.5"));

        assertEquals("""
                {"completion_tokens":200,\
                "prompt_tokens":100,\
                "total_tokens":300,\
                "prompt_tokens_details":{"cached_tokens":11,"cache_write_tokens":22},\
                "completion_tokens_details":{"reasoning_tokens":33},\
                "deployment_price":1.5,"price":2.5}""",
                logTokenUsage(tokenUsage));
    }

    @SneakyThrows
    @Test
    public void testAppendTokenUsageWithoutDetails() {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100);
        tokenUsage.setCompletionTokens(200);
        tokenUsage.setTotalTokens(300);

        assertEquals("""
                {"completion_tokens":200,"prompt_tokens":100,"total_tokens":300}""",
                logTokenUsage(tokenUsage));
    }

    @SneakyThrows
    @Test
    public void testAppendOperationDuration() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getOperationDurationMs()).thenReturn(1234L);

        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));

        JsonNode duration = ProxyUtil.MAPPER.readTree(buffer.toString()).get("operation_duration_ms");
        assertTrue(duration.isNumber());
        assertEquals(1234L, duration.asLong());
    }

    @SneakyThrows
    @Test
    public void testAssembledResponseIsOmittedWithoutAssembly() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getResponseBody()).thenReturn(Buffer.buffer("{\"id\":\"chatcmpl-1\"}"));

        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));

        JsonNode log = ProxyUtil.MAPPER.readTree(buffer.toString());
        assertFalse(log.has("assembled_response"));
        assertEquals("{\"id\":\"chatcmpl-1\"}", log.get("response").get("body").asText());
    }

    @SneakyThrows
    @Test
    public void testAssembledResponseIsWrittenForAssembledStream() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getResponseBody()).thenReturn(Buffer.buffer("data: {\"id\":\"chatcmpl-1\"}\n\ndata: [DONE]\n\n"));
        when(context.getAssembledStreamingResponse()).thenReturn("{\"id\":\"chatcmpl-1\"}");

        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));

        JsonNode log = ProxyUtil.MAPPER.readTree(buffer.toString());
        assertEquals("{\"id\":\"chatcmpl-1\"}", log.get("assembled_response").asText());
    }

    @SneakyThrows
    @Test
    public void testRouteIsWrittenFlatBetweenExecutionPathAndDuration() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getExecutionPath()).thenReturn(List.of("route"));
        when(context.getRouteName()).thenReturn("vector-store");
        when(context.getRouteType()).thenReturn("global");

        JsonNode log = logOf(context);

        assertEquals("vector-store", log.get("route_name").asText());
        assertEquals("global", log.get("route_type").asText());
        assertFalse(log.has("route"));
        List<String> fields = new ArrayList<>();
        log.fieldNames().forEachRemaining(fields::add);
        assertEquals(List.of("execution_path", "route_name", "route_type", "operation_duration_ms"),
                fields.subList(fields.indexOf("execution_path"), fields.indexOf("operation_duration_ms") + 1));
    }

    @SneakyThrows
    @Test
    public void testApplicationRouteWritesNameAndTypeNextToTheDeployment() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getDeploymentName()).thenReturn("applications/public/dial_scheduler__1.0.0");
        when(context.getRouteName()).thenReturn("index-search");
        when(context.getRouteType()).thenReturn("application");

        JsonNode log = logOf(context);

        assertEquals("index-search", log.get("route_name").asText());
        assertEquals("application", log.get("route_type").asText());
        assertEquals("applications/public/dial_scheduler__1.0.0", log.get("deployment").asText());
    }

    @SneakyThrows
    @Test
    public void testRouteIsOmittedWhenNoRouteIsSelected() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getDeploymentName()).thenReturn("model");

        JsonNode log = logOf(context);

        assertFalse(log.has("route_name"));
        assertFalse(log.has("route_type"));
        assertEquals("model", log.get("deployment").asText());
    }

    @SneakyThrows
    @Test
    public void testRouteTypeIsOmittedWhenItIsNull() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRouteName()).thenReturn("vector-store");

        JsonNode log = logOf(context);

        assertEquals("vector-store", log.get("route_name").asText());
        assertFalse(log.has("route_type"));
    }

    @SneakyThrows
    @Test
    public void testRouteNameIsOmittedWhenItIsNull() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRouteType()).thenReturn("global");

        JsonNode log = logOf(context);

        assertFalse(log.has("route_name"));
        assertEquals("global", log.get("route_type").asText());
    }

    @SneakyThrows
    @Test
    public void testRouteNamesAreEscaped() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRouteName()).thenReturn("na\"me\\\n");
        when(context.getRouteType()).thenReturn("global");

        JsonNode log = logOf(context);

        assertEquals("na\"me\\\n", log.get("route_name").asText());
    }

    @Test
    public void testSessionIsWrittenRightAfterChat() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getConversationId()).thenReturn("conversation-1");
        when(context.getSessionId()).thenReturn("se\"ss\\ion\n");

        JsonNode log = logOf(context);

        assertEquals("conversation-1", log.get("chat").get("id").asText());
        assertEquals("se\"ss\\ion\n", log.get("session").get("id").asText());
        List<String> fields = new ArrayList<>();
        log.fieldNames().forEachRemaining(fields::add);
        assertEquals(fields.indexOf("chat") + 1, fields.indexOf("session"));
    }

    @Test
    public void testSessionIsOmittedWithoutSessionId() {
        JsonNode log = logOf(mock(AnalyticsLogContext.class));

        assertFalse(log.has("session"));
    }

    @Test
    public void testSessionIsWrittenForSecuredApiKey() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.isSecuredApiKey()).thenReturn(true);
        when(context.getSessionId()).thenReturn("session-1");

        JsonNode log = logOf(context);

        assertEquals("session-1", log.get("session").get("id").asText());
        assertFalse(log.get("request").has("body"));
    }

    @Test
    public void testBodiesWrittenForKeyNotSecured() {
        JsonNode log = logOf(row("model", "{\"q\":1}")
                .responseBody(Buffer.buffer("{\"a\":2}"))
                .assembledStreamingResponse("{\"assembled\":3}")
                .build());

        assertEquals("{\"q\":1}", log.get("request").get("body").asText());
        assertEquals("{\"a\":2}", log.get("response").get("body").asText());
        assertEquals("{\"assembled\":3}", log.get("assembled_response").asText());
    }

    @Test
    public void testSecuredKeyRowHasNoBodies() {
        JsonNode log = logOf(row("model", "{\"q\":1}")
                .responseBody(Buffer.buffer("{\"a\":2}"))
                .assembledStreamingResponse("{\"assembled\":3}")
                .securedApiKey(true)
                .build());

        assertFalse(log.get("request").has("body"));
        assertFalse(log.get("response").has("body"));
        assertFalse(log.has("assembled_response"));
        assertEquals("model", log.get("deployment").asText());
        assertEquals("200", log.get("response").get("status").asText());
    }

    @Test
    public void testSecuredMcpRowWritesTheToolTraceOnly() {
        JsonNode log = logOf(ToolTrace.readTrace(
                mcpRow("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"Unknown tool: search\"}}")
                        .securedApiKey(true)
                        .build()));

        JsonNode mcp = log.get("mcp");
        assertEquals("tools/call", mcp.get("method").asText());
        assertEquals("search", mcp.get("tool").asText());
        assertEquals("error", mcp.get("outcome").asText());
        assertEquals(-32602, mcp.get("error_code").asLong());
        assertEquals(4, mcp.size());
        assertFalse(log.get("request").has("body"));
        assertFalse(log.get("response").has("body"));
        assertFalse(log.toString().contains("Unknown tool"), log::toString);
    }

    @Test
    public void testSecuredMcpRowWithoutOutcome() {
        JsonNode mcp = logOf(ToolTrace.readTrace(mcpRow("{}").securedApiKey(true).responseStatusCode(500).build())).get("mcp");

        assertEquals("{\"method\":\"tools/call\",\"tool\":\"search\"}", mcp.toString());
    }

    @Test
    public void testMcpRowWithBodiesWritesTheMcpCallToo() {
        JsonNode log = logOf(mcpRow("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"isError\":true}}").build());

        assertEquals("{\"method\":\"tools/call\",\"tool\":\"search\",\"outcome\":\"tool_error\"}", log.get("mcp").toString());
        assertTrue(log.get("request").has("body"));
        assertTrue(log.get("response").has("body"));
    }

    @Test
    public void testSecuredTracedRowIsQueuedWithItsTraceAndNoBodies() {
        GfLogStore store = store(percentOfHeap(10));
        AnalyticsLogContext secured = mcpRow("{\"result\":{}}").securedApiKey(true).build();

        AnalyticsLogContext queued = store.admit(secured);

        assertNull(queued.getRequestBody());
        assertNull(queued.getResponseBody());
        assertEquals("success", logOf(queued).get("mcp").get("outcome").asText());
        assertEquals(0, pendingBodyBytes());
    }

    @Test
    public void testSecuredTracedRowOfFailedCallKeepsNoBody() {
        GfLogStore store = store(percentOfHeap(10));
        AnalyticsLogContext queued = store.admit(mcpRow("Internal error").securedApiKey(true).responseStatusCode(500).build());

        assertNull(queued.getResponseBody());
        assertEquals(0, pendingBodyBytes());
        assertEquals("{\"method\":\"tools/call\",\"tool\":\"search\"}", logOf(queued).get("mcp").toString());
    }

    @Test
    public void testSecuredRowWithoutTraceDropsItsBodies() {
        GfLogStore store = store(percentOfHeap(10));
        AnalyticsLogContext queued = store.admit(row("e", "{\"input\":[]}").requestUri("/openai/deployments/e/embeddings")
                .responseBody(Buffer.buffer("{}")).securedApiKey(true).build());

        assertNull(queued.getRequestBody());
        assertNull(queued.getResponseBody());
        assertEquals(0, pendingBodyBytes());
    }

    @Test
    public void testSecuredRowWhileWriterBehindKeepsItsTrace() {
        GfLogStore store = store(percentOfHeap(10));
        store.admit(row("a", "x".repeat(2000)).build());

        AnalyticsLogContext queued = store.admit(mcpRow("{\"result\":{}}").securedApiKey(true).build());

        JsonNode log = logOf(queued);
        assertEquals("{\"method\":\"tools/call\",\"tool\":\"search\",\"outcome\":\"success\"}", log.get("mcp").toString());
        assertFalse(log.get("request").has("body"));
        assertFalse(log.get("response").has("body"));
        // the secured row lost no body it would have written, so it is not counted
        assertEquals(0, bodiesSkipped());
        assertEquals(2000, pendingBodyBytes());
    }

    @Test
    public void testRowsWithoutBodiesWhileWriterBehind() {
        GfLogStore store = store(percentOfHeap(10));
        AnalyticsLogContext a = row("a", "x".repeat(2000)).build();
        AnalyticsLogContext b = row("b", "y".repeat(2000))
                .responseBody(Buffer.buffer("{}"))
                .assembledStreamingResponse("{}")
                .build();
        AnalyticsLogContext c = row("c", "z".repeat(10))
                .responseBody(Buffer.buffer("{\"a\":1}"))
                .assembledStreamingResponse("{}")
                .build();

        // nothing waiting: the row keeps its body although it is over the limit
        assertSame(a, store.admit(a));
        assertEquals("x".repeat(2000), logOf(a).get("request").get("body").asText());
        assertEquals(2000, pendingBodyBytes());

        // the bodies waiting reach the limit: every other field is still written
        AnalyticsLogContext queuedB = store.admit(b);
        JsonNode log = logOf(queuedB);
        assertFalse(log.get("request").has("body"));
        assertFalse(log.get("response").has("body"));
        assertFalse(log.has("assembled_response"));
        assertEquals("b", log.get("deployment").asText());
        assertEquals(7, log.get("token_usage").get("total_tokens").asLong());
        assertEquals("trace-b", log.get("trace").get("trace_id").asText());
        assertEquals("200", log.get("response").get("status").asText());
        assertEquals(1, bodiesSkipped());
        assertEquals(2000, pendingBodyBytes());

        // a row with no bodies has the same fields, but lost nothing, so it is not counted
        JsonNode empty = logOf(store.admit(row("e", "").build()));
        assertFalse(empty.get("request").has("body"));
        assertEquals(1, bodiesSkipped());

        // the writer caught up
        store.release(a);
        store.release(queuedB);
        assertEquals(0, pendingBodyBytes());
        assertSame(c, store.admit(c));
        assertEquals("z".repeat(10), logOf(c).get("request").get("body").asText());
        // the request, response and assembled bodies all count
        assertEquals(10 + 7 + 2, pendingBodyBytes());
        assertEquals(1, bodiesSkipped());
    }

    @Test
    public void testOneWarningWhileWriterHoversAtLimit() {
        GfLogStore store = store(percentOfHeap(10));
        AnalyticsLogContext a = row("a", "x".repeat(700)).build();
        AnalyticsLogContext b = row("b", "x".repeat(700)).build();
        AnalyticsLogContext d = row("d", "x".repeat(700)).build();
        Logger logger = (Logger) LoggerFactory.getLogger(GfLogStore.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        Level previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        try {
            store.admit(a);
            store.admit(b);
            // 1,400 bytes wait, over the limit of 1,000
            store.admit(row("c", "x").build());
            // the writer wrote A: 700 bytes wait, under the limit but over half of it
            store.release(a);
            assertSame(d, store.admit(d));
            assertNull(store.admit(row("e", "x").build()).getRequestBody());
            // the writer wrote the rest
            store.release(b);
            store.release(d);
            store.admit(row("f", "x").build());

            assertEquals(2, bodiesSkipped());
            assertEquals(List.of(Level.WARN, Level.INFO), appender.list.stream().map(ILoggingEvent::getLevel).toList(), appender.list::toString);
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(appender);
        }
    }

    @Test
    public void testLimitFollowsTheHeap() {
        long largerHeap = 4 * HEAP_BYTES;
        AnalyticsLogContext a = row("a", "x".repeat(2000)).build();
        AnalyticsLogContext b = row("b", "y".repeat(2000)).build();

        // 10 percent of the larger heap is 4,000 bytes, and 2,000 are waiting
        GfLogStore store = store(percentOfHeap(10), largerHeap);
        store.admit(a);
        assertSame(b, store.admit(b));
        assertEquals(0, bodiesSkipped());

        // 2.5 percent of the larger heap is 1,000 bytes
        store = store(percentOfHeap(2.5), largerHeap);
        store.admit(a);
        assertNull(store.admit(b).getRequestBody());
        assertEquals(1, bodiesSkipped());
    }

    @Test
    public void testLimitIsTenPercentWhenAbsent() {
        // 10 percent of the heap is 1,000 bytes, and 2,000 are waiting
        GfLogStore store = store(AnalyticsSettings.from(new JsonObject()));
        store.admit(row("a", "x".repeat(2000)).build());

        assertNull(store.admit(row("b", "y".repeat(2000)).build()).getRequestBody());
        assertEquals(1, bodiesSkipped());
    }

    @Test
    public void testRowsKeepBodiesWithoutLimit() {
        // -1, like any value of 0 or below, means no limit
        for (AnalyticsSettings settings : List.of(percentOfHeap(-1), percentOfHeap(0))) {
            GfLogStore store = store(settings);
            AnalyticsLogContext a = row("a", "x".repeat(2000)).build();
            AnalyticsLogContext b = row("b", "y".repeat(2000)).build();

            assertSame(a, store.admit(a));
            assertSame(b, store.admit(b));

            assertEquals("y".repeat(2000), logOf(b).get("request").get("body").asText());
            assertEquals(4000, pendingBodyBytes());
            assertEquals(0, bodiesSkipped());
        }
    }

    @Test
    public void testSecuredRowQueuedWithoutBodies() {
        GfLogStore store = store(AnalyticsSettings.from(new JsonObject()));
        AnalyticsLogContext secured = row("a", "x".repeat(2000))
                .responseBody(Buffer.buffer("{}"))
                .assembledStreamingResponse("{}")
                .securedApiKey(true)
                .build();

        AnalyticsLogContext queued = store.admit(secured);

        assertNull(queued.getRequestBody());
        assertNull(queued.getResponseBody());
        assertNull(queued.getAssembledStreamingResponse());
        assertEquals("a", logOf(queued).get("deployment").asText());
        assertEquals(0, pendingBodyBytes());
        assertEquals(0, bodiesSkipped());

        // with the writer behind, a secured row is not counted as skipped
        store = store(percentOfHeap(10));
        store.admit(row("b", "y".repeat(2000)).build());
        assertNull(store.admit(secured).getRequestBody());
        assertEquals(2000, pendingBodyBytes());
        assertEquals(0, bodiesSkipped());
    }

    @Test
    public void testSecuredSubjectQueuedWithoutBodies() {
        Config config = config(rule("roles", Rule.Function.EQUAL, "legal"), rule("email", Rule.Function.EQUAL, "boss@example.com"),
                rule("groups", Rule.Function.CONTAIN, "secure"));
        GfLogStore store = new GfLogStore(AnalyticsSettings.from(new JsonObject()), () -> config, Long.MAX_VALUE);

        assertNull(store.admit(row("a", "{}").userRoles(List.of("legal")).build()).getRequestBody());
        assertNull(store.admit(row("a", "{}").userEmail("BOSS@example.com").build()).getRequestBody());
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.putArray("groups").add("dev").add("Team-Secure-Ops");
        assertNull(store.admit(row("a", "{}").userClaims(claims).build()).getRequestBody());

        AnalyticsLogContext other = row("a", "{}").userRoles(List.of("dev")).userEmail("dev@example.com").build();
        assertSame(other, store.admit(other));
        assertFalse(store.isSecured(other));
    }

    @Test
    public void testEmptySecuredSubjectMatchesNobody() {
        GfLogStore store = new GfLogStore(AnalyticsSettings.from(new JsonObject()), Config::new, Long.MAX_VALUE);

        assertFalse(store.isSecured(row("a", "{}").userRoles(List.of("legal")).build()));
        assertTrue(store.isSecured(row("a", "{}").securedApiKey(true).build()));
    }

    @Test
    public void testNullAnalyticsSecuresNobody() {
        // an explicit "analytics": null in a file or a manifest reads as the default
        Config config = new Config();
        config.setAnalytics(null);
        GfLogStore store = new GfLogStore(AnalyticsSettings.from(new JsonObject()), () -> config, Long.MAX_VALUE);

        assertFalse(store.isSecured(row("a", "{}").userRoles(List.of("legal")).build()));
    }

    @Test
    public void testSecuredSubjectFollowsTheConfigWhenTheRowIsSaved() {
        AtomicReference<Config> config = new AtomicReference<>(new Config());
        GfLogStore store = new GfLogStore(AnalyticsSettings.from(new JsonObject()), config::get, Long.MAX_VALUE);
        AnalyticsLogContext row = row("a", "{}").userRoles(List.of("legal")).build();
        assertFalse(store.isSecured(row));

        // the same row, e.g. a background job's built from its record, is decided by the config in force when it is saved
        config.set(config(rule("roles", Rule.Function.EQUAL, "legal")));
        assertTrue(store.isSecured(row));
    }

    @Test
    public void testRowOfDecidedRequest() {
        RouterDecision decision = new RouterDecision(router("r1"), InterfaceType.OPENAI_CHAT_COMPLETIONS, List.of("m1", "m2"), 12);
        decision.skip(502, "upstream");
        AnalyticsLogContext context = row("m2", "{}")
                .executionPath(List.of("r1", "m2"))
                .parentDeployment("r1")
                .decision(decision.toAnalyticsDecision())
                .build();

        JsonNode log = logOf(context);

        assertEquals("m2", log.get("deployment").asText());
        assertEquals("r1", log.get("parent_deployment").asText());
        assertEquals("[\"r1\",\"m2\"]", log.get("execution_path").toString());
        assertEquals("{\"router\":\"r1\",\"api\":\"openaiChatCompletions\",\"candidates\":[\"m1\",\"m2\"],\"deployment\":\"m2\","
                + "\"decide_ms\":12,\"attempts\":[{\"deployment\":\"m1\",\"status\":502,\"reason\":\"upstream\"}]}", log.get("decision").toString());
    }

    @Test
    public void testBackgroundJobRouterRowCarriesTheDecision() {
        RouterDecision decision = new RouterDecision(router("r3"), InterfaceType.OPENAI_RESPONSES, List.of("gpt-4"), 7);
        RouterDecision.Hop hop = new RouterDecision.Hop("routerspan", null, null, List.of("r3"));
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("gpt-4")
                .parentDeployment("r3")
                .executionPath(List.of("r3", "gpt-4"))
                .decision(decision.toAnalyticsDecision())
                .routerHop(hop)
                .requestMethod("POST")
                .requestBody("{}")
                .build();

        AnalyticsLogContext serving = AnalyticsLogContext.from(record, null, null, false);
        JsonNode servingLog = logOf(serving);
        assertNull(servingLog.get("decision"));
        assertEquals("routerspan", servingLog.get("trace").get("core_parent_span_id").asText());

        JsonNode log = logOf(AnalyticsLogContext.routerRow(serving, record.decision(), hop, TokenStatsTracker.UsageStats.EMPTY));
        assertEquals("r3", log.get("deployment").asText());
        assertNull(log.get("parent_deployment"));
        assertEquals("[\"r3\"]", log.get("execution_path").toString());
        assertEquals("routerspan", log.get("trace").get("core_span_id").asText());
        assertNull(log.get("request").get("body"));
        assertNull(log.get("token_usage"));
        assertEquals("{\"router\":\"r3\",\"api\":\"openaiResponses\",\"candidates\":[\"gpt-4\"],\"deployment\":\"gpt-4\","
                + "\"decide_ms\":7,\"attempts\":[]}", log.get("decision").toString());
    }

    @Test
    public void testBackgroundJobRowWithoutDecision() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("m2")
                .requestMethod("POST")
                .requestBody("{}")
                .build();

        assertFalse(logOf(AnalyticsLogContext.from(record, null, null, false)).has("decision"));
    }

    @Test
    public void testSessionFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .sessionId("session-1")
                .requestBody("{}")
                .build();

        assertEquals("session-1", AnalyticsLogContext.from(record, null, null, false).getSessionId());
    }

    @Test
    public void testBackgroundJobRecordStoredWithoutSessionLoadsWithNoSession() {
        BackgroundJobRecord record = ProxyUtil.convertToObject("{\"requestBody\":\"{}\"}", BackgroundJobRecord.class);

        assertNull(record.sessionId());
    }

    @Test
    public void testSpendingLimitsAreWrittenRightAfterProject() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getProject()).thenReturn("projA");
        when(context.getBudgetCheck()).thenReturn(paid("pro\"j\\A\n", "pol\"icy", "pro\"j\\A\n/a1", new PolicyAssignment()));

        JsonNode log = logOf(context);

        JsonNode limits = log.get("spending_limits");
        assertEquals("shadow", limits.get("mode").asText());
        assertEquals("pro\"j\\A\n", limits.get("cost_object").asText());
        assertEquals("paid", limits.get("outcome").asText());
        assertEquals("pol\"icy", limits.get("policy").asText());
        assertEquals("pro\"j\\A\n/a1", limits.get("assignment").asText());
        assertEquals(5, limits.size());
        List<String> fields = new ArrayList<>();
        log.fieldNames().forEachRemaining(fields::add);
        assertEquals(fields.indexOf("project") + 1, fields.indexOf("spending_limits"));
    }

    @Test
    public void testCostObjectFollowsSpendingLimits() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getProject()).thenReturn("projA");
        when(context.getCostObject()).thenReturn("pro\"jA");
        when(context.getCostObjectSource()).thenReturn(CostObject.Source.CLAIM);
        when(context.getBudgetCheck()).thenReturn(paid("projA", "projA-a1", "projA/a1", new PolicyAssignment()));

        JsonNode log = logOf(context);

        JsonNode costObject = log.get("cost_object");
        assertEquals("pro\"jA", costObject.get("id").asText());
        assertEquals("claim", costObject.get("source").asText());
        assertEquals(2, costObject.size());
        List<String> fields = new ArrayList<>();
        log.fieldNames().forEachRemaining(fields::add);
        assertEquals(fields.indexOf("project") + 1, fields.indexOf("spending_limits"));
        assertEquals(fields.indexOf("spending_limits") + 1, fields.indexOf("cost_object"));
    }

    @Test
    public void testCostObjectFollowsProjectWithoutSpendingLimits() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getProject()).thenReturn("spend");
        when(context.getCostObject()).thenReturn("spend");
        when(context.getCostObjectSource()).thenReturn(CostObject.Source.KEY);

        JsonNode log = logOf(context);

        assertEquals("spend", log.get("cost_object").get("id").asText());
        assertEquals("key", log.get("cost_object").get("source").asText());
        List<String> fields = new ArrayList<>();
        log.fieldNames().forEachRemaining(fields::add);
        assertEquals(fields.indexOf("project") + 1, fields.indexOf("cost_object"));
    }

    @Test
    public void testNoCostObjectWhenUnknown() {
        assertFalse(logOf(mock(AnalyticsLogContext.class)).has("cost_object"));
    }

    @Test
    public void testCostObjectFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .costObject("ORG")
                .costObjectSource(CostObject.Source.DEFAULT)
                .requestBody("{}")
                .build();

        AnalyticsLogContext row = AnalyticsLogContext.from(record, null, null, false);

        assertEquals("ORG", row.getCostObject());
        assertEquals(CostObject.Source.DEFAULT, row.getCostObjectSource());
    }

    @Test
    public void testBackgroundJobRecordStoredWithoutCostObjectLoadsWithNone() {
        BackgroundJobRecord record = ProxyUtil.convertToObject("{\"requestBody\":\"{}\"}", BackgroundJobRecord.class);

        assertNull(record.costObject());
        assertFalse(logOf(AnalyticsLogContext.from(record, null, null, false)).has("cost_object"));
    }

    @Test
    public void testSpendingLimitsOfSelfApplyingPolicyHaveNoAssignment() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(paid("ORG", "ORG/personal", "ORG/personal", null));

        JsonNode limits = logOf(context).get("spending_limits");

        assertEquals("ORG/personal", limits.get("policy").asText());
        assertFalse(limits.has("assignment"));
    }

    @Test
    public void testSpendingLimitsWithoutPayer() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(new BudgetCheck(SpendingLimitMode.ENFORCE, "ORG", BudgetCheck.Outcome.NO_BUDGET, null));

        JsonNode limits = logOf(context).get("spending_limits");

        assertEquals("{\"mode\":\"enforce\",\"cost_object\":\"ORG\",\"outcome\":\"no_budget\"}", limits.toString());
    }

    @Test
    public void testSpendingLimitsPackageIsWrittenAfterOutcome() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA").exhausted("engineering"));

        assertEquals("{\"mode\":\"enforce\",\"cost_object\":\"projA\",\"outcome\":\"exhausted\",\"package\":\"engineering\"}",
                logOf(context).get("spending_limits").toString());
    }

    @Test
    public void testSpendingLimitsHaveNoPackageWhenNull() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA").exhausted(null));

        assertEquals("{\"mode\":\"enforce\",\"cost_object\":\"projA\",\"outcome\":\"exhausted\"}",
                logOf(context).get("spending_limits").toString());
    }

    @Test
    public void testSpendingLimitsPackageIsEscaped() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA").exhausted("e\"n\\g"));

        assertEquals("e\"n\\g", logOf(context).get("spending_limits").get("package").asText());
    }

    @Test
    public void testPaidRowHasThePackageAfterOutcome() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        BudgetPayer payer = new BudgetPayer("projA", new BudgetInstance("projA/a1", "projA-a1", new Policy(), new PolicyAssignment(), List.of()),
                "user", "m");
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA").paidBy(payer, "engineering"));

        JsonNode limits = logOf(context).get("spending_limits");

        assertEquals(List.of("mode", "cost_object", "outcome", "package", "policy", "assignment"), fieldNames(limits));
        assertEquals("engineering", limits.get("package").asText());
    }

    @Test
    public void testPaidRowHasNoPackageWhenNull() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        BudgetPayer payer = new BudgetPayer("projA", new BudgetInstance("projA/a1", "projA-a1", new Policy(), new PolicyAssignment(), List.of()),
                "user", "m");
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA").paidBy(payer, null));

        assertEquals(List.of("mode", "cost_object", "outcome", "policy", "assignment"), fieldNames(logOf(context).get("spending_limits")));
    }

    @Test
    public void testSpendingLimitsOffHaveTheModeOnly() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(BudgetCheck.OFF);

        assertEquals("{\"mode\":\"off\"}", logOf(context).get("spending_limits").toString());
    }

    @Test
    public void testSpendingLimitsWithoutOutcomeWhenTheCounterWasNotRead() {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getBudgetCheck()).thenReturn(new BudgetCheck(SpendingLimitMode.SHADOW, "projA", null, null));

        assertEquals("{\"mode\":\"shadow\",\"cost_object\":\"projA\"}", logOf(context).get("spending_limits").toString());
    }

    @Test
    public void testSpendingLimitsAreOmittedWithoutCheck() {
        assertFalse(logOf(mock(AnalyticsLogContext.class)).has("spending_limits"));
    }

    @Test
    public void testRouterRowHasNoSpendingLimits() {
        RouterDecision decision = new RouterDecision(router("r1"), InterfaceType.OPENAI_CHAT_COMPLETIONS, List.of("m1"), 3);
        RouterDecision.Hop hop = new RouterDecision.Hop("routerspan", null, null, List.of("r1"));
        AnalyticsLogContext serving = row("m1", "{}")
                .budgetCheck(paid("projA", "projA-a1", "projA/a1", new PolicyAssignment()))
                .build();
        assertTrue(logOf(serving).has("spending_limits"));

        AnalyticsLogContext router = AnalyticsLogContext.routerRow(serving, decision.toAnalyticsDecision(), hop, TokenStatsTracker.UsageStats.EMPTY);

        assertNull(router.getBudgetCheck());
        assertFalse(logOf(router).has("spending_limits"));
    }

    @Test
    public void testBackgroundJobRowHasNoSpendingLimits() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("gpt-4")
                .requestBody("{}")
                .build();

        AnalyticsLogContext context = AnalyticsLogContext.from(record, null, null, false);

        assertNull(context.getBudgetCheck());
        assertFalse(logOf(context).has("spending_limits"));
    }

    @Test
    public void testUpstreamIdIsWrittenAfterUpstreamUri() {
        JsonNode response = logOf(row("m", "{}").upstreamEndpoint("http://up-a/v1").upstreamId("a").build()).get("response");

        assertEquals("http://up-a/v1", response.get("upstream_uri").asText());
        assertEquals("a", response.get("upstream_id").asText());
        assertEquals(List.of("status", "upstream_uri", "upstream_id"), fieldNames(response).subList(0, 3));
    }

    @Test
    public void testUpstreamIdIsWrittenAfterStatusWithoutUpstreamUri() {
        JsonNode response = logOf(row("m", "{}").upstreamId("a").build()).get("response");

        assertFalse(response.has("upstream_uri"));
        assertEquals(List.of("status", "upstream_id"), fieldNames(response).subList(0, 2));
    }

    @Test
    public void testUpstreamIdIsOmittedWhenNull() {
        JsonNode response = logOf(row("m", "{}").upstreamEndpoint("http://up-a/v1").build()).get("response");

        assertEquals("http://up-a/v1", response.get("upstream_uri").asText());
        assertFalse(response.has("upstream_id"));
    }

    @Test
    public void testUpstreamIdIsEscaped() {
        JsonNode response = logOf(row("m", "{}").upstreamId("a\"b\\c").build()).get("response");

        assertEquals("a\"b\\c", response.get("upstream_id").asText());
    }

    @Test
    public void testRouterRowHasNoUpstreamId() {
        RouterDecision decision = new RouterDecision(router("r1"), InterfaceType.OPENAI_CHAT_COMPLETIONS, List.of("m1"), 3);
        RouterDecision.Hop hop = new RouterDecision.Hop("routerspan", null, null, List.of("r1"));
        AnalyticsLogContext serving = row("m1", "{}").upstreamId("a").build();

        AnalyticsLogContext router = AnalyticsLogContext.routerRow(serving, decision.toAnalyticsDecision(), hop, TokenStatsTracker.UsageStats.EMPTY);

        assertNull(router.getUpstreamId());
        assertFalse(logOf(router).get("response").has("upstream_id"));
    }

    @Test
    public void testRootDeploymentFollowsTheParent() {
        JsonNode log = logOf(row("m", "{}").parentDeployment("app").rootDeployment("app")
                .executionPath(List.of("app", "m")).build());

        List<String> fields = fieldNames(log);
        assertEquals(List.of("deployment", "parent_deployment", "root_deployment", "execution_path"),
                fields.subList(fields.indexOf("deployment"), fields.indexOf("execution_path") + 1));
        assertEquals("app", log.get("root_deployment").asText());
    }

    @Test
    public void testRootDeploymentFollowsTheDeploymentOfRootRow() {
        JsonNode log = logOf(row("m", "{}").rootDeployment("m").executionPath(List.of("m")).build());

        List<String> fields = fieldNames(log);
        assertEquals(List.of("deployment", "root_deployment", "execution_path"),
                fields.subList(fields.indexOf("deployment"), fields.indexOf("execution_path") + 1));
    }

    @Test
    public void testNoRootDeploymentWhenTheRowHasNone() {
        assertFalse(logOf(row("m", "{}").build()).has("root_deployment"));
    }

    @Test
    public void testRootDeploymentFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("gpt-4")
                .rootDeployment("r3")
                .requestBody("{}")
                .build();

        assertEquals("r3", logOf(AnalyticsLogContext.from(record, null, null, false)).get("root_deployment").asText());
    }

    @Test
    public void testUpstreamIdFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("m")
                .upstreamId("a")
                .requestBody("{}")
                .build();

        assertEquals("a", logOf(AnalyticsLogContext.from(record, null, null, false)).get("response").get("upstream_id").asText());
    }

    @Test
    public void testBackgroundJobRecordStoredWithoutUpstreamIdLoadsWithNone() {
        BackgroundJobRecord record = ProxyUtil.convertToObject("{\"requestBody\":\"{}\",\"upstreamEndpoint\":\"http://up-a/v1\"}",
                BackgroundJobRecord.class);

        assertNull(record.upstreamId());
        JsonNode response = logOf(AnalyticsLogContext.from(record, null, null, false)).get("response");
        assertEquals("http://up-a/v1", response.get("upstream_uri").asText());
        assertFalse(response.has("upstream_id"));
    }

    @SneakyThrows
    @Test
    public void testCacheWriteTokensByTtlIsWrittenAfterCacheWriteTokens() {
        PromptTokensDetails promptDetails = new PromptTokensDetails();
        promptDetails.setCacheWriteTokens(500);
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(515);
        tokenUsage.setCompletionTokens(5);
        tokenUsage.setTotalTokens(520);
        tokenUsage.setPromptTokensDetails(promptDetails);
        Map<String, Long> byTtl = new LinkedHashMap<>();
        byTtl.put("1h", 300L);
        byTtl.put("5m", 200L);
        tokenUsage.setCacheWriteTokensByTtl(byTtl);

        assertEquals("""
                {"completion_tokens":5,"prompt_tokens":515,"total_tokens":520,\
                "prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":500,"cache_write_tokens_by_ttl":{"1h":300,"5m":200}}}""",
                logTokenUsage(tokenUsage));
    }

    @SneakyThrows
    @Test
    public void testNoCacheWriteTokensByTtlWithoutSplit() {
        PromptTokensDetails promptDetails = new PromptTokensDetails();
        promptDetails.setCacheWriteTokens(100);
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokensDetails(promptDetails);

        assertEquals("""
                {"completion_tokens":0,"prompt_tokens":0,"total_tokens":0,\
                "prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":100}}""",
                logTokenUsage(tokenUsage));
    }

    // app-to-model-accounting "Rates in the analytics row"

    @Test
    public void testRatesAreWrittenAfterDeploymentPrice() {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(250000);
        tokenUsage.setCompletionTokens(1000);
        tokenUsage.setTotalTokens(251000);
        tokenUsage.setCost(new BigDecimal("1.5225"));
        tokenUsage.setAggCost(new BigDecimal("1.5225"));
        tokenUsage.setRates(new AppliedRates(new BigDecimal("0.000006"), new BigDecimal("0.0000225"), new BigDecimal("0.0000003"), null, Map.of()));

        assertTrue(rawRow(tokenUsage).contains("""
                "deployment_price":1.5225,"rates":{"prompt":0.000006,"completion":0.0000225,"cache_read":0.0000003},"price":1.5225}"""));
    }

    @Test
    public void testRatesOfCacheWritesKeepTheTtlOrder() {
        Map<String, BigDecimal> rateByTtl = new LinkedHashMap<>();
        rateByTtl.put("1h", new BigDecimal("0.000006"));
        rateByTtl.put("5m", new BigDecimal("0.00000375"));
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCost(new BigDecimal("0.0019"));
        tokenUsage.setRates(new AppliedRates(new BigDecimal("0.000003"), new BigDecimal("0.000015"), new BigDecimal("0.0000003"),
                new BigDecimal("0.00000375"), rateByTtl));

        assertTrue(rawRow(tokenUsage).contains("""
                "rates":{"prompt":0.000003,"completion":0.000015,"cache_read":0.0000003,"cache_write":0.00000375,\
                "cache_write_by_ttl":{"1h":0.000006,"5m":0.00000375}}"""));
    }

    @Test
    public void testRatesAreOmittedWhenNull() {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCost(new BigDecimal("0.01"));
        tokenUsage.setAggCost(new BigDecimal("0.01"));

        assertEquals("""
                {"completion_tokens":0,"prompt_tokens":0,"total_tokens":0,"deployment_price":0.01,"price":0.01}""",
                logTokenUsage(tokenUsage));
    }

    @Test
    public void testRatesUsePlainNotation() {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCost(new BigDecimal("0.01"));
        tokenUsage.setRates(new AppliedRates(new BigDecimal("1E-7"), null, null, null, Map.of()));

        assertTrue(rawRow(tokenUsage).contains("\"rates\":{\"prompt\":0.0000001}"));
    }

    @Test
    public void testEffectiveCacheWriteTotalWithMissingNativeDetails() {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setCacheWriteTokensForAnalytics(300L);
        tokenUsage.setCacheWriteTokensByTtl(Map.of("12h", 300L));

        assertEquals("""
                {"completion_tokens":0,"prompt_tokens":0,"total_tokens":0,\
                "prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":300,"cache_write_tokens_by_ttl":{"12h":300}}}""",
                logTokenUsage(tokenUsage));
        assertNull(tokenUsage.getPromptTokensDetails());
    }

    @Test
    public void testEffectiveCacheWriteTotalWithoutTtlSplit() {
        PromptTokensDetails details = new PromptTokensDetails();
        details.setCacheWriteTokens(100);
        TokenUsage usage = new TokenUsage();
        usage.setPromptTokensDetails(details);
        usage.setCacheWriteTokensForAnalytics(300L);
        assertEquals("""
                {"completion_tokens":0,"prompt_tokens":0,"total_tokens":0,\
                "prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":300}}""", logTokenUsage(usage));
        assertEquals(100, details.getCacheWriteTokens());
    }

    @Test
    public void testApiKeyIsWrittenAfterCostObject() {
        JsonNode log = logOf(row("m", "{}").costObject("projA").costObjectSource(CostObject.Source.KEY)
                .apiKeyId("keys/platform/k1").build());

        assertEquals("keys/platform/k1", log.get("api_key").get("id").asText());
        List<String> fields = fieldNames(log);
        assertEquals(fields.indexOf("cost_object") + 1, fields.indexOf("api_key"));
    }

    @Test
    public void testApiKeyIsOmittedWhenNull() {
        assertFalse(logOf(row("m", "{}").build()).has("api_key"));
    }

    @Test
    public void testApiKeyIsEscaped() {
        assertEquals("keys/platform/a\"b\\c", logOf(row("m", "{}").apiKeyId("keys/platform/a\"b\\c").build()).get("api_key").get("id").asText());
    }

    @Test
    public void testApiKeyFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("m")
                .keyId("keys/platform/k1")
                .requestBody("{}")
                .build();

        assertEquals("keys/platform/k1", logOf(AnalyticsLogContext.from(record, null, null, false)).get("api_key").get("id").asText());
    }

    @Test
    public void testBackgroundJobRecordStoredWithoutKeyIdLoadsWithNone() {
        BackgroundJobRecord record = ProxyUtil.convertToObject("{\"requestBody\":\"{}\"}", BackgroundJobRecord.class);

        assertNull(record.keyId());
        assertFalse(logOf(AnalyticsLogContext.from(record, null, null, false)).has("api_key"));
    }

    @Test
    public void testApiKeyUidIsWrittenAfterId() {
        JsonNode log = logOf(row("m", "{}").apiKeyId("keys/platform/k1").apiKeyUid("0b8d6f2e-3a4c-3d5e-9f60-718293a4b5c6").build());

        assertEquals("""
                {"id":"keys/platform/k1","uid":"0b8d6f2e-3a4c-3d5e-9f60-718293a4b5c6"}""", log.get("api_key").toString());
    }

    @Test
    public void testApiKeyUidIsOmittedWhenNull() {
        assertEquals("{\"id\":\"keys/platform/k1\"}", logOf(row("m", "{}").apiKeyId("keys/platform/k1").build()).get("api_key").toString());
    }

    @Test
    public void testApiKeyUidFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("m")
                .keyId("keys/platform/k1")
                .keyUid("0b8d6f2e-3a4c-3d5e-9f60-718293a4b5c6")
                .requestBody("{}")
                .build();

        JsonNode apiKey = logOf(AnalyticsLogContext.from(record, null, null, false)).get("api_key");
        assertEquals("0b8d6f2e-3a4c-3d5e-9f60-718293a4b5c6", apiKey.get("uid").asText());
    }

    @Test
    public void testBackgroundJobRecordStoredWithoutKeyUidLoadsWithNone() {
        BackgroundJobRecord record = ProxyUtil.convertToObject("{\"requestBody\":\"{}\",\"keyId\":\"keys/platform/k1\"}",
                BackgroundJobRecord.class);

        assertNull(record.keyUid());
        assertFalse(logOf(AnalyticsLogContext.from(record, null, null, false)).get("api_key").has("uid"));
    }

    @Test
    public void testSelectionIsWrittenAndTheRouterRowHasNone() {
        RouterDecision decision = new RouterDecision(router("r1"), InterfaceType.OPENAI_CHAT_COMPLETIONS, List.of("m1", "m2"), 3);
        decision.skip(502, "upstream");
        RouterDecision.Hop hop = new RouterDecision.Hop("routerspan", null, null, List.of("r1"));
        AnalyticsLogContext serving = row("m2", "{}").selection(decision.toSelection()).build();

        JsonNode selection = logOf(serving).get("selection");
        assertEquals("r1", selection.get("router").asText());
        assertEquals(2, selection.get("attempt").asInt());

        AnalyticsLogContext router = AnalyticsLogContext.routerRow(serving, decision.toAnalyticsDecision(), hop, TokenStatsTracker.UsageStats.EMPTY);
        assertNull(router.getSelection());
        assertFalse(logOf(router).has("selection"));
    }

    @Test
    public void testSelectionFromBackgroundJobRecord() {
        RouterDecision decision = new RouterDecision(router("r3"), InterfaceType.OPENAI_RESPONSES, List.of("gpt-4"), 3);
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("gpt-4")
                .decision(decision.toAnalyticsDecision())
                .routerHop(new RouterDecision.Hop("routerspan", null, null, List.of("r3")))
                .requestBody("{}")
                .build();

        JsonNode selection = logOf(AnalyticsLogContext.from(record, null, null, false)).get("selection");
        assertEquals("r3", selection.get("router").asText());
        assertEquals(1, selection.get("attempt").asInt());
    }

    @Test
    public void testSelectionKeptInBackgroundJobRecordWithoutDecision() {
        // a job of a candidate behind its own interceptors: the pass that recorded it had no decision, only the chain's pick
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .deploymentName("m-int")
                .selection(new RouterDecision.Selection("r1", 2))
                .requestBody("{}")
                .build();

        assertEquals(new RouterDecision.Selection("r1", 2), AnalyticsLogContext.from(record, null, null, false).getSelection());
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> fields = new ArrayList<>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private static BudgetCheck paid(String costObject, String policyPath, String id, PolicyAssignment assignment) {
        BudgetPayer payer = new BudgetPayer(costObject, new BudgetInstance(id, policyPath, new Policy(), assignment, List.of()), "user", null);
        return new BudgetCheck(SpendingLimitMode.SHADOW, costObject, BudgetCheck.Outcome.PAID, payer);
    }

    @SneakyThrows
    private static JsonNode logOf(AnalyticsLogContext context) {
        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));
        return ProxyUtil.MAPPER.readTree(buffer.toString());
    }

    @Test
    public void testOperationDurationFromBackgroundJobRecord() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .requestTimestamp(System.currentTimeMillis() - 60_000)
                .requestBody("{}")
                .build();

        assertTrue(AnalyticsLogContext.from(record, null, null, false).getOperationDurationMs() >= 60_000);
    }

    @Test
    public void testOperationDurationOfCompletedBackgroundJob() {
        BackgroundJobRecord record = BackgroundJobRecord.builder()
                .requestTimestamp(System.currentTimeMillis() - 600_000)
                .requestBody("{}")
                .build();
        ResponsesApiClient.TerminalResult result = new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), null, ProxyUtil.MAPPER.createObjectNode());

        assertTrue(AnalyticsLogContext.from(record, result, null, false).getOperationDurationMs() >= 600_000);
    }

    @SneakyThrows
    @Test
    public void testRowWithoutResponseBodyHasEmptyBody() {
        // an error answer Core gives itself that keeps its bodies, a 400: a request body, a status, no response body and no tokens
        AnalyticsLogContext context = AnalyticsLogContext.builder()
                .deploymentName("m")
                .traceId("trace-m")
                .requestBody(Buffer.buffer("{\"messages\":[]}"))
                .responseStatusCode(400)
                .build();

        String line = line(context);
        JsonNode row = ProxyUtil.MAPPER.readTree(line);

        assertEquals("{\"messages\":[]}", row.get("request").get("body").asText());
        assertEquals("400", row.get("response").get("status").asText());
        assertEquals("", row.get("response").get("body").asText());
        assertFalse(row.get("response").has("upstream_uri"));
        assertFalse(row.has("token_usage"));
        assertFalse(row.has("error"));
        // the line ends exactly as the line of any row did before this setting existed
        assertTrue(line.endsWith("\"response\":{\"status\":\"400\",\"body\":\"\"}}"), line);
    }

    @SneakyThrows
    private static String line(AnalyticsLogContext context) {
        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));
        return buffer.toString();
    }

    /**
     * Writes a whole log line for the given usage and returns its "token_usage" member, so the
     * surrounding line has to stay parseable too. Field order is preserved by the parser.
     */
    @SneakyThrows
    private static String logTokenUsage(TokenUsage tokenUsage) {
        return ProxyUtil.MAPPER.readTree(rawRow(tokenUsage)).get("token_usage").toString();
    }

    /**
     * The row as Core writes it, before a JSON parser could change how a number is spelled.
     */
    @SneakyThrows
    private static String rawRow(TokenUsage tokenUsage) {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getTokenUsage()).thenReturn(tokenUsage);

        StringBuilder buffer = new StringBuilder();
        new GfLogStore(settings(false)).append(context, capturingEntry(buffer));
        return buffer.toString();
    }

    private static Config config(Rule... securedSubject) {
        Config config = new Config();
        config.getAnalytics().setSecuredSubject(List.of(securedSubject));
        return config;
    }

    private static Rule rule(String source, Rule.Function function, String... targets) {
        Rule rule = new Rule();
        rule.setSource(source);
        rule.setFunction(function);
        rule.setTargets(List.of(targets));
        return rule;
    }

    private static AnalyticsLogContext.AnalyticsLogContextBuilder row(String deployment, String requestBody) {
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(7);
        return AnalyticsLogContext.builder()
                .deploymentName(deployment)
                .traceId("trace-" + deployment)
                .tokenUsage(tokenUsage)
                .requestBody(Buffer.buffer(requestBody))
                .responseStatusCode(200);
    }

    private static AnalyticsLogContext.AnalyticsLogContextBuilder mcpRow(String answer) {
        return row("t", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"search\",\"arguments\":{\"q\":\"x\"}}}")
                .requestUri("/v1/toolset/t/mcp")
                .mcpCall(new McpCall("tools/call", "search"))
                .responseBody(Buffer.buffer(answer));
    }

    private static AnalyticsSettings percentOfHeap(double maxPendingBodyHeapPercent) {
        return AnalyticsSettings.from(new JsonObject().put("maxPendingBodyHeapPercent", maxPendingBodyHeapPercent));
    }

    /**
     * On a heap of {@value #HEAP_BYTES} bytes, so that 10 percent is a limit of 1,000 bytes.
     */
    private static GfLogStore store(AnalyticsSettings settings) {
        return store(settings, HEAP_BYTES);
    }

    private static GfLogStore store(AnalyticsSettings settings, long maxHeapBytes) {
        // the global registry keeps the first gauge registered under a name, which stays bound to an earlier store
        Metrics.globalRegistry.find(PENDING_BODY_BYTES).meters().forEach(Metrics.globalRegistry::remove);
        return new GfLogStore(settings, maxHeapBytes);
    }

    private long pendingBodyBytes() {
        return (long) meters.get(PENDING_BODY_BYTES).gauge().value();
    }

    private long bodiesSkipped() {
        return (long) meters.get(BODIES_SKIPPED).counter().count();
    }

    private static AnalyticsLogContext mockHeaders(Map<String, List<String>> headers) {
        AnalyticsLogContext context = mock(AnalyticsLogContext.class);
        when(context.getRequestHeaders()).thenReturn(headers);
        return context;
    }

    /**
     * Goes through the real settings parser, so the claim paths are split exactly as they are in production.
     */
    static AnalyticsSettings settings(boolean collectClaims, String... claimPaths) {
        return AnalyticsSettings.from(new JsonObject()
                .put("collectClaims", collectClaims)
                .put("claimsAllowlist", new JsonArray(List.of(claimPaths))));
    }

    /**
     * @param allowlist null leaves the setting out entirely, which disables the header allowlist.
     */
    private static AnalyticsSettings headerSettings(List<String> blacklist, List<String> allowlist) {
        JsonObject settings = new JsonObject()
                .put("collectHeaders", true)
                .put("headersBlacklist", new JsonArray(blacklist));
        if (allowlist != null) {
            settings.put("headersAllowlist", new JsonArray(allowlist));
        }
        return AnalyticsSettings.from(settings);
    }

    @SneakyThrows
    private static ObjectNode userClaims(String json) {
        return (ObjectNode) ProxyUtil.MAPPER.readTree(json);
    }

    /**
     * A lone surrogate has no UTF-8 encoding, so the cut must fall before the pair rather than between its halves.
     */
    private static void assertCutBeforeSurrogatePair(String written) {
        String cut = written.substring(0, written.length() - ">>".length());
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)),
                "Truncation left a lone high surrogate at the cut");
    }

    static LogEntry capturingEntry(StringBuilder buffer) {
        LogEntry entry = mock(LogEntry.class);
        when(entry.append(anyChar())).thenAnswer(cb -> {
            buffer.append((char) cb.getArgument(0));
            return entry;
        });
        when(entry.append(anyString(), anyInt(), anyInt())).thenAnswer(cb -> {
            buffer.append((String) cb.getArgument(0), cb.getArgument(1), cb.getArgument(2));
            return entry;
        });
        when(entry.append(anyString())).thenAnswer(cb -> {
            buffer.append((String) cb.getArgument(0));
            return entry;
        });
        return entry;
    }

    @SneakyThrows
    private static JsonNode parseWrapped(String member) {
        // member looks like: ,"claims":{...} ; wrap into a valid object and return the value node
        String json = "{" + member.substring(1) + "}";
        JsonNode root = ProxyUtil.MAPPER.readTree(json);
        return root.elements().next();
    }

    private static Router router(String name) {
        Router router = new Router();
        router.setName(name);
        return router;
    }
}
