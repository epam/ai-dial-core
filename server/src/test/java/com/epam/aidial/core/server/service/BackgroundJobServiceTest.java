package com.epam.aidial.core.server.service;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.PricingRate;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.Upstream;
import com.epam.aidial.core.credentials.encryption.CredentialEncryptionService;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.ConfigStore;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.ResponseMapping;
import com.epam.aidial.core.server.data.RouterDecision;
import com.epam.aidial.core.server.limiter.RateLimiter;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.security.ApiKeyStore;
import com.epam.aidial.core.server.token.TokenStatsTracker;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.token.UsagePerModel;
import com.epam.aidial.core.server.tracing.BackgroundOperationTracer;
import com.epam.aidial.core.server.upstream.UpstreamRoute;
import com.epam.aidial.core.server.util.DeploymentEndpointUtil;
import com.epam.aidial.core.server.util.ModelCostCalculator;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.junit5.VertxExtension;
import io.vertx.junit5.VertxTestContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.Redisson;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.ConfigSupport;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, VertxExtension.class})
class BackgroundJobServiceTest {

    private static final long TEST_POLL_INTERVAL_MS = 20;
    private static final long TEST_LEASE_TIMEOUT_MS = 100;
    private static final String PREFIX = "testprefix";
    private static final String JOB_ID = "dial_test-model_abc123";
    private static final String DEPLOYMENT_NAME = "test-model";
    private static final String UPSTREAM_KEY = "upstream-key";
    private static final String UPSTREAM_RESPONSE_ID = "upstream-resp-id";

    private static RedisServer redisServer;
    private static RedissonClient redissonClient;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private ProxyContext proxyContext;

    @Mock
    private ConfigStore configStore;

    @Mock
    private RateLimiter rateLimiter;

    @Mock
    private TokenStatsTracker tokenStatsTracker;

    @Mock
    private ApiKeyStore apiKeyStore;

    @Mock
    private ResponseMappingService responseMappingService;

    @Mock
    private LogStore logStore;

    @Mock
    private CredentialEncryptionService encryptionService;

    @Mock
    private HttpClient httpClient;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private HttpClientRequest httpRequest;

    @Mock
    private HttpClientResponse httpResponse;

    private ResourceService resourceService;
    private Map<String, String> resourceStore;
    private BackgroundJobService service;
    private BackgroundJobService poller;

    @BeforeAll
    static void startRedis() throws IOException {
        redisServer = RedisServer.newRedisServer()
                .port(16370)
                .bind("127.0.0.1")
                .setting("maxmemory 16M")
                .setting("maxmemory-policy volatile-lfu")
                .build();
        redisServer.start();
        ConfigSupport configSupport = new ConfigSupport();
        org.redisson.config.Config redisClientConfig = configSupport.fromYAML(
                "{\"singleServerConfig\":{\"address\":\"redis://localhost:16370\"}}",
                org.redisson.config.Config.class);
        redissonClient = Redisson.create(redisClientConfig);
    }

    @AfterAll
    static void stopRedis() throws IOException {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (redisServer != null) {
            redisServer.stop();
        }
    }

    @BeforeEach
    void setUp(Vertx vertx) {
        redissonClient.getKeys().flushall();
        resourceStore = new ConcurrentHashMap<>();
        resourceService = buildResourceServiceMock();

        lenient().when(encryptionService.encrypt(any(), any(), any())).thenAnswer(inv -> inv.getArgument(1));
        lenient().when(encryptionService.decrypt(any(), any(), any())).thenAnswer(inv -> inv.getArgument(1));

        BackgroundJobService.Settings settings = buildTestSettings(10);
        AsyncTaskExecutor taskExecutor = new AsyncTaskExecutor(vertx,
                new JsonObject().put("useVirtualThreads", false));
        BackgroundOperationTracer backgroundTracer = mock(BackgroundOperationTracer.class);
        lenient().when(backgroundTracer.traceFuture(any())).thenAnswer(inv -> {
            Supplier<Future<?>> supplier = inv.getArgument(0);
            return supplier.get();
        });
        service = spy(new BackgroundJobService(vertx, redissonClient, PREFIX,
                responseMappingService, resourceService, taskExecutor,
                configStore, apiKeyStore, rateLimiter, tokenStatsTracker,
                httpClient, logStore, encryptionService, settings, backgroundTracer));
        service.init();

        lenient().when(proxyContext.getProxyApiKeyData().getPerRequestKey()).thenReturn("test-per-request-key");
        lenient().when(proxyContext.getRequest().version()).thenReturn(HttpVersion.HTTP_1_1);
        lenient().when(proxyContext.getRequest().method()).thenReturn(HttpMethod.POST);
        // a deep stub would answer a mock decision: these jobs are not decided
        lenient().when(proxyContext.getDecision()).thenReturn(null);
        lenient().when(proxyContext.getRequest().uri()).thenReturn("/v1/responses");
        lenient().when(proxyContext.getRequestBody()).thenReturn(Buffer.buffer("{}"));
        // a real claims node: the deep-stub default is an ObjectNode mock, which serializes the record into broken JSON
        lenient().when(proxyContext.getUserClaims())
                .thenReturn(ProxyUtil.MAPPER.createObjectNode().put("email", "jane.doe@example.com"));
        lenient().when(responseMappingService.getMapping(anyString())).thenReturn(buildMapping());

        poller = new BackgroundJobService(null, null, null,
                null, null, null,
                configStore, null, null, null,
                httpClient, null, encryptionService, new BackgroundJobService.Settings(), backgroundTracer);
        poller.setLocalBaseUrl("http://localhost");
    }

    @Test
    void isJobActiveReturnsTrueWhenRecordExists(VertxTestContext ctx) throws Throwable {
        service.saveJob(JOB_ID, proxyContext)
                .map(ignored -> service.isJobActive(JOB_ID))
                .onSuccess(active -> ctx.verify(() -> {
                    assertTrue(active);
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void isJobActiveReturnsFalseWhenNoRecord() {
        assertFalse(service.isJobActive(JOB_ID));
    }

    @Test
    void deleteJobDeletesRecord(VertxTestContext ctx) throws Throwable {
        service.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> service.deleteJob(JOB_ID))
                .onSuccess(deleted -> ctx.verify(() -> {
                    assertTrue(deleted, "finishStreamingJob should return true when record existed");
                    assertFalse(service.isJobActive(JOB_ID), "job should no longer be active after cancellation");
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void deleteJobReturnsFalseWhenRecordAlreadyGone(VertxTestContext ctx) throws Throwable {
        service.deleteJob(JOB_ID)
                .onSuccess(deleted -> ctx.verify(() -> {
                    assertFalse(deleted);
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void saveJobStartsPollingAndCompletesJob(VertxTestContext ctx) throws Throwable {
        doReturn(Future.succeededFuture(new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), new TokenUsage(), ProxyUtil.MAPPER.createObjectNode())))
                .when(service).poll(any(), any());
        Config config = mock(Config.class);
        when(configStore.get()).thenReturn(config);
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        service.saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(apiKeyStore).invalidatePerRequestApiKey(any());
        verify(logStore, timeout(1000)).save(any());
    }

    @Test
    void pollingContinuesUntilTerminalResult(VertxTestContext ctx) throws Throwable {
        doReturn(Future.succeededFuture(null))
                .doReturn(Future.succeededFuture(null))
                .doReturn(Future.succeededFuture(new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), new TokenUsage(), ProxyUtil.MAPPER.createObjectNode())))
                .when(service).poll(any(), any());
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        service.saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(service, times(3)).poll(any(), any());
    }

    @Test
    void pollingAbandonedAfterMaxSequentialFailures(Vertx vertx, VertxTestContext ctx) throws Throwable {
        var bundle = buildServiceBundle(vertx, 3);
        doAnswer(inv -> Future.failedFuture("upstream error")).when(bundle.service()).poll(any(), any());
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        bundle.service().init();
        bundle.service().saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(bundle.service(), times(3)).poll(any(), any());
    }

    @Test
    void failureCounterResetsOnNonTerminalPoll(Vertx vertx, VertxTestContext ctx) throws Throwable {
        var bundle = buildServiceBundle(vertx, 3);
        // Without the reset: after fail, fail, non-terminal, fail, fail the counter would hit 3 and give up.
        // With the reset: counter goes 1, 2, reset-to-0, 1, 2, then terminal completes normally.
        doReturn(Future.failedFuture("upstream error"))
                .doReturn(Future.failedFuture("upstream error"))
                .doReturn(Future.succeededFuture(null))
                .doReturn(Future.failedFuture("upstream error"))
                .doReturn(Future.failedFuture("upstream error"))
                .doReturn(Future.succeededFuture(new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), new TokenUsage(), ProxyUtil.MAPPER.createObjectNode())))
                .when(bundle.service()).poll(any(), any());
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        bundle.service().init();
        bundle.service().saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(bundle.service(), times(6)).poll(any(), any());
    }

    @Test
    void tryCompleteFinalizesJobWhenTerminalResult(VertxTestContext ctx) throws Throwable {
        ResponseMapping mapping = buildMapping();
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        service.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> service.tryComplete(
                        JOB_ID, mapping, new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), new TokenUsage(), ProxyUtil.MAPPER.createObjectNode())))
                .onFailure(ctx::failNow);

        await(ctx);
        verify(apiKeyStore).invalidatePerRequestApiKey(any());
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void terminalTreeIsSharedWithoutExtraBlobOperations(boolean hasWrites, boolean hasPricing, Vertx vertx, VertxTestContext ctx)
            throws Throwable {
        BackgroundJobService.Settings settings = buildTestSettings(10);
        settings.setInitialPollIntervalMs(60000);
        AsyncTaskExecutor executor = new AsyncTaskExecutor(vertx, new JsonObject().put("useVirtualThreads", false));
        RedissonClient measuredRedis = spy(redissonClient);
        RScoredSortedSet<String> schedule = spy(redissonClient.getScoredSortedSet(
                "background_job_schedule:{background_jobs:testprefix}:queue", StringCodec.INSTANCE));
        doReturn(schedule).when(measuredRedis).getScoredSortedSet(anyString(), eq(StringCodec.INSTANCE));
        BackgroundJobService measured = new BackgroundJobService(vertx, measuredRedis, PREFIX, responseMappingService,
                resourceService, executor, configStore, apiKeyStore, rateLimiter, tokenStatsTracker, httpClient, logStore,
                encryptionService, settings, mock(BackgroundOperationTracer.class));
        measured.init();
        Model model = new Model();
        if (hasPricing) {
            Pricing pricing = new Pricing();
            pricing.setUnit("token");
            pricing.setPrompt(PricingRate.flat("1"));
            model.setPricing(pricing);
        }
        Config config = mock(Config.class);
        when(configStore.get()).thenReturn(config);
        when(config.selectDeployment(DEPLOYMENT_NAME)).thenReturn(model);
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any())).thenReturn(Future.succeededFuture(true));
        AtomicReference<BigDecimal> calculated = new AtomicReference<>();
        when(rateLimiter.increase(any(), any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            ModelCostCalculator.CallCost callCost = ModelCostCalculator.calculate(invocation.getArgument(0), invocation.getArgument(2),
                    invocation.getArgument(3), invocation.getArgument(4), invocation.getArgument(5), invocation.getArgument(6));
            calculated.set(callCost == null ? null : callCost.cost());
            return Future.succeededFuture();
        });
        String body = "{\"status\":\"completed\",\"usage\":{\"input_tokens\":2,\"total_tokens\":2,"
                + "\"input_tokens_details\":{\"cache_write_tokens\":" + (hasWrites ? 1 : 0)
                + ",\"cache_write_tokens_details\":{\"ttl_30m_tokens\":1}}}}";
        Buffer measuredBody = spy(Buffer.buffer(body));
        ResponsesApiClient.TerminalResult result = ResponsesApiClient.parseTerminalBody(measuredBody);

        measured.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> measured.tryComplete(JOB_ID, buildMapping(), result))
                .onSuccess(ignored -> ctx.completeNow())
                .onFailure(ctx::failNow);
        await(ctx);

        verify(rateLimiter, times(1)).increase(eq(model), any(), same(result.usage()), any(), any(),
                eq(InterfaceType.OPENAI_RESPONSES), same(result.usageRoot()));
        verify(measuredBody, times(1)).getBytes();
        if (hasPricing) {
            assertEquals(0, new BigDecimal("2").compareTo(calculated.get()));
        } else {
            assertNull(calculated.get());
        }
        verify(resourceService, times(1)).putResource(any(ResourceDescriptor.class), anyString(), any(EtagHeader.class));
        verify(resourceService, times(1)).getResource(any(ResourceDescriptor.class));
        verify(resourceService, times(1)).deleteResource(any(ResourceDescriptor.class), any(EtagHeader.class));
        verify(schedule, times(1)).addIfAbsentAsync(anyDouble(), eq(JOB_ID));
        verify(schedule, times(1)).removeAsync(JOB_ID);
        verify(measuredRedis, times(1)).getMap(anyString(), eq(StringCodec.INSTANCE));
    }

    /**
     * Mirrors {@code BaseDeploymentPostController}'s ancestor write for the synchronous request path:
     * every {@link TokenStatsTracker.AggregatedCost} the trace update returns gets its own
     * {@code recordAggregatedCost} write, using the response mapping's initiator bucket since there is
     * no live {@code ProxyContext} on this polled/background path.
     */
    @Test
    void tryCompleteRecordsAggregatedCostPerAncestor(VertxTestContext ctx) throws Throwable {
        ResponseMapping mapping = buildMapping();
        when(configStore.get()).thenReturn(mock(Config.class));

        ApiKeyData decryptedKeyData = new ApiKeyData();
        decryptedKeyData.setTraceId("trace-id");
        decryptedKeyData.setSpanId("span-id");
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.succeededFuture(decryptedKeyData));

        List<TokenStatsTracker.AggregatedCost> aggregatedCosts = List.of(
                new TokenStatsTracker.AggregatedCost("inner-app", new BigDecimal("0.40")),
                new TokenStatsTracker.AggregatedCost("router-app", new BigDecimal("0.40")));
        // the mocked context is not an original request, so the job is a child's and its root may have ended
        when(tokenStatsTracker.updateDeploymentStats(eq("trace-id"), eq("span-id"), eq(DEPLOYMENT_NAME), any(), eq(true)))
                .thenReturn(Future.succeededFuture(new TokenStatsTracker.UsageStats(new TokenUsage(), List.of(), aggregatedCosts)));
        when(rateLimiter.recordAggregatedCost(any(), any(), any())).thenReturn(Future.succeededFuture());
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        TokenUsage usage = new TokenUsage();
        usage.setTotalTokens(30);

        service.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> service.tryComplete(
                        JOB_ID, mapping, new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), usage, ProxyUtil.MAPPER.createObjectNode())))
                .onFailure(ctx::failNow);

        await(ctx);
        verify(rateLimiter).recordAggregatedCost(eq("inner-app"), eq(mapping.getInitiatorBucket()), eq(new BigDecimal("0.40")));
        verify(rateLimiter).recordAggregatedCost(eq("router-app"), eq(mapping.getInitiatorBucket()), eq(new BigDecimal("0.40")));
    }

    @Test
    void decidedJobWithoutUsageLeavesTheSpanRollUpToTheRouterRow(VertxTestContext ctx) throws Throwable {
        Router router = new Router();
        router.setName("r1");
        RouterDecision decision = new RouterDecision(router, InterfaceType.OPENAI_RESPONSES, List.of(DEPLOYMENT_NAME), 1);
        decision.setHop(new RouterDecision.Hop("hop-span", null, null, List.of("r1")));
        when(proxyContext.getDecision()).thenReturn(decision);
        when(configStore.get()).thenReturn(mock(Config.class));
        ApiKeyData key = new ApiKeyData();
        key.setTraceId("trace-id");
        key.setSpanId("span-id");
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.succeededFuture(key));
        List<UsagePerModel> rollUp = List.of(new UsagePerModel(0, "gpt-4", new TokenUsage()));
        when(tokenStatsTracker.getUsageStats("trace-id", "span-id"))
                .thenReturn(Future.succeededFuture(new TokenStatsTracker.UsageStats(new TokenUsage(), rollUp, List.of())));
        when(apiKeyStore.invalidatePerRequestApiKey(any())).thenReturn(Future.succeededFuture(true));
        List<AnalyticsLogContext> rows = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
            rows.add(inv.getArgument(0));
            if (rows.size() == 2) {
                ctx.completeNow();
            }
            return null;
        }).when(logStore).save(any());

        service.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> service.tryComplete(
                        JOB_ID, buildMapping(), new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), null, ProxyUtil.MAPPER.createObjectNode())))
                .onFailure(ctx::failNow);

        await(ctx);
        AnalyticsLogContext serving = rows.stream().filter(row -> !"r1".equals(row.getDeploymentName())).findFirst().orElseThrow();
        AnalyticsLogContext routerRow = rows.stream().filter(row -> "r1".equals(row.getDeploymentName())).findFirst().orElseThrow();
        assertTrue(serving.getUsagePerModel().isEmpty(), "the job reported no usage of its own");
        assertEquals(rollUp, routerRow.getUsagePerModel());
    }

    @Test
    void jobRowHasTheUpstreamId(VertxTestContext ctx) throws Throwable {
        Upstream upstream = new Upstream();
        upstream.setId("a");
        Model model = new Model();
        model.setName(DEPLOYMENT_NAME);
        model.setUpstreams(List.of(upstream));
        servedBy(model, upstream);
        Router router = new Router();
        router.setName("r1");
        RouterDecision decision = new RouterDecision(router, InterfaceType.OPENAI_RESPONSES, List.of(DEPLOYMENT_NAME), 1);
        decision.setHop(new RouterDecision.Hop("hop-span", null, null, List.of("r1")));
        when(proxyContext.getDecision()).thenReturn(decision);

        List<AnalyticsLogContext> rows = completeJob(ctx, 2);

        AnalyticsLogContext serving = rows.stream().filter(row -> !"r1".equals(row.getDeploymentName())).findFirst().orElseThrow();
        AnalyticsLogContext routerRow = rows.stream().filter(row -> "r1".equals(row.getDeploymentName())).findFirst().orElseThrow();
        assertEquals("a", serving.getUpstreamId());
        assertNull(routerRow.getUpstreamId());
    }

    @Test
    void jobRowWithoutUpstreamsHasNoUpstreamId(VertxTestContext ctx) throws Throwable {
        // the synthetic upstream Core builds for a deployment without upstreams has its endpoint as its id
        Upstream synthetic = new Upstream();
        synthetic.setEndpoint("http://m/v1/responses");
        synthetic.setId("http://m/v1/responses");
        Model model = new Model();
        model.setName(DEPLOYMENT_NAME);
        model.setEndpoint("http://m/v1/responses");
        servedBy(model, synthetic);

        AnalyticsLogContext row = completeJob(ctx, 1).getFirst();

        assertEquals("http://m/v1/responses", row.getUpstreamEndpoint());
        assertNull(row.getUpstreamId());
    }

    private void servedBy(Model model, Upstream upstream) {
        UpstreamRoute route = mock(UpstreamRoute.class);
        when(route.get()).thenReturn(upstream);
        when(proxyContext.getUpstreamRoute()).thenReturn(route);
        when(proxyContext.getDeployment()).thenReturn(model);
    }

    /**
     * Saves the job from {@link #proxyContext}, completes it and returns the rows it wrote, once there are
     * {@code rowCount}.
     */
    private List<AnalyticsLogContext> completeJob(VertxTestContext ctx, int rowCount) throws Throwable {
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any())).thenReturn(Future.succeededFuture(true));
        List<AnalyticsLogContext> rows = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
            rows.add(inv.getArgument(0));
            if (rows.size() == rowCount) {
                ctx.completeNow();
            }
            return null;
        }).when(logStore).save(any());

        service.saveJob(JOB_ID, proxyContext)
                .compose(ignored -> service.tryComplete(
                        JOB_ID, buildMapping(), new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), null, ProxyUtil.MAPPER.createObjectNode())))
                .onFailure(ctx::failNow);

        await(ctx);
        return rows;
    }

    @Test
    void tryCompleteIsNoOpWhenNoRecord(VertxTestContext ctx) throws Throwable {
        ResponseMapping mapping = buildMapping();

        service.tryComplete(JOB_ID, mapping, new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), null, ProxyUtil.MAPPER.createObjectNode()))
                .onSuccess(ignored -> ctx.completeNow())
                .onFailure(ctx::failNow);

        await(ctx);
        verify(apiKeyStore, never()).invalidatePerRequestApiKey(any());
    }

    @Test
    void pollReturnsResultForTerminalStatus(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("{\"status\":\"completed\",\"usage\":{}}");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(result -> ctx.verify(() -> {
                    assertNotNull(result);
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void pollAppliesConfiguredTimeoutToRequest(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("{\"status\":\"completed\",\"usage\":{}}");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(result -> ctx.verify(() -> {
                    verify(httpClient).request(org.mockito.ArgumentMatchers.<RequestOptions>argThat(
                            options -> options.getTimeout() == TimeUnit.MINUTES.toMillis(5)));
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void pollReturnsNullForNonTerminalStatus(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("{\"status\":\"in_progress\"}");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(result -> ctx.verify(() -> {
                    assertNull(result);
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void pollReturnsNullForQueuedStatus(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("{\"status\":\"queued\"}");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(result -> ctx.verify(() -> {
                    assertNull(result);
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void pollFailsWhenUpstreamReturnsNonOkStatus(VertxTestContext ctx) throws Throwable {
        when(httpClient.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(httpRequest));
        when(httpRequest.putHeader(anyString(), anyString())).thenReturn(httpRequest);
        when(httpRequest.send()).thenReturn(Future.succeededFuture(httpResponse));
        when(httpResponse.statusCode()).thenReturn(500);

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(ignored -> ctx.failNow(new AssertionError("Expected failure but got success")))
                .onFailure(error -> ctx.verify(() -> {
                    assertTrue(error.getMessage().contains("500"));
                    ctx.completeNow();
                }));
        await(ctx);
    }

    @Test
    void pollFailsWhenResponseBodyIsNotJson(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("not valid json {{{");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(ignored -> ctx.failNow(new AssertionError("Expected failure but got success")))
                .onFailure(error -> ctx.completeNow());
        await(ctx);
    }

    @Test
    void pollFailsWhenResponseBodyIsJsonArray(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("[1, 2, 3]");

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(ignored -> ctx.failNow(new AssertionError("Expected failure but got success")))
                .onFailure(error -> ctx.verify(() -> {
                    assertTrue(error.getMessage().contains("not a JSON object"));
                    ctx.completeNow();
                }));
        await(ctx);
    }

    @Test
    void pollSendsGetToLocalResponseItemEndpointWithApiKeyHeader(VertxTestContext ctx) throws Throwable {
        setupHttpMocks("{\"status\":\"completed\",\"usage\":{}}");
        URI expected = URI.create(DeploymentEndpointUtil.resolveLocalResponseItemUri("http://localhost", JOB_ID));

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(result -> ctx.verify(() -> {
                    verify(httpClient).request(org.mockito.ArgumentMatchers.argThat(options ->
                            options.getMethod() == HttpMethod.GET
                                    && expected.getHost().equals(options.getHost())
                                    && expected.getRawPath().equals(options.getURI())));
                    verify(httpRequest).putHeader(Proxy.HEADER_API_KEY, "test-per-request-key");
                    ctx.completeNow();
                }))
                .onFailure(ctx::failNow);
        await(ctx);
    }

    @Test
    void pollFailsWithoutStatusExceptionOnConnectionError(VertxTestContext ctx) throws Throwable {
        when(httpClient.request(any(RequestOptions.class)))
                .thenReturn(Future.failedFuture(new ConnectException("Connection refused")));

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(ignored -> ctx.failNow(new AssertionError("Expected failure but got success")))
                .onFailure(error -> ctx.verify(() -> {
                    assertFalse(error instanceof PollStatusException);
                    ctx.completeNow();
                }));
        await(ctx);
    }

    @Test
    void pollFailsWithoutStatusExceptionOnRequestTimeout(VertxTestContext ctx) throws Throwable {
        when(httpClient.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(httpRequest));
        when(httpRequest.putHeader(anyString(), anyString())).thenReturn(httpRequest);
        when(httpRequest.send()).thenReturn(Future.failedFuture(new TimeoutException("The timeout has been reached")));

        poller.poll(JOB_ID, "test-per-request-key")
                .onSuccess(ignored -> ctx.failNow(new AssertionError("Expected failure but got success")))
                .onFailure(error -> ctx.verify(() -> {
                    assertFalse(error instanceof PollStatusException);
                    ctx.completeNow();
                }));
        await(ctx);
    }

    @Test
    void pollGivesUpAndFinalizesJobOnGiveUpStatusCode(VertxTestContext ctx) throws Throwable {
        service.setLocalBaseUrl("http://localhost");
        when(httpClient.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(httpRequest));
        when(httpRequest.putHeader(anyString(), anyString())).thenReturn(httpRequest);
        when(httpRequest.send()).thenReturn(Future.succeededFuture(httpResponse));
        when(httpResponse.statusCode()).thenReturn(404);
        when(configStore.get()).thenReturn(mock(Config.class));
        when(apiKeyStore.getApiKeyData(anyString(), any())).thenReturn(Future.failedFuture("not found"));
        when(apiKeyStore.invalidatePerRequestApiKey(any()))
                .thenAnswer(inv -> {
                    ctx.completeNow();
                    return Future.succeededFuture(true);
                });

        service.saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(service, times(1)).poll(any(), any());
        verify(logStore, timeout(1000)).save(any());
        assertTrue(resourceStore.isEmpty(), "job record should be deleted after giving up");
    }

    @Test
    void pollSkipsProcessingWhenRecordDeletedConcurrently(VertxTestContext ctx) throws Throwable {
        doAnswer(inv -> {
            // another handler (e.g. tryComplete) wins the race and removes the record first
            resourceStore.clear();
            ctx.completeNow();
            return Future.succeededFuture(new ResponsesApiClient.TerminalResult(Buffer.buffer("{}"), new TokenUsage(), ProxyUtil.MAPPER.createObjectNode()));
        }).when(service).poll(any(), any());

        service.saveJob(JOB_ID, proxyContext).onFailure(ctx::failNow);

        await(ctx);
        verify(apiKeyStore, after(300).never()).invalidatePerRequestApiKey(any());
        verify(logStore, never()).save(any());
    }

    private void setupHttpMocks(String responseJson) {
        when(httpClient.request(any(RequestOptions.class))).thenReturn(Future.succeededFuture(httpRequest));
        when(httpRequest.putHeader(anyString(), anyString())).thenReturn(httpRequest);
        when(httpRequest.send()).thenReturn(Future.succeededFuture(httpResponse));
        when(httpResponse.statusCode()).thenReturn(200);
        when(httpResponse.body()).thenReturn(Future.succeededFuture(Buffer.buffer(responseJson)));
    }

    private ResourceService buildResourceServiceMock() {
        ResourceService mock = mock(ResourceService.class);
        lenient().when(mock.putResource(any(ResourceDescriptor.class), anyString(), any(EtagHeader.class)))
                .thenAnswer(inv -> {
                    ResourceDescriptor desc = inv.getArgument(0);
                    resourceStore.put(desc.getAbsoluteFilePath(), inv.getArgument(1));
                    return null;
                });
        lenient().when(mock.getResource(any(ResourceDescriptor.class)))
                .thenAnswer(inv -> {
                    ResourceDescriptor desc = inv.getArgument(0);
                    return resourceStore.get(desc.getAbsoluteFilePath());
                });
        lenient().when(mock.deleteResource(any(ResourceDescriptor.class), any(EtagHeader.class)))
                .thenAnswer(inv -> {
                    ResourceDescriptor desc = inv.getArgument(0);
                    return resourceStore.remove(desc.getAbsoluteFilePath()) != null;
                });
        lenient().when(mock.hasResource(any(ResourceDescriptor.class)))
                .thenAnswer(inv -> {
                    ResourceDescriptor desc = inv.getArgument(0);
                    return resourceStore.containsKey(desc.getAbsoluteFilePath());
                });
        lenient().when(mock.getResourceMetadata(any(ResourceDescriptor.class)))
                .thenAnswer(inv -> {
                    ResourceDescriptor desc = inv.getArgument(0);
                    return resourceStore.containsKey(desc.getAbsoluteFilePath())
                            ? new ResourceItemMetadata() : null;
                });
        return mock;
    }

    private static ResponseMapping buildMapping() {
        return ResponseMapping.builder()
                .upstreamResponseId(UPSTREAM_RESPONSE_ID)
                .upstreamKey(UPSTREAM_KEY)
                .deploymentName(DEPLOYMENT_NAME)
                .initiatorBucket("Users/test-user/")
                .build();
    }

    private record ServiceBundle(BackgroundJobService service) {}

    private ServiceBundle buildServiceBundle(Vertx vertx, int maxFailures) {
        BackgroundJobService.Settings settings = buildTestSettings(maxFailures);
        AsyncTaskExecutor taskExecutor = new AsyncTaskExecutor(vertx,
                new JsonObject().put("useVirtualThreads", false));
        BackgroundOperationTracer backgroundTracer = mock(BackgroundOperationTracer.class);
        lenient().when(backgroundTracer.traceFuture(any())).thenAnswer(inv -> {
            Supplier<Future<?>> supplier = inv.getArgument(0);
            return supplier.get();
        });
        BackgroundJobService svc = spy(new BackgroundJobService(vertx, redissonClient, PREFIX,
                responseMappingService, resourceService, taskExecutor,
                configStore, apiKeyStore, rateLimiter, tokenStatsTracker,
                httpClient, logStore, encryptionService, settings, backgroundTracer));
        return new ServiceBundle(svc);
    }

    private static BackgroundJobService.Settings buildTestSettings(int maxFailures) {
        BackgroundJobService.Settings settings = new BackgroundJobService.Settings();
        settings.setInitialPollIntervalMs(TEST_POLL_INTERVAL_MS);
        settings.setSchedulerTickIntervalMs(TEST_POLL_INTERVAL_MS);
        settings.setMaxSequentialPollFailures(maxFailures);
        settings.setLeaseTimeoutMs(TEST_LEASE_TIMEOUT_MS);
        return settings;
    }

    private static void await(VertxTestContext ctx) throws Throwable {
        assertTrue(ctx.awaitCompletion(5, TimeUnit.SECONDS), "Test timed out");
        if (ctx.failed()) {
            throw ctx.causeOfFailure();
        }
    }
}
