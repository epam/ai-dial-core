package com.epam.aidial.core.server.token;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import io.vertx.core.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.Redisson;
import org.redisson.api.RBucket;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.ConfigSupport;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class TokenStatsTrackerTest {

    private static RedisServer redisServer;

    private static RedissonClient redissonClient;

    private static final Duration TTL = Duration.ofHours(1);

    private static final Duration BACKGROUND_TTL = Duration.ofDays(2);

    private static final String PREFIX = "prefix";

    @Mock
    private AsyncTaskExecutor taskExecutor;

    @InjectMocks
    private TokenStatsTracker tracker;

    private LockService lockService;

    @BeforeAll
    public static void beforeAll() throws IOException {
        redisServer = RedisServer.newRedisServer()
                .port(16370)
                .setting("bind 127.0.0.1")
                .setting("maxmemory 16M")
                .setting("maxmemory-policy volatile-lfu")
                .build();
        redisServer.start();
        ConfigSupport configSupport = new ConfigSupport();
        org.redisson.config.Config redisClientConfig = configSupport.fromYAML("""
                {
                  "singleServerConfig": {
                     "address": "redis://localhost:16370"
                  }
                }
                """, org.redisson.config.Config.class);

        redissonClient = Redisson.create(redisClientConfig);
    }

    @AfterAll
    public static void afterAll() throws IOException {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (redisServer != null) {
            redisServer.stop();
        }
    }

    @BeforeEach
    public void beforeEach() {
        RKeys keys = redissonClient.getKeys();
        for (String key : keys.getKeys()) {
            keys.delete(key);
        }
        lockService = new LockService(redissonClient, null);
        tracker = new TokenStatsTracker(taskExecutor, redissonClient, lockService, PREFIX, BlockingCallTracer.NOOP, TTL, BACKGROUND_TTL);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
    }

    /**
     * Tests the flow: chat back-end -> core -> app -> core -> model
     */
    @Test
    public void testWorkflow() {
        final String traceId = "trace-id";
        ProxyContext chatBackend = mock(ProxyContext.class);
        when(chatBackend.getSpanId()).thenReturn("chat");
        when(chatBackend.getTraceId()).thenReturn(traceId);
        when(chatBackend.isOriginalRequest()).thenReturn(true);

        // chat calls app -> core starts span
        tracker.startSpan(chatBackend);


        ProxyContext app = mock(ProxyContext.class);
        when(app.getSpanId()).thenReturn("app");
        when(app.getTraceId()).thenReturn(traceId);
        when(app.getParentSpanId()).thenReturn("chat");

        // app calls model -> core starts span
        tracker.startSpan(app);

        ProxyContext model = mock(ProxyContext.class);
        when(model.getSpanId()).thenReturn("model");
        when(model.getTraceId()).thenReturn(traceId);
        when(model.getParentSpanId()).thenReturn("app");

        // core starts span for the model's own hop
        tracker.startSpan(model);

        TokenUsage modelTokenUsage = new TokenUsage();
        modelTokenUsage.setTotalTokens(100);
        modelTokenUsage.setCompletionTokens(80);
        modelTokenUsage.setPromptTokens(20);
        modelTokenUsage.setCost(new BigDecimal("10.0"));
        modelTokenUsage.setAggCost(new BigDecimal("10.0"));

        // core receives response from model
        TokenStatsTracker.UsageStats modelStats = tracker.updateDeploymentStats(traceId, "model", "gpt-4", modelTokenUsage).result();
        assertNotNull(modelStats);
        assertEquals(100, modelStats.total().getTotalTokens());
        // the model never lists itself in its own breakdown - that's already its own tokenUsage
        assertEquals(0, modelStats.usagePerModel().size());

        // the model's direct ancestor (app) is the one that picks up the entry
        TokenStatsTracker.UsageStats appStatsAfterModel = tracker.getUsageStats(app).result();
        assertEquals(1, appStatsAfterModel.usagePerModel().size());
        assertEquals(0, appStatsAfterModel.usagePerModel().get(0).getIndex());
        assertEquals("gpt-4", appStatsAfterModel.usagePerModel().get(0).getModel());
        assertEquals(100, appStatsAfterModel.usagePerModel().get(0).getTotalTokens());

        // the app also self-reports its own usage in its response body. Its own counters are
        // *assigned* (5, not 100 + 5) but aggCost must keep the model's earlier contribution -
        // a plain assign there would silently erase it.
        TokenUsage appOwnUsage = new TokenUsage();
        appOwnUsage.setTotalTokens(5);
        appOwnUsage.setPromptTokens(5);
        TokenStatsTracker.UsageStats appStats = tracker.updateDeploymentStats(traceId, "app", "my-app", appOwnUsage).result();
        assertEquals(5, appStats.total().getTotalTokens());
        assertEquals(5, appStats.total().getPromptTokens());
        assertEquals(0, appStats.total().getCompletionTokens());
        assertEquals(new BigDecimal("10.0"), appStats.total().getAggCost());
        // the app's own view of its breakdown still only shows the model - never itself
        assertEquals(1, appStats.usagePerModel().size());
        assertEquals("gpt-4", appStats.usagePerModel().get(0).getModel());

        // core ends span for request to model
        tracker.endSpan(model);

        // core receives response from chat: chat never self-reports, so its own counters stay
        // at zero - only aggCost and usagePerModel roll up from descendants.
        Future<TokenUsage> appStatsFuture = tracker.getTokenStats(chatBackend);
        assertNotNull(appStatsFuture);
        TokenUsage tokenUsage = appStatsFuture.result();
        assertEquals(0, tokenUsage.getTotalTokens());
        assertEquals(0, tokenUsage.getCompletionTokens());
        assertEquals(0, tokenUsage.getPromptTokens());
        assertEquals(new BigDecimal("10.0"), tokenUsage.getAggCost());
        assertNull(tokenUsage.getCost());

        // the breakdown at the chat span shows both contributors, additively (no suppression) -
        // chat is an ancestor of both the model and the app, so it picks up both entries
        TokenStatsTracker.UsageStats chatStats = tracker.getUsageStats(chatBackend).result();
        assertEquals(2, chatStats.usagePerModel().size());
        assertEquals("gpt-4", chatStats.usagePerModel().get(0).getModel());
        assertEquals(100, chatStats.usagePerModel().get(0).getTotalTokens());
        assertEquals("my-app", chatStats.usagePerModel().get(1).getModel());
        assertEquals(5, chatStats.usagePerModel().get(1).getTotalTokens());

        // core ends span for request to app
        tracker.endSpan(chatBackend);
        assertNull(tracker.getTokenStats(chatBackend).result());
    }

    @Test
    public void testFallbackKeepsTheFailedCandidatesRollUp() {
        final String traceId = "trace-id-fallback";
        Model appA = new Model();
        appA.setName("app-a");
        Model appB = new Model();
        appB.setName("app-b");
        ProxyContext pass = mock(ProxyContext.class);
        when(pass.getSpanId()).thenReturn("pass");
        when(pass.getTraceId()).thenReturn(traceId);
        when(pass.getDeployment()).thenReturn(appA);
        tracker.startSpan(pass);

        // app-a calls gpt-4, which reports before app-a fails with a retriable status
        ProxyContext child = mock(ProxyContext.class);
        when(child.getSpanId()).thenReturn("child");
        when(child.getTraceId()).thenReturn(traceId);
        when(child.getParentSpanId()).thenReturn("pass");
        tracker.startSpan(child);
        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(10);
        usage.setAggCost(new BigDecimal("0.3"));
        TokenStatsTracker.UsageStats stats = tracker.updateDeploymentStats(traceId, "child", "gpt-4", usage).result();
        assertEquals(List.of(new TokenStatsTracker.AggregatedCost("app-a", new BigDecimal("0.3"))), stats.aggregatedCosts());

        // the pass is re-entered with app-b
        when(pass.getDeployment()).thenReturn(appB);
        tracker.startSpan(pass);

        TokenStatsTracker.UsageStats passStats = tracker.getUsageStats(pass).result();
        assertEquals(new BigDecimal("0.3"), passStats.total().getAggCost());
        assertEquals(1, passStats.usagePerModel().size());
        assertEquals("gpt-4", passStats.usagePerModel().get(0).getModel());

        // a model app-b calls credits app-b
        ProxyContext second = mock(ProxyContext.class);
        when(second.getSpanId()).thenReturn("second");
        when(second.getTraceId()).thenReturn(traceId);
        when(second.getParentSpanId()).thenReturn("pass");
        tracker.startSpan(second);
        TokenStatsTracker.UsageStats later = tracker.updateDeploymentStats(traceId, "second", "gpt-4", usage).result();
        assertEquals(List.of(new TokenStatsTracker.AggregatedCost("app-b", new BigDecimal("0.3"))), later.aggregatedCosts());
        assertEquals(new BigDecimal("0.6"), tracker.getUsageStats(pass).result().total().getAggCost());
    }

    @Test
    public void testSameDeploymentCalledTwiceAppendsTwoSeparateEntries() {
        final String traceId = "trace-id-repeat";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);

        // two different branches under the same root both call gpt-4
        ProxyContext branchA = mock(ProxyContext.class);
        when(branchA.getSpanId()).thenReturn("branch-a");
        when(branchA.getTraceId()).thenReturn(traceId);
        when(branchA.getParentSpanId()).thenReturn("root");
        tracker.startSpan(branchA);

        ProxyContext branchB = mock(ProxyContext.class);
        when(branchB.getSpanId()).thenReturn("branch-b");
        when(branchB.getTraceId()).thenReturn(traceId);
        when(branchB.getParentSpanId()).thenReturn("root");
        tracker.startSpan(branchB);

        TokenUsage firstCall = new TokenUsage();
        firstCall.setTotalTokens(10);
        firstCall.setPromptTokens(10);
        firstCall.setAggCost(new BigDecimal("1.0"));
        tracker.updateDeploymentStats(traceId, "branch-a", "gpt-4", firstCall);

        TokenUsage secondCall = new TokenUsage();
        secondCall.setTotalTokens(20);
        secondCall.setCompletionTokens(20);
        secondCall.setAggCost(new BigDecimal("2.0"));
        tracker.updateDeploymentStats(traceId, "branch-b", "gpt-4", secondCall);

        TokenStatsTracker.UsageStats stats = tracker.getUsageStats(root).result();

        // no merge-by-name: each report from "gpt-4" is its own entry, not summed together
        assertEquals(2, stats.usagePerModel().size());
        UsagePerModel first = stats.usagePerModel().get(0);
        assertEquals("gpt-4", first.getModel());
        assertEquals(0, first.getIndex());
        assertEquals(10, first.getTotalTokens());
        assertEquals(10, first.getPromptTokens());
        assertEquals(0, first.getCompletionTokens());

        UsagePerModel second = stats.usagePerModel().get(1);
        assertEquals("gpt-4", second.getModel());
        assertEquals(1, second.getIndex());
        assertEquals(20, second.getTotalTokens());
        assertEquals(0, second.getPromptTokens());
        assertEquals(20, second.getCompletionTokens());

        // root is a pure ancestor of both branches - it never self-reports, so its own
        // counters stay at zero; only aggCost accumulates from both branches.
        assertEquals(0, stats.total().getTotalTokens());
        assertEquals(new BigDecimal("3.0"), stats.total().getAggCost());
    }

    @Test
    public void testSoloModelCallHasEmptyUsagePerModel() {
        final String traceId = "trace-id-solo";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);

        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(42);
        usage.setPromptTokens(10);
        usage.setCompletionTokens(32);
        usage.setCost(new BigDecimal("1.0"));
        usage.setAggCost(new BigDecimal("1.0"));

        // a client calling a Model directly (no App in between) has no ancestors, so nothing
        // ever merges it into a usagePerModel breakdown - only the top-level tokenUsage carries it
        TokenStatsTracker.UsageStats stats = tracker.updateDeploymentStats(traceId, "root", "gpt-4", usage).result();

        assertEquals(42, stats.total().getTotalTokens());
        assertEquals(List.of(), stats.usagePerModel());
    }

    @Test
    public void testMissingTraceReturnsEmptyUsageStats() {
        ProxyContext ctx = mock(ProxyContext.class);
        when(ctx.getTraceId()).thenReturn("nonexistent-trace");

        TokenStatsTracker.UsageStats stats = tracker.getUsageStats(ctx).result();
        assertNotNull(stats);
        assertNull(stats.total());
        assertEquals(List.of(), stats.usagePerModel());
    }

    /**
     * Tests the flow: chat back-end -> core -> router-app -> core -> inner-app -> core -> model.
     * Both ancestor apps must be credited with the model's cost, and the mechanism must not care
     * that they are Applications specifically - only that a deployment name was recorded on the span.
     */
    @Test
    public void testAggregatedCostCreditsEveryAncestorRegardlessOfKind() {
        final String traceId = "trace-id-aggregated";

        ProxyContext chatBackend = mock(ProxyContext.class);
        when(chatBackend.getSpanId()).thenReturn("chat");
        when(chatBackend.getTraceId()).thenReturn(traceId);
        // the top-level span has no deployment of its own (a bare chat client) - it must be
        // skipped, not credited, even though it is a real ancestor of the model
        tracker.startSpan(chatBackend);

        Application router = new Application();
        router.setName("router-app");
        ProxyContext routerCtx = mock(ProxyContext.class);
        when(routerCtx.getSpanId()).thenReturn("router");
        when(routerCtx.getTraceId()).thenReturn(traceId);
        when(routerCtx.getParentSpanId()).thenReturn("chat");
        when(routerCtx.getDeployment()).thenReturn(router);
        tracker.startSpan(routerCtx);

        Application inner = new Application();
        inner.setName("inner-app");
        ProxyContext innerCtx = mock(ProxyContext.class);
        when(innerCtx.getSpanId()).thenReturn("inner");
        when(innerCtx.getTraceId()).thenReturn(traceId);
        when(innerCtx.getParentSpanId()).thenReturn("router");
        when(innerCtx.getDeployment()).thenReturn(inner);
        tracker.startSpan(innerCtx);

        ProxyContext modelCtx = mock(ProxyContext.class);
        when(modelCtx.getSpanId()).thenReturn("model");
        when(modelCtx.getTraceId()).thenReturn(traceId);
        when(modelCtx.getParentSpanId()).thenReturn("inner");
        tracker.startSpan(modelCtx);

        TokenUsage modelUsage = new TokenUsage();
        modelUsage.setTotalTokens(100);
        modelUsage.setCost(new BigDecimal("0.40"));
        modelUsage.setAggCost(new BigDecimal("0.40"));

        TokenStatsTracker.UsageStats stats = tracker.updateDeploymentStats(traceId, "model", "gpt-4o", modelUsage).result();

        // both Application ancestors are credited with the same delta - the mechanism never
        // special-cases which one is "closer"; the top-level bare-client span is skipped since
        // it has no recorded deployment name
        assertEquals(2, stats.aggregatedCosts().size());
        assertEquals("inner-app", stats.aggregatedCosts().get(0).deploymentName());
        assertEquals(new BigDecimal("0.40"), stats.aggregatedCosts().get(0).cost());
        assertEquals("router-app", stats.aggregatedCosts().get(1).deploymentName());
        assertEquals(new BigDecimal("0.40"), stats.aggregatedCosts().get(1).cost());

        // a second, unrelated model call under the same router charges only the router again,
        // not the inner app (it is not an ancestor of this new leaf) - deltas accumulate
        // independently per call, never double-counted
        ProxyContext secondModelCtx = mock(ProxyContext.class);
        when(secondModelCtx.getSpanId()).thenReturn("model-2");
        when(secondModelCtx.getTraceId()).thenReturn(traceId);
        when(secondModelCtx.getParentSpanId()).thenReturn("router");
        tracker.startSpan(secondModelCtx);

        TokenUsage secondUsage = new TokenUsage();
        secondUsage.setTotalTokens(50);
        secondUsage.setCost(new BigDecimal("0.10"));
        secondUsage.setAggCost(new BigDecimal("0.10"));

        TokenStatsTracker.UsageStats secondStats =
                tracker.updateDeploymentStats(traceId, "model-2", "gpt-4o-mini", secondUsage).result();
        assertEquals(1, secondStats.aggregatedCosts().size());
        assertEquals("router-app", secondStats.aggregatedCosts().get(0).deploymentName());
        assertEquals(new BigDecimal("0.10"), secondStats.aggregatedCosts().get(0).cost());
    }

    @Test
    public void testSecuredSpanMarksItselfAndEveryAncestor() {
        final String traceId = "trace-id-secured";
        tracker.startSpan(span(traceId, "chat", null, false));
        tracker.startSpan(span(traceId, "app", "chat", false));
        ProxyContext before = span(traceId, "model-0", "app", false);
        tracker.startSpan(before);
        tracker.startSpan(span(traceId, "model", "app", true));

        assertTrue(tracker.getUsageStats(traceId, "model").result().securedBelow());
        assertTrue(tracker.getUsageStats(traceId, "app").result().securedBelow());
        assertTrue(tracker.getUsageStats(traceId, "chat").result().securedBelow());
        // a sibling started before the secured call is not below it
        assertFalse(tracker.getUsageStats(traceId, "model-0").result().securedBelow());
        verify(before, never()).markCallerSecuredBelow();

        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(10);
        assertTrue(tracker.updateDeploymentStats(traceId, "app", "app", usage).result().securedBelow());
        assertFalse(tracker.updateDeploymentStats(traceId, "model-0", "m0", usage).result().securedBelow());
    }

    @Test
    public void testSpanStartedUnderMarkedCallerIsSecured() {
        final String traceId = "trace-id-secured-sibling";
        tracker.startSpan(span(traceId, "chat", null, false));
        tracker.startSpan(span(traceId, "app", "chat", false));
        tracker.startSpan(span(traceId, "model", "app", true));
        ProxyContext sibling = span(traceId, "model-2", "app", false);
        // the caller of the caller has seen the secured answer as well
        ProxyContext uncle = span(traceId, "model-3", "chat", false);
        tracker.startSpan(sibling);
        tracker.startSpan(uncle);

        verify(sibling).markCallerSecuredBelow();
        verify(uncle).markCallerSecuredBelow();
        assertTrue(tracker.getUsageStats(traceId, "model-2").result().securedBelow());
        assertTrue(tracker.getUsageStats(traceId, "model-3").result().securedBelow());
    }

    @Test
    public void testReadSecuredBelowSetsTheMark() {
        final String traceId = "trace-id-read-secured";
        tracker.startSpan(span(traceId, "app", null, false));
        tracker.startSpan(span(traceId, "model", "app", true));
        ProxyContext app = reader(traceId, "app");
        when(app.getProxyApiKeyData()).thenReturn(new ApiKeyData());

        assertTrue(tracker.readSecuredBelow(app).succeeded());
        verify(app).addSecuredBelow(true);
    }

    @Test
    public void testReadSecuredBelowSkipsPassWithoutPerRequestKey() {
        final String traceId = "trace-id-read-no-key";
        tracker.startSpan(span(traceId, "app", null, false));
        tracker.startSpan(span(traceId, "model", "app", true));
        ProxyContext app = mock(ProxyContext.class);

        assertTrue(tracker.readSecuredBelow(app).succeeded());
        verify(app, never()).addSecuredBelow(anyBoolean());
    }

    // a pass that reads the record before it writes its row
    private static ProxyContext reader(String traceId, String spanId) {
        ProxyContext context = mock(ProxyContext.class);
        when(context.getTraceId()).thenReturn(traceId);
        when(context.getSpanId()).thenReturn(spanId);
        return context;
    }

    @Test
    public void testSpanWithoutSecuredDescendantIsNotMarked() {
        final String traceId = "trace-id-not-secured";
        tracker.startSpan(span(traceId, "chat", null, false));
        tracker.startSpan(span(traceId, "model", "chat", false));

        assertFalse(tracker.getUsageStats(traceId, "chat").result().securedBelow());
        assertFalse(tracker.getUsageStats(traceId, "model").result().securedBelow());
    }

    @Test
    public void testSecuredMarkStopsAtSpanThatIsItsOwnAncestor() {
        final String traceId = "trace-id-secured-cycle";
        tracker.startSpan(span(traceId, "a", "b", false));
        tracker.startSpan(span(traceId, "b", "a", false));

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> tracker.startSpan(span(traceId, "c", "a", true)));

        assertTrue(tracker.getUsageStats(traceId, "a").result().securedBelow());
        assertTrue(tracker.getUsageStats(traceId, "b").result().securedBelow());
        assertTrue(tracker.getUsageStats(traceId, "c").result().securedBelow());
    }

    private static ProxyContext span(String traceId, String spanId, String parentSpanId, boolean analyticsSecured) {
        ProxyContext context = mock(ProxyContext.class);
        when(context.getTraceId()).thenReturn(traceId);
        when(context.getSpanId()).thenReturn(spanId);
        when(context.getParentSpanId()).thenReturn(parentSpanId);
        when(context.isAnalyticsSecured()).thenReturn(analyticsSecured);
        return context;
    }

    @Test
    public void testPureReadNeverReportsAggregatedCosts() {
        final String traceId = "trace-id-read-only";
        Application router = new Application();
        router.setName("router-app");
        ProxyContext routerCtx = mock(ProxyContext.class);
        when(routerCtx.getSpanId()).thenReturn("router");
        when(routerCtx.getTraceId()).thenReturn(traceId);
        when(routerCtx.getDeployment()).thenReturn(router);
        tracker.startSpan(routerCtx);

        // nothing was ever known outside an update() call, even though the span belongs to an
        // Application that could in principle have aggregated cost
        TokenStatsTracker.UsageStats stats = tracker.getUsageStats(routerCtx).result();
        assertEquals(List.of(), stats.aggregatedCosts());
    }

    @Test
    public void testTraceRecordLifecycle() {
        final String traceId = "trace-id-lifecycle";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        when(root.isOriginalRequest()).thenReturn(true);
        tracker.startSpan(root);

        RBucket<String> record = getRecord(traceId);
        assertTtl(record, TTL);

        // each write refreshes the TTL
        record.expire(Duration.ofMinutes(1));
        ProxyContext model = mock(ProxyContext.class);
        when(model.getSpanId()).thenReturn("model");
        when(model.getTraceId()).thenReturn(traceId);
        when(model.getParentSpanId()).thenReturn("root");
        tracker.startSpan(model);
        assertTtl(record, TTL);

        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(100);
        usage.setAggCost(new BigDecimal("1.0"));
        tracker.updateDeploymentStats(traceId, "model", "gpt-4", usage);
        assertEquals(new BigDecimal("1.0"), tracker.getTokenStats(root).result().getAggCost());

        tracker.endSpan(root);
        assertFalse(record.isExists());

        // a late update does not bring the record back
        assertEquals(TokenStatsTracker.UsageStats.EMPTY, tracker.updateDeploymentStats(traceId, "model", "gpt-4", usage).result());
        assertFalse(record.isExists());
    }

    @Test
    public void testBackgroundRootGetsBackgroundTtl() {
        final String traceId = "trace-id-background";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        when(root.isBackgroundJob()).thenReturn(true);
        when(root.isOriginalRequest()).thenReturn(true);
        tracker.startSpan(root);

        RBucket<String> record = getRecord(traceId);
        assertTtl(record, BACKGROUND_TTL);

        // a child's writes keep the background TTL
        ProxyContext model = mock(ProxyContext.class);
        when(model.getSpanId()).thenReturn("model");
        when(model.getTraceId()).thenReturn(traceId);
        when(model.getParentSpanId()).thenReturn("root");
        tracker.startSpan(model);
        TokenUsage usage = new TokenUsage();
        usage.setAggCost(new BigDecimal("1.0"));
        tracker.updateDeploymentStats(traceId, "model", "gpt-4", usage);
        assertTtl(record, BACKGROUND_TTL);

        // the poller ends the root span of a background job by trace and span id
        tracker.endSpan(traceId, "root");
        assertFalse(record.isExists());
    }

    @Test
    public void testEndSpanOfOneRootKeepsTheOtherRootOfTheSameTrace() {
        // a client retries with the same traceparent, so two roots share one record
        final String traceId = "trace-id-two-roots";
        ProxyContext firstRoot = mock(ProxyContext.class);
        when(firstRoot.getSpanId()).thenReturn("root-1");
        when(firstRoot.getTraceId()).thenReturn(traceId);
        tracker.startSpan(firstRoot);
        ProxyContext firstModel = mock(ProxyContext.class);
        when(firstModel.getSpanId()).thenReturn("model-1");
        when(firstModel.getTraceId()).thenReturn(traceId);
        when(firstModel.getParentSpanId()).thenReturn("root-1");
        tracker.startSpan(firstModel);
        ProxyContext secondRoot = mock(ProxyContext.class);
        when(secondRoot.getSpanId()).thenReturn("root-2");
        when(secondRoot.getTraceId()).thenReturn(traceId);
        tracker.startSpan(secondRoot);
        RBucket<String> record = getRecord(traceId);

        tracker.endSpan(traceId, "root-2");

        assertTrue(record.isExists());
        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(100);
        usage.setAggCost(new BigDecimal("1.0"));
        tracker.updateDeploymentStats(traceId, "model-1", "gpt-4", usage);
        assertEquals(new BigDecimal("1.0"), tracker.getTokenStats(firstRoot).result().getAggCost());

        tracker.endSpan(traceId, "root-1");
        assertFalse(record.isExists());
    }

    @Test
    public void testChildBackgroundJobKeepsTraceTtl() {
        final String traceId = "trace-id-child-background";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);
        assertTtl(getRecord(traceId), TTL);

        // an app starts a background job with its per-request key
        ProxyContext job = mock(ProxyContext.class);
        when(job.getSpanId()).thenReturn("job");
        when(job.getTraceId()).thenReturn(traceId);
        when(job.getParentSpanId()).thenReturn("root");
        when(job.isBackgroundJob()).thenReturn(true);
        tracker.startSpan(job);
        // the root's endSpan deletes the record, so a longer TTL would only keep orphans longer
        assertTtl(getRecord(traceId), TTL);
    }

    @Test
    public void testChildWithoutRootCreatesRecord() {
        // e.g. the root already ended, or it is a feature endpoint that never starts a span
        final String traceId = "trace-id-orphan";
        ProxyContext model = mock(ProxyContext.class);
        when(model.getSpanId()).thenReturn("model");
        when(model.getTraceId()).thenReturn(traceId);
        when(model.getParentSpanId()).thenReturn("root");
        tracker.startSpan(model);

        assertTtl(getRecord(traceId), TTL);
    }

    @Test
    public void testRootMergesIntoExistingRecord() {
        // e.g. a child reached core before its root's startSpan
        final String traceId = "trace-id-shared";
        ProxyContext model = mock(ProxyContext.class);
        when(model.getSpanId()).thenReturn("model");
        when(model.getTraceId()).thenReturn(traceId);
        when(model.getParentSpanId()).thenReturn("root");
        tracker.startSpan(model);

        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);

        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(100);
        usage.setAggCost(new BigDecimal("1.0"));
        tracker.updateDeploymentStats(traceId, "model", "gpt-4", usage);
        assertEquals(new BigDecimal("1.0"), tracker.getTokenStats(root).result().getAggCost());
    }

    @Test
    public void testUpdateOfUnknownSpanLeavesRecordUnchanged() {
        final String traceId = "trace-id-unknown-span";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);
        String json = getRecord(traceId).get();

        TokenUsage usage = new TokenUsage();
        usage.setAggCost(new BigDecimal("1.0"));
        assertEquals(TokenStatsTracker.UsageStats.EMPTY, tracker.updateDeploymentStats(traceId, "unknown", "gpt-4", usage).result());
        assertEquals(json, getRecord(traceId).get());
    }

    @Test
    public void testEndSpanWaitsForConcurrentUpdate() throws Exception {
        final String traceId = "trace-id-lock";
        ProxyContext root = mock(ProxyContext.class);
        when(root.getSpanId()).thenReturn("root");
        when(root.getTraceId()).thenReturn(traceId);
        tracker.startSpan(root);
        RBucket<String> record = getRecord(traceId);

        CompletableFuture<Void> end;
        // the test holds the lock an update would hold
        try (var ignore = lockService.lock(record.getName())) {
            end = CompletableFuture.runAsync(() -> tracker.endSpan(traceId, "root"));
            assertThrows(TimeoutException.class, () -> end.get(200, TimeUnit.MILLISECONDS));
            assertTrue(record.isExists());
        }
        end.get(10, TimeUnit.SECONDS);
        assertFalse(record.isExists());
    }

    private static RBucket<String> getRecord(String traceId) {
        return redissonClient.getBucket(TokenStatsTracker.KEY_PREFIX + PREFIX + "/" + traceId, StringCodec.INSTANCE);
    }

    private static void assertTtl(RBucket<String> record, Duration ttl) {
        long remaining = record.remainTimeToLive();
        assertTrue(remaining > ttl.toMillis() - 60_000 && remaining <= ttl.toMillis(), "TTL " + remaining);
    }
}
