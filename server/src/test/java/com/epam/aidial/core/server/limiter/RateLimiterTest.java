package com.epam.aidial.core.server.limiter;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.CostLimit;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.KeyBudget;
import com.epam.aidial.core.config.Limit;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.PricingRate;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.Role;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAmounts;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.config.policy.PolicyKind;
import com.epam.aidial.core.config.policy.PolicyObjectSet;
import com.epam.aidial.core.config.policy.PolicyQuantity;
import com.epam.aidial.core.config.policy.PolicySubjectRule;
import com.epam.aidial.core.server.FileUtil;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.ConfigStore;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.data.UserLimitStats;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.BucketBuilder;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.blobstore.Storage;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.service.TimerService;
import com.epam.aidial.core.storage.tracing.BlockingCallTracer;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.Redisson;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;
import org.redisson.config.ConfigSupport;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class RateLimiterTest {

    private static RedisServer redisServer;

    private static RedissonClient redissonClient;

    @Mock
    private AsyncTaskExecutor taskExecutor;

    @Mock
    private HttpServerRequest request;

    private BlobStorage blobStorage;

    private Path testDir;

    private ResourceService resourceService;

    private RateLimiter rateLimiter;

    @BeforeAll
    public static void beforeAll() throws IOException {
        redisServer = RedisServer.newRedisServer()
                .port(16370)
                .bind("127.0.0.1")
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

    /**
     * A real filesystem blob store rather than a mock: reading usage now starts by listing the caller's
     * limit records, and a mocked store lists nothing, so the discovery step would never be exercised.
     */
    @BeforeEach
    public void beforeEach() throws IOException {
        RKeys keys = redissonClient.getKeys();
        for (String key : keys.getKeys()) {
            keys.delete(key);
        }

        testDir = FileUtil.baseTestPath(RateLimiterTest.class);
        FileUtil.deleteDir(testDir);
        FileUtil.createDir(testDir.resolve("test"));
        // the path must be JSON-encoded, otherwise a Windows path breaks parsing on its backslashes
        String storageConfig = """
                {
                    "bucket": "test",
                    "provider": "filesystem",
                    "identity": "access-key",
                    "credential": "secret-key",
                    "prefix": "test-2",
                    "overrides": {
                      "jclouds.filesystem.basedir": %s
                    }
                  }
                """.formatted(ProxyUtil.MAPPER.writeValueAsString(testDir.toString()));
        blobStorage = new BlobStorage(ProxyUtil.MAPPER.readValue(storageConfig, Storage.class));

        LockService lockService = new LockService(redissonClient, null);
        ResourceService.Settings settings = new ResourceService.Settings(64 * 1048576, 1048576, 60000, 120000, 4096, 300000, 256);
        resourceService = new ResourceService(mock(TimerService.class), redissonClient, blobStorage,
                lockService, settings, null);
        // increase() only ever needs the schedule, and no test configures a non-default one;
        // lenient() since not every test method calls increase()
        ConfigStore configStore = mock(ConfigStore.class);
        lenient().when(configStore.get()).thenReturn(new Config());
        rateLimiter = new RateLimiter(taskExecutor, resourceService, configStore, BlockingCallTracer.NOOP);
    }

    @AfterEach
    public void afterEach() {
        if (blobStorage != null) {
            blobStorage.close();
        }
        FileUtil.deleteDir(testDir);
    }

    private static Proxy mockProxy(Config config) {
        ConfigStore configStore = mock(ConfigStore.class);
        when(configStore.get()).thenReturn(config);
        Proxy proxy = mock(Proxy.class);
        when(proxy.getConfigStore()).thenReturn(configStore);
        return proxy;
    }

    @Test
    public void testLimit_ApiKeyLimitNegative() {
        Key key = new Key();
        key.setRole("role");
        key.setKey("key");
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setDay(-1);
        role.setLimits(Map.of("model", limit));
        config.setRoles(Map.of("role", role));
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData, null, "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        Future<RateLimitResult> result = rateLimiter.limit(proxyContext, model);

        assertNotNull(result);
        assertNotNull(result.result());
        assertEquals(HttpStatus.FORBIDDEN, result.result().status());

    }

    @Test
    public void testLimit_ApiKeySuccess_KeyNotFound() {
        Key key = new Key();
        key.setRole("role");
        key.setKey("key");
        key.setProject("api-key");
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        role.setLimits(Map.of("model", limit));
        config.setRoles(Map.of("role", role));
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData, null, "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        Future<RateLimitResult> result = rateLimiter.limit(proxyContext, model);

        assertNotNull(result);
        assertNotNull(result.result());
        assertEquals(HttpStatus.OK, result.result().status());
    }

    @Test
    public void testLimit_ApiKeySuccess_KeyExist() {
        Key key = new Key();
        key.setRole("role");
        key.setKey("key");
        key.setProject("api-key");
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setDay(10000);
        limit.setMinute(100);
        role.setLimits(Map.of("model", limit));
        config.setRoles(Map.of("role", role));
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        apiKeyData.setPerRequestKey("per-request-key");
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData, null, "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(90);
        proxyContext.setTokenUsage(tokenUsage);

        Future<Void> increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        Future<RateLimitResult> checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.OK, checkLimitFuture.result().status());

        increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, checkLimitFuture.result().status());

    }

    @Test
    public void testGetLimitStats_ApiKey() {
        Key key = new Key();
        key.setRole("role");
        key.setKey("key");
        key.setProject("api-key");
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setDay(10000);
        limit.setMinute(100);
        limit.setRequestDay(10);
        limit.setRequestHour(2);
        limit.setWeek(1000000);
        limit.setMonth(10000000);
        role.setLimits(Map.of("model", limit));
        config.setRoles(Map.of("role", role));
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData, null, "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(90);
        proxyContext.setTokenUsage(tokenUsage);

        Future<RateLimitResult> resultFuture = rateLimiter.limit(proxyContext, model);
        assertNotNull(resultFuture);
        assertNotNull(resultFuture.result());
        assertEquals(HttpStatus.OK, resultFuture.result().status());

        Future<Void> increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        Future<LimitStats> limitStatsFuture = rateLimiter.getLimitStats(model, proxyContext);

        assertNotNull(limitStatsFuture);
        assertNotNull(limitStatsFuture.result());
        LimitStats limitStats = limitStatsFuture.result();
        assertEquals(10000, limitStats.getDayTokenStats().getTotal());
        assertEquals(90, limitStats.getDayTokenStats().getUsed());
        assertEquals(100, limitStats.getMinuteTokenStats().getTotal());
        assertEquals(90, limitStats.getMinuteTokenStats().getUsed());
        assertEquals(10, limitStats.getDayRequestStats().getTotal());
        assertEquals(1, limitStats.getDayRequestStats().getUsed());
        assertEquals(2, limitStats.getHourRequestStats().getTotal());
        assertEquals(1, limitStats.getHourRequestStats().getUsed());
        assertEquals(1000000, limitStats.getWeekTokenStats().getTotal());
        assertEquals(90, limitStats.getWeekTokenStats().getUsed());
        assertEquals(10000000, limitStats.getMonthTokenStats().getTotal());
        assertEquals(90, limitStats.getMonthTokenStats().getUsed());

        increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        limitStatsFuture = rateLimiter.getLimitStats(model, proxyContext);

        assertNotNull(limitStatsFuture);
        assertNotNull(limitStatsFuture.result());
        limitStats = limitStatsFuture.result();
        assertEquals(10000, limitStats.getDayTokenStats().getTotal());
        assertEquals(180, limitStats.getDayTokenStats().getUsed());
        assertEquals(100, limitStats.getMinuteTokenStats().getTotal());
        assertEquals(180, limitStats.getMinuteTokenStats().getUsed());
        assertEquals(1000000, limitStats.getWeekTokenStats().getTotal());
        assertEquals(180, limitStats.getWeekTokenStats().getUsed());
        assertEquals(10000000, limitStats.getMonthTokenStats().getTotal());
        assertEquals(180, limitStats.getMonthTokenStats().getUsed());

    }

    @Test
    public void testLimit_User_LimitFound() {
        Config config = new Config();

        Role role1 = new Role();
        Limit limit = new Limit();
        limit.setDay(10000);
        limit.setMinute(100);
        role1.setLimits(Map.of("model", limit));

        Role role2 = new Role();
        limit = new Limit();
        limit.setDay(20000);
        limit.setMinute(200);
        role2.setLimits(Map.of("model", limit));

        config.getRoles().put("role1", role1);
        config.getRoles().put("role2", role2);

        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setExtractedClaims(new ExtractedClaims("sub", List.of("role1", "role2"), "user-hash",
                ProxyUtil.MAPPER.createObjectNode(), null, null, null));
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData,
                null, "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(150);
        proxyContext.setTokenUsage(tokenUsage);

        Future<Void> increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        Future<RateLimitResult> checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.OK, checkLimitFuture.result().status());

        increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, checkLimitFuture.result().status());

    }

    @Test
    public void testLimit_GrantedDeploymentThatAdmitsNoneTakesTheEntryRoles() {
        Config config = new Config();
        Role limited = new Role();
        Limit limit = new Limit();
        limit.setDay(100);
        limited.setLimits(Map.of("model", limit));
        config.getRoles().put("limited-user", limited);
        config.getRoles().put("default-user", new Role());
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, new ApiKeyData(),
                new ExtractedClaims("sub", List.of("default-user", "limited-user"), "user-hash",
                        ProxyUtil.MAPPER.createObjectNode(), null, null, null),
                "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        model.setUserRoles(Set.of());
        proxyContext.setDeployment(model);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        // the rule as before leaves the caller no role: the default role's limits, as before
        assertEquals(Long.MAX_VALUE, rateLimiter.getLimitStats(model, proxyContext).result().getDayTokenStats().getTotal());
        // a granted deployment: the roles the entry deployment admits
        proxyContext.setEntryLimitRoles(List.of("default-user", "limited-user"));
        assertEquals(100, rateLimiter.getLimitStats(model, proxyContext).result().getDayTokenStats().getTotal());
        proxyContext.setEntryLimitRoles(List.of("default-user"));
        assertEquals(Long.MAX_VALUE, rateLimiter.getLimitStats(model, proxyContext).result().getDayTokenStats().getTotal());
        // an entry deployment that admits none of the caller's roles either: the default role's limits
        proxyContext.setEntryLimitRoles(List.of());
        assertEquals(Long.MAX_VALUE, rateLimiter.getLimitStats(model, proxyContext).result().getDayTokenStats().getTotal());
        // a deployment that admits a role of the caller keeps its own rule
        model.setUserRoles(Set.of("default-user"));
        proxyContext.setEntryLimitRoles(List.of("limited-user"));
        assertEquals(Long.MAX_VALUE, rateLimiter.getLimitStats(model, proxyContext).result().getDayTokenStats().getTotal());
    }

    @Test
    public void testLimit_User_DefaultLimit() {
        Config config = new Config();

        ApiKeyData apiKeyData = new ApiKeyData();
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData,
                new ExtractedClaims("sub", List.of("role1"), "user-hash",
                        ProxyUtil.MAPPER.createObjectNode(), null, null, null),
                "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(90);
        proxyContext.setTokenUsage(tokenUsage);

        Future<Void> increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        Future<RateLimitResult> checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.OK, checkLimitFuture.result().status());

        increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.OK, checkLimitFuture.result().status());
    }

    @Test
    public void testLimit_User_RequestLimit() {
        Config config = new Config();

        Role role1 = new Role();
        Limit limit = new Limit();
        limit.setRequestDay(10);
        limit.setRequestHour(1);
        role1.setLimits(Map.of("model", limit));

        Role role2 = new Role();
        limit = new Limit();
        limit.setRequestDay(20);
        limit.setRequestHour(1);
        role2.setLimits(Map.of("model", limit));

        config.getRoles().put("role1", role1);
        config.getRoles().put("role2", role2);

        ApiKeyData apiKeyData = new ApiKeyData();
        ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, apiKeyData,
                new ExtractedClaims("sub", List.of("role1", "role2"), "user-hash",
                        ProxyUtil.MAPPER.createObjectNode(), null, null, null),
                "trace-id", "span-id", "01");
        Model model = new Model();
        model.setName("model");
        proxyContext.setDeployment(model);

        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(150);
        proxyContext.setTokenUsage(tokenUsage);

        Future<Void> increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        Future<RateLimitResult> checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.OK, checkLimitFuture.result().status());

        increaseLimitFuture = rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(proxyContext),
                proxyContext.getTokenUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null);
        assertNotNull(increaseLimitFuture);
        assertNull(increaseLimitFuture.cause());

        checkLimitFuture = rateLimiter.limit(proxyContext, model);

        assertNotNull(checkLimitFuture);
        assertNotNull(checkLimitFuture.result());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, checkLimitFuture.result().status());

    }

    /**
     * The request counter is written without the resource lock: concurrent checks must still let exactly the limit through.
     */
    @Test
    public void testLimit_ConcurrentRequestsPassExactlyTheLimit() throws Exception {
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setRequestHour(20);
        role.setLimits(Map.of("model", limit));
        config.getRoles().put("role", role);

        Model model = new Model();
        model.setName("model");
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });

        int requests = 40;
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<HttpStatus>> statuses = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                statuses.add(executor.submit(() -> {
                    ProxyContext proxyContext = new ProxyContext(mockProxy(config), request, new ApiKeyData(),
                            new ExtractedClaims("sub", List.of("role"), "user-hash",
                                    ProxyUtil.MAPPER.createObjectNode(), null, null, null),
                            "trace-id", "span-id", "01");
                    proxyContext.setDeployment(model);
                    return rateLimiter.limit(proxyContext, model).result().status();
                }));
            }
            int passed = 0;
            for (java.util.concurrent.Future<HttpStatus> status : statuses) {
                if (status.get() == HttpStatus.OK) {
                    passed++;
                }
            }
            assertEquals(20, passed);
        } finally {
            executor.shutdown();
        }
    }

    @Test
    public void testGetUserLimitStats_MultipleDeploymentsAndEmptyUsage() {
        Config config = new Config();
        Role role = new Role();
        Limit usedLimit = new Limit();
        usedLimit.setMinute(100);
        usedLimit.setDay(10000);
        usedLimit.setWeek(1000000);
        usedLimit.setMonth(10000000);
        usedLimit.setRequestHour(20);
        usedLimit.setRequestDay(300);
        Limit unusedLimit = new Limit();
        unusedLimit.setDay(500);
        role.setLimits(Map.of("used-model", usedLimit, "unused-model", unusedLimit));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model usedModel = model("used-model");
        Model unusedModel = model("unused-model");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(90);
        assertNull(rateLimiter.increase(
                usedModel, BucketBuilder.buildInitiatorBucket(proxyContext), tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(usedModel, unusedModel), false).result();

        assertNotNull(stats);
        // reported in the order the deployments were passed in
        assertEquals(List.of("used-model", "unused-model"), List.copyOf(stats.getDeployments().keySet()));

        LimitStats used = stats.getDeployments().get("used-model");
        assertEquals(100, used.getMinuteTokenStats().getTotal());
        assertEquals(90, used.getMinuteTokenStats().getUsed());
        assertEquals(10000, used.getDayTokenStats().getTotal());
        assertEquals(90, used.getDayTokenStats().getUsed());
        assertEquals(1000000, used.getWeekTokenStats().getTotal());
        assertEquals(90, used.getWeekTokenStats().getUsed());
        assertEquals(10000000, used.getMonthTokenStats().getTotal());
        assertEquals(90, used.getMonthTokenStats().getUsed());
        assertEquals(20, used.getHourRequestStats().getTotal());
        assertEquals(300, used.getDayRequestStats().getTotal());
        // an entry carries cost too, with no cap of its own - only the global budget bounds it
        assertEquals(Long.MAX_VALUE, used.getDayCostStats().getTotal().longValue());

        // a deployment with a finite limit but no traffic is still reported, with used = 0
        LimitStats unused = stats.getDeployments().get("unused-model");
        assertEquals(500, unused.getDayTokenStats().getTotal());
        assertEquals(0, unused.getDayTokenStats().getUsed());
        assertEquals(0, unused.getMonthTokenStats().getUsed());
        assertEquals(0, unused.getHourRequestStats().getUsed());

        // the same call restricted to what was actually used drops the untouched deployment
        UserLimitStats usage = rateLimiter.getUserStats(proxyContext, List.of(usedModel, unusedModel), true).result();
        assertNotNull(usage);
        assertEquals(List.of("used-model"), List.copyOf(usage.getDeployments().keySet()));
    }

    /**
     * Cost is written twice: the global document enforces, the deployment-scoped one attributes. Both must
     * carry the same figure, since the second is a copy of what the hot path already computed.
     */
    @Test
    public void testGetUserStats_CostIsAttributedPerDeployment() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("priced-model");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.002"));
        model.setPricing(pricing);
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(1000);
        tokenUsage.setCompletionTokens(2000);
        tokenUsage.setTotalTokens(3000);
        assertNull(rateLimiter.increase(
                model, BucketBuilder.buildInitiatorBucket(proxyContext), tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(model), false).result();

        assertNotNull(stats);
        BigDecimal expected = new BigDecimal("5.000");
        // the caller's budget and the spend against it
        assertEquals(0, expected.compareTo(stats.getDayCostStats().getUsed()));
        assertEquals(0, new BigDecimal("100").compareTo(stats.getDayCostStats().getTotal()));
        // the same spend, attributed to the deployment that incurred it
        LimitStats deployment = stats.getDeployments().get("priced-model");
        assertEquals(0, expected.compareTo(deployment.getDayCostStats().getUsed()));
        assertEquals(0, expected.compareTo(deployment.getMonthCostStats().getUsed()));
    }

    /**
     * Discovery lists the caller's whole folder, so it can turn up a record for a deployment that is not in
     * the response. The key set comes from config, so such a name is never reported and never trusted.
     */
    @Test
    public void testGetUserStats_IgnoresRecordsOutsideTheKeySet() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model reported = model("reported-model");
        Model revoked = model("revoked-model");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(70);
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        assertNull(rateLimiter.increase(reported, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());
        assertNull(rateLimiter.increase(revoked, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        // only the accessible model is passed in, as the controller would after the access check
        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(reported), false).result();

        assertNotNull(stats);
        assertEquals(List.of("reported-model"), List.copyOf(stats.getDeployments().keySet()));
        assertEquals(70, stats.getDeployments().get("reported-model").getMinuteTokenStats().getUsed());
    }

    /**
     * A deployment named "costs" writes to "costs/costs", a sibling of the caller's global "costs" document,
     * so the two cannot be confused for one another.
     */
    @Test
    public void testGetUserStats_DeploymentNamedCostsDoesNotShadowTheGlobalDocument() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("50"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("costs");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(11);
        assertNull(rateLimiter.increase(
                model, BucketBuilder.buildInitiatorBucket(proxyContext), tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(model), false).result();

        assertNotNull(stats);
        assertEquals(11, stats.getDeployments().get("costs").getMinuteTokenStats().getUsed());
        // no cost was priced, so the global budget stands untouched at its configured value
        assertEquals(0, new BigDecimal("50").compareTo(stats.getDayCostStats().getTotal()));
        assertEquals(0, BigDecimal.ZERO.compareTo(stats.getDayCostStats().getUsed()));
    }

    /**
     * {@code recordAggregatedCost} writes only the deployment-scoped aggregated record - never the
     * global document that backs {@link Role#getCostLimit()}, and never the direct-cost record a Model's
     * own {@code increase} writes - so an ancestor's aggregated ledger can never inflate what the caller
     * is billed/capped on, nor be conflated with unrelated direct activity under the same name.
     */
    @Test
    public void testRecordAggregatedCost_WritesOnlyItsOwnRecordNeverGlobalOrDirect() {
        String bucket = BucketBuilder.USER_BUCKET_PATTERN.formatted("user-hash");
        stubInlineExecutor();

        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.40")).cause());

        assertNotNull(resourceService.getResource(
                ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "router-app/aggregated-costs")));
        assertNull(resourceService.getResource(
                ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "router-app/costs")));
        assertNull(resourceService.getResource(
                ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "costs")));
    }

    /**
     * A no-op for a null/non-positive cost - the same guard {@code increase} applies for a deployment
     * with nothing priced.
     */
    @Test
    public void testRecordAggregatedCost_NonPositiveCostIsNoOp() {
        String bucket = BucketBuilder.USER_BUCKET_PATTERN.formatted("user-hash");

        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, BigDecimal.ZERO).cause());
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, null).cause());

        assertNull(resourceService.getResource(
                ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "router-app/aggregated-costs")));
    }

    /**
     * A deployment's direct cost (its own {@code increase}-written record) and its aggregated cost (rolled
     * up from descendants, written by {@code recordAggregatedCost}) are kept in two separate Redis records,
     * but reported through the same existing {@code used} field - summed - since this patch introduces no
     * new response field. Only a Model ever gets a direct-cost write in practice, but the storage layer
     * itself only keys off a name, so this is exercised directly by writing both records for the same name.
     */
    @Test
    public void testGetUserStats_SumsDirectAndAggregatedCost() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model priced = model("router-app");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.001"));
        priced.setPricing(pricing);
        Application router = new Application();
        router.setName("router-app");
        stubInlineExecutor();

        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100);
        tokenUsage.setCompletionTokens(100);
        tokenUsage.setTotalTokens(200);
        // direct cost: 0.001 * 100 + 0.001 * 100 = 0.200
        assertNull(rateLimiter.increase(
                priced, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());
        // aggregated cost, rolled up under the same name from an entirely separate mechanism
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.40")).cause());
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.10")).cause());

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(router), false).result();

        assertNotNull(stats);
        LimitStats deployment = stats.getDeployments().get("router-app");
        assertNotNull(deployment);
        // 0.200 direct + 0.40 + 0.10 aggregated = 0.700, summed into the one existing field
        assertEquals(0, new BigDecimal("0.700").compareTo(deployment.getDayCostStats().getUsed()));
        assertEquals(0, new BigDecimal("0.700").compareTo(deployment.getMonthCostStats().getUsed()));
    }

    /**
     * {@code getDeploymentUsage} must report the same deployment-attributed cost as the corresponding
     * entry in {@code getUserStats} - both are now built by the same shared helper - while its token
     * stats are still capped by the deployment's real {@link Limit}, not the unlimited sentinel.
     */
    @Test
    public void testGetDeploymentUsage_CostIsAttributedToTheDeploymentNotTheAccount() {
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setDay(5000);
        role.setLimits(Map.of("priced-model", limit));
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("priced-model");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.002"));
        model.setPricing(pricing);
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(1000);
        tokenUsage.setCompletionTokens(2000);
        tokenUsage.setTotalTokens(3000);
        assertNull(rateLimiter.increase(
                model, BucketBuilder.buildInitiatorBucket(proxyContext), tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        LimitStats usage = rateLimiter.getDeploymentUsage(model, proxyContext).result();

        assertNotNull(usage);
        // token stats come from the deployment's own Limit, same as /limits
        assertEquals(5000, usage.getDayTokenStats().getTotal());
        assertEquals(3000, usage.getDayTokenStats().getUsed());
        // cost is this deployment's own attributed spend, against the unlimited sentinel - not the
        // account's role-level budget of 100
        BigDecimal expected = new BigDecimal("5.000");
        assertEquals(0, expected.compareTo(usage.getDayCostStats().getUsed()));
        assertEquals(Long.MAX_VALUE, usage.getDayCostStats().getTotal().longValueExact());
    }

    /**
     * Direct cost and aggregated cost sum into the one reported field here exactly as they do for the
     * matching entry inside {@code getUserStats} - both paths share {@code buildDeploymentLimitStats}.
     */
    @Test
    public void testGetDeploymentUsage_SumsDirectAndAggregatedCost() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model priced = model("router-app");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.001"));
        priced.setPricing(pricing);
        stubInlineExecutor();

        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100);
        tokenUsage.setCompletionTokens(100);
        tokenUsage.setTotalTokens(200);
        // direct cost: 0.001 * 100 + 0.001 * 100 = 0.200
        assertNull(rateLimiter.increase(
                priced, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.40")).cause());
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.10")).cause());

        LimitStats usage = rateLimiter.getDeploymentUsage(priced, proxyContext).result();

        assertNotNull(usage);
        // 0.200 direct + 0.40 + 0.10 aggregated = 0.700, summed into the one existing field
        assertEquals(0, new BigDecimal("0.700").compareTo(usage.getDayCostStats().getUsed()));
        assertEquals(0, new BigDecimal("0.700").compareTo(usage.getMonthCostStats().getUsed()));
    }

    /**
     * An aggregated cost is a re-tally of descendant spend that was already charged to the global record,
     * so {@code getLimitStats} (the account-wide budget view behind {@code /limits}) must not add it again.
     */
    @Test
    public void testGetLimitStats_DoesNotAddAggregatedCostOnTopOfGlobalCost() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model priced = model("router-app");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.001"));
        priced.setPricing(pricing);
        stubInlineExecutor();

        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(100);
        tokenUsage.setCompletionTokens(100);
        tokenUsage.setTotalTokens(200);
        // global cost: 0.001 * 100 + 0.001 * 100 = 0.200
        assertNull(rateLimiter.increase(
                priced, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.40")).cause());

        LimitStats stats = rateLimiter.getLimitStats(priced, proxyContext).result();

        assertNotNull(stats);
        assertEquals(0, new BigDecimal("0.200").compareTo(stats.getDayCostStats().getUsed()));
        assertEquals(0, new BigDecimal("0.200").compareTo(stats.getMonthCostStats().getUsed()));
    }

    /**
     * A deployment that was never used still reports 200 with zeroed usage against its real limits,
     * rather than 404 - the same contract {@code /limits} already honors.
     */
    @Test
    public void testGetDeploymentUsage_UnusedDeploymentReportsZeros() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("untouched-model");
        stubInlineExecutor();

        LimitStats usage = rateLimiter.getDeploymentUsage(model, proxyContext).result();

        assertNotNull(usage);
        assertEquals(0, usage.getDayTokenStats().getUsed());
        assertEquals(0, BigDecimal.ZERO.compareTo(usage.getDayCostStats().getUsed()));
    }

    /**
     * The primary use case this feature exists for: a router Application whose only activity is
     * aggregated cost must still surface on {@code GET /v1/user/usage} (dropEmpty=true) - the aggregated
     * write lands in the same {@code used} field {@code hasUsage} already checks, so no separate
     * aggregated-specific check is needed.
     */
    @Test
    public void testGetUserStats_AggregatedOnlyDeploymentSurvivesDropEmpty() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Application router = new Application();
        router.setName("router-app");
        stubInlineExecutor();

        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        assertNull(rateLimiter.recordAggregatedCost("router-app", bucket, new BigDecimal("0.77")).cause());

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(router), true).result();

        assertNotNull(stats);
        LimitStats deployment = stats.getDeployments().get("router-app");
        assertNotNull(deployment, "a deployment with only aggregated-cost activity must not be dropped");
        assertEquals(0, new BigDecimal("0.77").compareTo(deployment.getDayCostStats().getUsed()));
    }

    @Test
    public void testGetUserLimitStats_DefaultRoleFallback() {
        Config config = new Config();
        Role defaultRole = new Role();
        Limit limit = new Limit();
        limit.setDay(777);
        defaultRole.setLimits(Map.of("model", limit));
        config.setRoles(Map.of("default", defaultRole));

        ProxyContext proxyContext = userContext(config, List.of("unrelated-role"));
        stubInlineExecutor();

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(model("model")), false).result();

        assertNotNull(stats);
        assertEquals(1, stats.getDeployments().size());
        assertEquals(777, stats.getDeployments().get("model").getDayTokenStats().getTotal());
    }

    @Test
    public void testGetUserLimitStats_CostIsReportedOnceAndMergedByMax() {
        Config config = new Config();
        Role cheapRole = new Role();
        cheapRole.setLimits(Map.of());
        cheapRole.setCostLimit(costLimit("100"));
        Role richRole = new Role();
        richRole.setLimits(Map.of());
        richRole.setCostLimit(costLimit("200"));
        config.setRoles(Map.of("cheap", cheapRole, "rich", richRole));

        ProxyContext proxyContext = userContext(config, List.of("cheap", "rich"));
        stubInlineExecutor();

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(model("model")), false).result();

        assertNotNull(stats);
        // the caller draws on one shared pool capped at the most permissive role - 200, never 300
        assertEquals(0, new BigDecimal("200").compareTo(stats.getDayCostStats().getTotal()));
        assertEquals(0, new BigDecimal("200").compareTo(stats.getMonthCostStats().getTotal()));
        assertEquals(0, BigDecimal.ZERO.compareTo(stats.getDayCostStats().getUsed()));
    }

    /**
     * Characterization test for known pre-existing behaviour, not an endorsement of it: unspecified
     * windows default to Long.MAX_VALUE, so merging two roles that each cap a different window by
     * Math.max leaves both windows uncapped. Granting the second role removes the first role's cap.
     * If the merge is ever fixed to distinguish "unset" from "unlimited", update this test.
     */
    @Test
    public void testGetUserLimitStats_PartialWindowsMergeToUnlimited() {
        Config config = new Config();
        Role dayRole = new Role();
        Limit dayOnly = new Limit();
        dayOnly.setDay(100);
        dayRole.setLimits(Map.of("model", dayOnly));
        Role weekRole = new Role();
        Limit weekOnly = new Limit();
        weekOnly.setWeek(500);
        weekRole.setLimits(Map.of("model", weekOnly));
        config.setRoles(Map.of("day-role", dayRole, "week-role", weekRole));

        ProxyContext proxyContext = userContext(config, List.of("day-role", "week-role"));
        stubInlineExecutor();

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(model("model")), false).result();

        assertNotNull(stats);
        LimitStats deployment = stats.getDeployments().get("model");
        assertEquals(Long.MAX_VALUE, deployment.getDayTokenStats().getTotal());
        assertEquals(Long.MAX_VALUE, deployment.getWeekTokenStats().getTotal());
    }

    @Test
    public void testGetUserLimitStats_NoDeployments() {
        ProxyContext proxyContext = userContext(new Config(), List.of("role"));
        stubInlineExecutor();

        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(), false).result();

        assertNotNull(stats);
        assertEquals(Map.of(), stats.getDeployments());
        assertNotNull(stats.getDayCostStats());
    }

    /**
     * Neither a JWT subject nor an api-key project, so there is no bucket to read counters from. The
     * controller maps this {@link IllegalArgumentException} to 500.
     */
    @Test
    public void testGetUserLimitStats_UnresolvableInitiator() {
        Key key = new Key();
        key.setRole("role");
        key.setKey("key");
        // deliberately no project
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        // fails while resolving the bucket, before any config lookup
        ProxyContext proxyContext = new ProxyContext(mock(Proxy.class), request, apiKeyData,
                null, "trace-id", "span-id", "01");
        stubInlineExecutor();

        Future<UserLimitStats> future = rateLimiter.getUserStats(proxyContext, List.of(model("model")), false);

        assertNotNull(future);
        assertInstanceOf(IllegalArgumentException.class, future.cause());
    }

    /**
     * A counter document that no longer parses is a corrupted record, not a reportable state: the read must
     * fail with the {@link IllegalArgumentException} {@code ProxyUtil.convertToObject} raises rather than
     * quietly report zero usage for that window. The controller answers 500.
     */
    @Test
    public void testGetUserStats_FailsOnUnreadableCounterRecord() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("corrupt-model");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(42);
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        // limit() writes the request counter, increase() the token one
        assertEquals(HttpStatus.OK, rateLimiter.limit(proxyContext, model).result().status());
        assertNull(rateLimiter.increase(model, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        // corrupt the token counter in place, leaving the request counter intact
        ResourceDescriptor tokens = ResourceDescriptorFactory
                .fromEncoded(ResourceTypes.LIMIT, bucket, bucket, "corrupt-model/tokens");
        resourceService.putResource(tokens, "{\"minute\":\"not-a-bucket\"}", EtagHeader.ANY);

        Future<UserLimitStats> future = rateLimiter.getUserStats(proxyContext, List.of(model), false);

        assertInstanceOf(IllegalArgumentException.class, future.cause());
    }

    /**
     * A record's age comes from the listing of its blob object, so one last written before the widest
     * window opened is never read. Only the token record is aged here: it drops out of the report while
     * the request record, listed as current, still reports its usage.
     */
    @Test
    public void testGetUserStats_SkipsRecordsOlderThanWidestWindow() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("aged-model");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(42);
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        assertEquals(HttpStatus.OK, rateLimiter.limit(proxyContext, model).result().status());
        assertNull(rateLimiter.increase(model, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        // age the token record's listing entry past RateLimiter's widest-window pre-filter (32 days),
        // leaving its counter untouched
        ResourceDescriptor tokens = ResourceDescriptorFactory
                .fromEncoded(ResourceTypes.LIMIT, bucket, bucket, "aged-model/tokens");
        long agedOut = System.currentTimeMillis() - Duration.ofDays(60).toMillis();
        ResourceService listingWithAgedRecord = Mockito.spy(resourceService);
        Mockito.doAnswer(invocation -> {
            ResourceFolderMetadata page = (ResourceFolderMetadata) invocation.callRealMethod();
            for (MetadataBase item : page.getItems()) {
                if (item instanceof ResourceItemMetadata metadata
                        && tokens.getAbsoluteFilePath().equals(metadata.getDescriptor().getAbsoluteFilePath())) {
                    metadata.setUpdatedAt(agedOut);
                }
            }
            return page;
        }).when(listingWithAgedRecord).getFolderMetadata(any(), any(), anyInt(), anyBoolean());
        // this instance never calls increase(), so its ConfigStore is never actually read
        RateLimiter limiter = new RateLimiter(taskExecutor, listingWithAgedRecord, mock(ConfigStore.class), BlockingCallTracer.NOOP);

        Future<UserLimitStats> future = limiter.getUserStats(proxyContext, List.of(model), false);

        assertNull(future.cause(), String.valueOf(future.cause()));
        LimitStats stats = future.result().getDeployments().get("aged-model");
        assertNotNull(stats);
        assertEquals(0, stats.getMinuteTokenStats().getUsed());
        assertEquals(1, stats.getHourRequestStats().getUsed());
    }

    /**
     * A deployment name is plain configuration text and has to satisfy nothing but the config, so brackets are
     * legal - and a URI, which forbids them in a path, is the wrong thing to validate the record path as.
     * Covers admission, accounting and both reporting endpoints, all of which failed for such a name.
     */
    @Test
    public void testLimitsForDeploymentNameThatIsNotUriSafe() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        role.setCostLimit(costLimit("100"));
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Model model = model("anthropic.claude-opus-4-8[1m]");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.002"));
        model.setPricing(pricing);
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setPromptTokens(1000);
        tokenUsage.setCompletionTokens(2000);
        tokenUsage.setTotalTokens(3000);
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        assertEquals(HttpStatus.OK, rateLimiter.limit(proxyContext, model).result().status());
        assertNull(rateLimiter.increase(model, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        // the record lands under the name exactly as configured
        assertNotNull(resourceService.getResource(ResourceDescriptorFactory
                .fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "anthropic.claude-opus-4-8[1m]/tokens")));

        // dropEmpty=true is what GET /v1/user/usage asks for, the endpoint the incident was reported on
        Future<UserLimitStats> future = rateLimiter.getUserStats(proxyContext, List.of(model), true);
        assertNull(future.cause(), String.valueOf(future.cause()));
        LimitStats stats = future.result().getDeployments().get("anthropic.claude-opus-4-8[1m]");
        assertNotNull(stats);
        assertEquals(3000, stats.getMinuteTokenStats().getUsed());
        assertEquals(1, stats.getHourRequestStats().getUsed());
        assertEquals(0, new BigDecimal("5.000").compareTo(stats.getDayCostStats().getUsed()));

        // and the per-deployment endpoint agrees with it
        assertEquals(3000, rateLimiter.getLimitStats(model, proxyContext).result().getMinuteTokenStats().getUsed());
    }

    /**
     * A custom application reports an already url encoded resource url as its name, and reaches the limiter
     * through increase() even though limit() skips it. Its record must stay where it has always been, which is
     * why the path is still percent decoded.
     */
    @Test
    public void testIncreaseKeepsTheRecordPathOfAnEncodedApplicationName() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));

        ProxyContext proxyContext = userContext(config, List.of("role"));
        Application application = new Application();
        application.setName("applications/buck/my%20app");
        stubInlineExecutor();

        TokenUsage tokenUsage = new TokenUsage();
        tokenUsage.setTotalTokens(7);
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        assertNull(rateLimiter.increase(application, bucket, tokenUsage, null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        assertNotNull(resourceService.getResource(ResourceDescriptorFactory
                .fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "applications/buck/my app/tokens")));

        // and the read side resolves to the same record, so the encoded name stays symmetric end to end
        UserLimitStats stats = rateLimiter.getUserStats(proxyContext, List.of(application), true).result();
        assertNotNull(stats);
        assertEquals(7, stats.getDeployments().get("applications/buck/my%20app").getMinuteTokenStats().getUsed());
    }

    @Test
    public void testLimit_CostRecordAtEightyTwoPercent_CarriesSpendCaps() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "8.2");

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.OK, result.status());
        SpendCap reported = result.spendCaps().reported();
        assertEquals(CalendarPeriod.DAY, reported.period());
        assertEquals(0, new BigDecimal("0.82").compareTo(reported.ratio()));
    }

    /**
     * The Responses route switched from limit() to limitWithSpendCaps(), and a translated deployment from no check to
     * readSpendCaps(): the switch must not add a record read to a request.
     */
    @Test
    public void testLimitWithSpendCaps_ReadsNoMoreRecordsThanLimit() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "8.2");
        ResourceService countingService = Mockito.spy(resourceService);
        ConfigStore configStore = mock(ConfigStore.class);
        lenient().when(configStore.get()).thenReturn(new Config());
        RateLimiter countingLimiter = new RateLimiter(taskExecutor, countingService, configStore, BlockingCallTracer.NOOP);

        assertEquals(HttpStatus.OK, countingLimiter.limit(proxyContext, model("model")).result().status());
        long limitReads = countRecordReads(countingService);
        Mockito.clearInvocations(countingService);
        assertEquals(HttpStatus.OK, countingLimiter.limitWithSpendCaps(proxyContext, model("model")).result().status());
        long limitWithSpendCapsReads = countRecordReads(countingService);
        Mockito.clearInvocations(countingService);
        assertNotNull(countingLimiter.readSpendCaps(proxyContext).result().reported());
        long readSpendCapsReads = countRecordReads(countingService);

        // the token and the cost record; the role sets no request limit
        assertEquals(2, limitReads);
        assertEquals(limitReads, limitWithSpendCapsReads);
        assertEquals(1, readSpendCapsReads);
    }

    private static long countRecordReads(ResourceService service) {
        return Mockito.mockingDetails(service).getInvocations().stream()
                // every read ends in the three-argument form: the one-argument form delegates to it, the counters call it directly
                .filter(invocation -> invocation.getMethod().getName().equals("getResource") && invocation.getArguments().length == 3)
                .count();
    }

    @Test
    public void testLimit_CostRecordMissing_CarriesZeroSpendCaps() {
        ProxyContext proxyContext = spendCapContext("10");

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.OK, result.status());
        assertEquals(0, BigDecimal.ZERO.compareTo(result.spendCaps().reported().used()));
    }

    @Test
    public void testLimit_CostExceeded_CarriesExceededSpendCaps() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "10");

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertTrue(result.spendCaps().reported().isExceeded());
    }

    @Test
    public void testLimit_WithoutSpendCapsCarriesNone() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "8.2");

        RateLimitResult result = rateLimiter.limit(proxyContext, model("model")).result();

        assertEquals(HttpStatus.OK, result.status());
        assertNull(result.spendCaps());
    }

    @Test
    public void testLimit_ReachedSpendCapWinsWithoutTouchingTokenOrRequestRecords() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "10");
        seedRecord(proxyContext, "model/tokens", tokensOver(1000));
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        ResourceDescriptor requests = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "model/requests");

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(LimitBreach.Kind.COST, result.breach().kind());
        assertTrue(result.spendCaps().reported().isExceeded());
        assertNull(resourceService.getResource(requests));
    }

    @Test
    public void testLimit_TokenLimitRejectionStillCarriesSpendCaps() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "8.2");
        seedRecord(proxyContext, "model/tokens", tokensOver(1000));

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(LimitBreach.Kind.TOKENS, result.breach().kind());
        assertEquals(CalendarPeriod.DAY, result.spendCaps().reported().period());
    }

    @Test
    public void testLimit_UnreadableSpendRecordLeavesTokenRejectionAsIs() {
        ProxyContext proxyContext = spendCapContext("10");
        seedRecord(proxyContext, "costs", "not json");
        seedRecord(proxyContext, "model/tokens", tokensOver(1000));

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(LimitBreach.Kind.TOKENS, result.breach().kind());
        assertNull(result.spendCaps());
    }

    @Test
    public void testLimit_UnreadableSpendRecordFailsWithSpendReadException() {
        ProxyContext proxyContext = spendCapContext("10");
        seedRecord(proxyContext, "costs", "not json");

        Future<RateLimitResult> result = rateLimiter.limitWithSpendCaps(proxyContext, model("model"));

        assertTrue(result.failed());
        assertInstanceOf(SpendReadException.class, result.cause());
    }

    @Test
    public void testLimit_UnreadableTokenRecordIsNoSpendReadFailure() {
        ProxyContext proxyContext = spendCapContext("10");
        seedRecord(proxyContext, "model/tokens", "not json");

        Future<RateLimitResult> result = rateLimiter.limitWithSpendCaps(proxyContext, model("model"));

        assertTrue(result.failed());
        assertFalse(result.cause() instanceof SpendReadException, String.valueOf(result.cause()));
    }

    @Test
    public void testLimit_UnreadableSpendRecordWithoutSpendCapsIsNoSpendReadFailure() {
        ProxyContext proxyContext = spendCapContext("10");
        seedRecord(proxyContext, "costs", "not json");

        Future<RateLimitResult> result = rateLimiter.limit(proxyContext, model("model"));

        assertTrue(result.failed());
        assertFalse(result.cause() instanceof SpendReadException, String.valueOf(result.cause()));
    }

    @Test
    public void testLimit_UnpricedModelPassesSpentCostLimitWithoutReadingCosts() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "10");
        ResourceService countingService = Mockito.spy(resourceService);
        ConfigStore configStore = mock(ConfigStore.class);
        lenient().when(configStore.get()).thenReturn(new Config());
        RateLimiter countingLimiter = new RateLimiter(taskExecutor, countingService, configStore, BlockingCallTracer.NOOP);

        RateLimitResult limited = countingLimiter.limit(proxyContext, unpricedModel("model")).result();
        RateLimitResult withSpendCaps = countingLimiter.limitWithSpendCaps(proxyContext, unpricedModel("model")).result();

        assertEquals(HttpStatus.OK, limited.status());
        assertEquals(HttpStatus.OK, withSpendCaps.status());
        assertNull(withSpendCaps.spendCaps());
        // the token record of each call; the cost record is never read
        assertEquals(2, countRecordReads(countingService));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateLimiter.limit(proxyContext, model("model")).result().status());
    }

    @Test
    public void testLimit_UnpricedModelKeepsTokenLimit() {
        ProxyContext proxyContext = spendCapContext("10");
        seedRecord(proxyContext, "model/tokens", tokensOver(1000));

        RateLimitResult result = rateLimiter.limitWithSpendCaps(proxyContext, unpricedModel("model")).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(LimitBreach.Kind.TOKENS, result.breach().kind());
    }

    @Test
    public void testReadSpendCaps_UnpricedDeploymentHasNone() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "10");
        proxyContext.setDeployment(model("model"));
        assertTrue(rateLimiter.readSpendCaps(proxyContext).result().reported().isExceeded());

        proxyContext.setDeployment(unpricedModel("model"));
        assertEquals(SpendCaps.EMPTY, rateLimiter.readSpendCaps(proxyContext).result());
    }

    @Test
    public void testReadSpendCaps_MatchesCheckPathWithoutWriting() {
        ProxyContext proxyContext = spendCapContext("10");
        seedCost(proxyContext, "8.2");
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        ResourceDescriptor costs = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "costs");
        String storedBefore = resourceService.getResource(costs);

        SpendCap fromRead = rateLimiter.readSpendCaps(proxyContext).result().reported();
        assertEquals(storedBefore, resourceService.getResource(costs));

        SpendCap fromLimit = rateLimiter.limitWithSpendCaps(proxyContext, model("model")).result().spendCaps().reported();
        assertEquals(fromLimit.period(), fromRead.period());
        assertEquals(0, fromLimit.used().compareTo(fromRead.used()));
        assertEquals(0, fromLimit.total().compareTo(fromRead.total()));
        assertEquals(fromLimit.resetsAtMillis(), fromRead.resetsAtMillis());
    }

    @Test
    public void testReadSpendCaps_NoRecordReportsZeroSpend() {
        SpendCaps spendCaps = rateLimiter.readSpendCaps(spendCapContext("10")).result();

        assertEquals(CalendarPeriod.DAY, spendCaps.reported().period());
        assertEquals(0, spendCaps.reported().used().signum());
    }

    @Test
    public void testReadSpendCaps_NoCap_IsEmpty() {
        Config config = new Config();
        Role role = new Role();
        role.setLimits(Map.of());
        config.setRoles(Map.of("role", role));
        stubInlineExecutor();

        SpendCaps spendCaps = rateLimiter.readSpendCaps(userContext(config, List.of("role"))).result();

        assertEquals(SpendCaps.EMPTY, spendCaps);
    }

    @Test
    public void testReadSpendCaps_ResetIsTheNextPeriodStart() {
        ProxyContext proxyContext = spendCapContext("10");
        RateLimitSchedule schedule = new RateLimitSchedule();
        long before = CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.DAY, System.currentTimeMillis(), schedule);

        long resetsAt = rateLimiter.readSpendCaps(proxyContext).result().reported().resetsAtMillis();

        long after = CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.DAY, System.currentTimeMillis(), schedule);
        assertTrue(resetsAt == before || resetsAt == after, String.valueOf(resetsAt));
    }

    @Test
    public void testHasCostLimit() {
        Role capped = new Role();
        capped.setLimits(Map.of());
        capped.setCostLimit(costLimit("10"));
        Role uncapped = new Role();
        uncapped.setLimits(Map.of());
        Config config = new Config();
        config.setRoles(Map.of("capped", capped, "uncapped", uncapped));

        assertTrue(rateLimiter.hasCostLimit(userContext(config, List.of("capped"))));
        assertFalse(rateLimiter.hasCostLimit(userContext(config, List.of("uncapped"))));
    }

    @Test
    public void testHasCostLimit_SharesTheUnlimitedThresholdOfSpendCaps() {
        Role huge = new Role();
        huge.setLimits(Map.of());
        huge.setCostLimit(costLimit("1e16"));
        Role zero = new Role();
        zero.setLimits(Map.of());
        zero.setCostLimit(costLimit("0"));
        Config config = new Config();
        config.setRoles(Map.of("huge", huge, "zero", zero));

        // too large to report, so not a limit to fail closed on either
        assertFalse(rateLimiter.hasCostLimit(userContext(config, List.of("huge"))));
        // never reported, but enforced: it blocks every request
        assertTrue(rateLimiter.hasCostLimit(userContext(config, List.of("zero"))));
    }

    @Test
    public void testHasCostLimitWhenBudgetsAreEnforced() {
        Role uncapped = new Role();
        uncapped.setLimits(Map.of());
        Config config = new Config();
        config.setRoles(Map.of("uncapped", uncapped));
        config.getSpendingLimits().setMode(SpendingLimitMode.ENFORCE);
        ProxyContext context = userContext(config, List.of("uncapped"));
        context.setDeployment(model("model"));

        // no role cost limit: in enforce the budgets cap a call to a model
        assertTrue(rateLimiter.hasCostLimit(context));
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        assertFalse(rateLimiter.hasCostLimit(context));
    }

    @Test
    public void testHasCostLimitKeepsTheRoleRuleForAnApplication() {
        Role capped = new Role();
        capped.setLimits(Map.of());
        capped.setCostLimit(costLimit("10"));
        Role uncapped = new Role();
        uncapped.setLimits(Map.of());
        Config config = new Config();
        config.setRoles(Map.of("capped", capped, "uncapped", uncapped));
        config.getSpendingLimits().setMode(SpendingLimitMode.ENFORCE);
        ProxyContext cappedContext = userContext(config, List.of("capped"));
        cappedContext.setDeployment(new Application());
        ProxyContext uncappedContext = userContext(config, List.of("uncapped"));
        uncappedContext.setDeployment(new Application());

        assertTrue(rateLimiter.hasCostLimit(cappedContext));
        assertFalse(rateLimiter.hasCostLimit(uncappedContext));
    }

    /**
     * The storage round trips of a spend-cap route (design "Effect per request"): one check and its charge per mode,
     * and one usage read in enforce with one and with two budgets.
     */
    @Test
    public void testRoundTripsOfTheSpendCapRoutes() {
        stubInlineExecutor();
        BlobStorage blobSpy = spy(blobStorage);
        ResourceService resourceSpy = spy(new ResourceService(mock(TimerService.class), redissonClient, blobSpy,
                new LockService(redissonClient, null), new ResourceService.Settings(64 * 1048576, 1048576, 60000, 120000, 4096, 300000, 256),
                null));
        ConfigStore configStore = mock(ConfigStore.class);
        lenient().when(configStore.get()).thenReturn(new Config());
        RateLimiter limiter = new RateLimiter(taskExecutor, resourceSpy, configStore, BlockingCallTracer.NOOP);

        Map<SpendingLimitMode, Map<String, Long>> checks = new HashMap<>();
        Map<SpendingLimitMode, Map<String, Long>> charges = new HashMap<>();
        for (SpendingLimitMode mode : SpendingLimitMode.values()) {
            Config config = budgetConfig(mode, "ORG/a");
            ProxyContext context = userContext(config, List.of("role"), "user-" + mode);
            Model model = config.getModels().get("model");
            context.setDeployment(model);

            clearInvocations(resourceSpy, blobSpy);
            assertEquals(HttpStatus.OK, limiter.limitWithSpendCaps(context, model).result().status());
            checks.put(mode, countRoundTrips(resourceSpy, blobSpy));
            clearInvocations(resourceSpy, blobSpy);
            assertNull(limiter.increase(model, BucketBuilder.buildInitiatorBucket(context), pricedUsage(), null, null,
                    InterfaceType.OPENAI_CHAT_COMPLETIONS, null, context.getBudgetPayer()).cause());
            charges.put(mode, countRoundTrips(resourceSpy, blobSpy));
        }
        // counts include the service's calls to its own overloads, so the modes are compared with each other
        Map<String, Long> off = checks.get(SpendingLimitMode.OFF);
        Map<String, Long> shadow = checks.get(SpendingLimitMode.SHADOW);
        Map<String, Long> enforce = checks.get(SpendingLimitMode.ENFORCE);
        // before the call: one budget load (a listing, so one blob list) in shadow and enforce
        assertEquals(0, count(off, "listResources") + count(off, "blob.list"));
        assertEquals(1, count(shadow, "listResources"));
        assertEquals(1, count(shadow, "blob.list"));
        assertEquals(1, count(enforce, "listResources"));
        assertEquals(1, count(enforce, "blob.list"));
        // a call that indicates no budget reads the caller's default budget record in shadow and enforce: one read,
        // counted twice as the service calls its own overload
        long defaultRead = 2;
        // shadow still reads the role cost record; enforce does not
        assertEquals(count(off, "getResource") + defaultRead, count(shadow, "getResource"), checks.toString());
        assertTrue(count(enforce, "getResource") - defaultRead < count(off, "getResource"), checks.toString());
        assertEquals(count(off, "computeResource"), count(enforce, "computeResource"));
        // the request counter, written without the lock, in every mode
        assertEquals(1, count(off, "computeResourceWithoutLock"), checks.toString());
        assertEquals(1, count(shadow, "computeResourceWithoutLock"));
        assertEquals(1, count(enforce, "computeResourceWithoutLock"));
        // after the call: the token, cost and deployment-cost counters in every mode, and the budget row besides
        // them in shadow and enforce
        for (SpendingLimitMode mode : SpendingLimitMode.values()) {
            assertEquals(3, count(charges.get(mode), "computeResourceWithoutLock"), charges.toString());
        }
        long offCharge = count(charges.get(SpendingLimitMode.OFF), "computeResource");
        long budgetCharge = count(charges.get(SpendingLimitMode.SHADOW), "computeResource");
        assertTrue(budgetCharge > offCharge, charges.toString());
        assertEquals(budgetCharge, count(charges.get(SpendingLimitMode.ENFORCE), "computeResource"));

        // the usage read: one budget load with one budget, nothing with two
        ProxyContext oneBudget = userContext(budgetConfig(SpendingLimitMode.ENFORCE, "ORG/a"), List.of("role"), "reader-one");
        clearInvocations(resourceSpy, blobSpy);
        assertNull(limiter.readSpendCaps(oneBudget).cause());
        assertEquals(Map.of("blob.list", 1L, "listResources", 1L), countRoundTrips(resourceSpy, blobSpy));
        ProxyContext twoBudgets = userContext(budgetConfig(SpendingLimitMode.ENFORCE, "ORG/a", "ORG/b"), List.of("role"), "reader-two");
        clearInvocations(resourceSpy, blobSpy);
        assertNull(limiter.readSpendCaps(twoBudgets).cause());
        assertEquals(Map.of(), countRoundTrips(resourceSpy, blobSpy));
    }

    /**
     * The storage round trips of an API key's call (design "Effect per request" of api-key-budgets): none for budgets
     * in off; one budget load before the call and one budget row after it for a bound key in shadow and enforce, and
     * for an unbound key walked in shadow; the role cost record read in off and shadow, not in enforce.
     */
    @Test
    public void testRoundTripsOfKeyCalls() {
        stubInlineExecutor();
        BlobStorage blobSpy = spy(blobStorage);
        ResourceService resourceSpy = spy(new ResourceService(mock(TimerService.class), redissonClient, blobSpy,
                new LockService(redissonClient, null), new ResourceService.Settings(64 * 1048576, 1048576, 60000, 120000, 4096, 300000, 256),
                null));
        ConfigStore configStore = mock(ConfigStore.class);
        lenient().when(configStore.get()).thenReturn(new Config());
        RateLimiter limiter = new RateLimiter(taskExecutor, resourceSpy, configStore, BlockingCallTracer.NOOP);

        Map<String, Map<String, Long>> checks = new HashMap<>();
        Map<String, Map<String, Long>> charges = new HashMap<>();
        for (SpendingLimitMode mode : SpendingLimitMode.values()) {
            measureKeyCall(limiter, resourceSpy, blobSpy, mode.toValue(), keyContext(mode, true, "bound-" + mode.toValue()), checks, charges);
        }
        measureKeyCall(limiter, resourceSpy, blobSpy, "unbound-shadow", keyContext(SpendingLimitMode.SHADOW, false, "unbound"), checks, charges);
        // a JWT caller charged to one budget, for the same writes; counts include the service's calls to its own
        // overloads, so runs are compared with each other rather than with 1
        measureKeyCall(limiter, resourceSpy, blobSpy, "jwt-enforce",
                userContext(budgetConfig(SpendingLimitMode.ENFORCE, "ORG/a"), List.of("role"), "jwt-user"), checks, charges);

        Map<String, Long> off = checks.get("off");
        // before the call: no budget load in off, one (a listing, so one blob list) otherwise; no default budget record
        // is read for a key
        assertEquals(0, count(off, "listResources") + count(off, "blob.list"), checks.toString());
        for (String run : List.of("shadow", "enforce", "unbound-shadow")) {
            assertEquals(1, count(checks.get(run), "listResources"), checks.toString());
            assertEquals(1, count(checks.get(run), "blob.list"), checks.toString());
        }
        // the role cost record: read in off and shadow, not in enforce
        assertEquals(count(off, "getResource"), count(checks.get("shadow"), "getResource"), checks.toString());
        assertEquals(count(off, "getResource"), count(checks.get("unbound-shadow"), "getResource"), checks.toString());
        assertTrue(count(checks.get("enforce"), "getResource") < count(off, "getResource"), checks.toString());
        // after the call: the role counters in every run, and the one budget row besides them with budgets on, written
        // as a JWT caller's is
        long budgetCharge = count(charges.get("jwt-enforce"), "computeResource");
        assertTrue(budgetCharge > count(charges.get("off"), "computeResource"), charges.toString());
        for (String run : List.of("shadow", "enforce", "unbound-shadow")) {
            assertEquals(count(charges.get("off"), "computeResourceWithoutLock"), count(charges.get(run), "computeResourceWithoutLock"),
                    charges.toString());
            assertEquals(budgetCharge, count(charges.get(run), "computeResource"), charges.toString());
        }
        // the budget load before the call matches a JWT caller's too
        assertEquals(count(checks.get("jwt-enforce"), "listResources"), count(checks.get("enforce"), "listResources"), checks.toString());
    }

    private static void measureKeyCall(RateLimiter limiter, ResourceService resourceSpy, BlobStorage blobSpy, String run,
                                       ProxyContext context, Map<String, Map<String, Long>> checks, Map<String, Map<String, Long>> charges) {
        Model model = context.getConfig().getModels().get("model");
        context.setDeployment(model);
        clearInvocations(resourceSpy, blobSpy);
        assertEquals(HttpStatus.OK, limiter.limit(context, model).result().status());
        checks.put(run, countRoundTrips(resourceSpy, blobSpy));
        clearInvocations(resourceSpy, blobSpy);
        assertNull(limiter.increase(model, BucketBuilder.buildInitiatorBucket(context), pricedUsage(), null, null,
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null, context.getBudgetPayer()).cause());
        charges.put(run, countRoundTrips(resourceSpy, blobSpy));
    }

    /**
     * A call of the key {@code keys/platform/<name>} of project {@code ORG} and role {@code role}: bound to the global
     * policy {@code key-policy} in {@code ORG}, or unbound, reached by the {@code roles} assignment {@code ORG/a}.
     */
    private ProxyContext keyContext(SpendingLimitMode mode, boolean isBound, String name) {
        Config config = budgetConfig(mode, "ORG/a");
        Key key = new Key();
        key.setKey(name + "-secret");
        key.setId("keys/platform/" + name);
        key.setProject("ORG");
        key.setRole("role");
        Map<String, Policy> policies = new HashMap<>();
        if (isBound) {
            KeyBudget budget = new KeyBudget();
            budget.setPolicy("key-policy");
            budget.setCostObject("ORG");
            key.setBudget(budget);
            Policy policy = new Policy();
            policy.setPriority(5);
            policy.setKind(PolicyKind.BUDGET);
            policy.setQuantity(PolicyQuantity.COST);
            policy.setObject(PolicyObjectSet.all());
            policy.setPer(List.of("subject"));
            PolicyAmounts cost = new PolicyAmounts();
            cost.setDay(new BigDecimal("1000"));
            policy.setCost(cost);
            policies.put("key-policy", policy);
        }
        config.setKeys(Map.of(key.getId(), key));
        config.setCostObjectIndex(CostObjectIndex.build(policies, Map.of(), Map.of(), List.of(key)));
        if (!isBound) {
            config.setCostObjectIndex(budgetConfig(mode, "ORG/a").getCostObjectIndex());
        }
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        return new ProxyContext(mockProxy(config), request, apiKeyData, null, "trace-id", "span-id", "01");
    }

    private static long count(Map<String, Long> calls, String name) {
        return calls.getOrDefault(name, 0L);
    }

    /**
     * Enforce, with an unreadable budget: the token check runs next, and when it fails too its failure decides,
     * not the unreadable budget.
     */
    @Test
    public void testFailedBudgetLoadLetsFailedTokenCheckDecide() {
        stubInlineExecutorReturningFailures();
        ResourceService resourceSpy = spy(resourceService);
        doThrow(new IllegalStateException("budget listing")).when(resourceSpy).listResources(any(ResourceDescriptor.class), any());
        // the limit records are read without the lock
        doThrow(new IllegalStateException("token record")).when(resourceSpy).getResource(any(ResourceDescriptor.class), any(), eq(false));
        RateLimiter limiter = new RateLimiter(taskExecutor, resourceSpy, mock(ConfigStore.class), BlockingCallTracer.NOOP);
        Config config = budgetConfig(SpendingLimitMode.ENFORCE, "ORG/a");
        ProxyContext context = userContext(config, List.of("role"), "alice");
        Model model = config.getModels().get("model");
        context.setDeployment(model);

        Throwable error = limiter.limitWithSpendCaps(context, model).cause();

        assertInstanceOf(IllegalStateException.class, error);
        assertEquals("token record", error.getMessage());
    }

    /**
     * Shadow and enforce, on a route without spend caps: a token limit rejects before the budget is checked, and the
     * call still names the mode and its cost object, without an outcome.
     */
    @Test
    public void testTokenLimitRejectionKeepsTheModeAndCostObject() {
        stubInlineExecutor();
        for (SpendingLimitMode mode : List.of(SpendingLimitMode.SHADOW, SpendingLimitMode.ENFORCE)) {
            Config config = budgetConfig(mode, "ORG/a");
            config.getRoles().get("role").getLimits().get("model").setMinute(10);
            ProxyContext context = userContext(config, List.of("role"), "tokens-" + mode.toValue());
            Model model = config.getModels().get("model");
            context.setDeployment(model);
            assertNull(rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(context), pricedUsage(), null, null,
                    InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

            RateLimitResult result = rateLimiter.limit(context, model).result();

            assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
            assertEquals(BudgetCheck.started(mode, "ORG"), context.getBudgetCheck());
        }
    }

    /**
     * A limit that is not positive refuses the call with 403 before any other check; the call still names the mode,
     * in {@code off} as in {@code shadow}.
     */
    @Test
    public void testAccessDeniedKeepsTheMode() {
        Config off = budgetConfig(SpendingLimitMode.OFF, "ORG/a");
        off.getRoles().get("role").getLimits().get("model").setDay(-1);
        ProxyContext offContext = userContext(off, List.of("role"), "denied-off");
        Model model = off.getModels().get("model");
        offContext.setDeployment(model);

        assertEquals(HttpStatus.FORBIDDEN, rateLimiter.limit(offContext, model).result().status());
        assertEquals(BudgetCheck.OFF, offContext.getBudgetCheck());

        Config shadow = budgetConfig(SpendingLimitMode.SHADOW, "ORG/a");
        shadow.getRoles().get("role").getLimits().get("model").setDay(-1);
        ProxyContext shadowContext = userContext(shadow, List.of("role"), "denied-shadow");
        shadowContext.setDeployment(model);

        assertEquals(HttpStatus.FORBIDDEN, rateLimiter.limit(shadowContext, model).result().status());
        assertEquals(BudgetCheck.started(SpendingLimitMode.SHADOW, "ORG"), shadowContext.getBudgetCheck());
    }

    /**
     * A caller-wide cost update that gives up does not drop the deployment-scoped one, which runs in the same task.
     */
    @Test
    public void testIncreaseWritesTheDeploymentCost_WhenTheCallerWideCostUpdateGivesUp() {
        assertDeploymentCostWritten_WhenTheCallerWideCostUpdateFails(new IllegalStateException("Resource changed concurrently on every attempt"));
    }

    /**
     * Nor does a failed blob read of the caller-wide record, which surfaces as a checked exception.
     */
    @Test
    public void testIncreaseWritesTheDeploymentCost_WhenTheCallerWideCostBlobReadFails() {
        assertDeploymentCostWritten_WhenTheCallerWideCostUpdateFails(new IOException("blob storage"));
    }

    private void assertDeploymentCostWritten_WhenTheCallerWideCostUpdateFails(Exception failure) {
        stubInlineExecutorReturningFailures();
        Model model = budgetConfig(SpendingLimitMode.OFF).getModels().get("model");
        String bucket = BucketBuilder.USER_BUCKET_PATTERN.formatted("busy-hash");
        ResourceDescriptor callerCosts = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "costs");
        ResourceService resourceSpy = spy(resourceService);
        doAnswer(invocation -> {
            throw failure;
        }).when(resourceSpy).computeResourceWithoutLock(eq(callerCosts), any());
        ConfigStore configStore = mock(ConfigStore.class);
        when(configStore.get()).thenReturn(new Config());
        RateLimiter limiter = new RateLimiter(taskExecutor, resourceSpy, configStore, BlockingCallTracer.NOOP);

        assertNotNull(limiter.increase(model, bucket, pricedUsage(), null, null, InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        assertNull(resourceService.getResource(callerCosts));
        assertNotNull(resourceService.getResource(ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "model/costs")));
    }

    /**
     * Shadow, with an unreadable budget counter: the check fails, and the call names the mode and its cost object
     * without an outcome.
     */
    @Test
    public void testUnreadableBudgetCounterLeavesNoOutcome() {
        stubInlineExecutorReturningFailures();
        ResourceService resourceSpy = spy(resourceService);
        doThrow(new IllegalStateException("budget listing")).when(resourceSpy).listResources(any(ResourceDescriptor.class), any());
        RateLimiter limiter = new RateLimiter(taskExecutor, resourceSpy, mock(ConfigStore.class), BlockingCallTracer.NOOP);
        Config config = budgetConfig(SpendingLimitMode.SHADOW, "ORG/a");
        ProxyContext context = userContext(config, List.of("role"), "unreadable");
        Model model = config.getModels().get("model");
        context.setDeployment(model);

        assertNotNull(limiter.limit(context, model).cause());
        assertEquals(BudgetCheck.started(SpendingLimitMode.SHADOW, "ORG"), context.getBudgetCheck());
    }

    /**
     * Enforce, with a budget that has room: a token limit that is reached still rejects, and the budget's caps ride
     * along as the role caps do.
     */
    @Test
    public void testTokenLimitRejectsAfterBudgetWithRoom() {
        stubInlineExecutor();
        Config config = budgetConfig(SpendingLimitMode.ENFORCE, "ORG/a");
        config.getRoles().get("role").getLimits().get("model").setMinute(10);
        ProxyContext context = userContext(config, List.of("role"), "alice");
        Model model = config.getModels().get("model");
        context.setDeployment(model);
        assertNull(rateLimiter.increase(model, BucketBuilder.buildInitiatorBucket(context), pricedUsage(), null, null,
                InterfaceType.OPENAI_CHAT_COMPLETIONS, null).cause());

        RateLimitResult result = rateLimiter.limitWithSpendCaps(context, model).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(LimitBreach.Kind.TOKENS, result.breach().kind());
        // the budget's one day window of 1000, not the role's day, week and month caps of 100
        assertEquals(List.of(CalendarPeriod.DAY), result.spendCaps().windows().stream().map(SpendCap::period).toList());
        assertEquals(0, new BigDecimal("1000").compareTo(result.spendCaps().reported().total()));
    }

    /**
     * A JWT caller's call to an application with the role cost limit used up: enforce lets it through, on both kinds
     * of route, and reports no caps; shadow and an API key caller keep the role cost limit.
     */
    @Test
    public void testRoleCostLimitOfApplicationCall() {
        stubInlineExecutor();
        Application application = new Application();
        application.setName("app");

        Config enforce = applicationBudgetConfig(SpendingLimitMode.ENFORCE);
        ProxyContext user = userContext(enforce, List.of("role"), "app-enforce");
        user.setDeployment(application);
        seedCost(user, "100");

        assertEquals(HttpStatus.OK, rateLimiter.limit(user, application).result().status());
        RateLimitResult withCaps = rateLimiter.limitWithSpendCaps(user, application).result();
        assertEquals(HttpStatus.OK, withCaps.status());
        assertNull(withCaps.spendCaps());

        Config shadow = applicationBudgetConfig(SpendingLimitMode.SHADOW);
        ProxyContext shadowUser = userContext(shadow, List.of("role"), "app-shadow");
        shadowUser.setDeployment(application);
        seedCost(shadowUser, "100");

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateLimiter.limit(shadowUser, application).result().status());

        Key key = new Key();
        key.setRole("role");
        key.setKey("app-key");
        key.setProject("app-key");
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setOriginalKey(key);
        ProxyContext apiKey = new ProxyContext(mockProxy(enforce), request, apiKeyData, null, "trace-id", "span-id", "01");
        apiKey.setDeployment(application);
        seedCost(apiKey, "100");

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateLimiter.limit(apiKey, application).result().status());
    }

    private static Config applicationBudgetConfig(SpendingLimitMode mode) {
        Config config = budgetConfig(mode, "ORG/a");
        Role role = config.getRoles().get("role");
        Limit limit = new Limit();
        limit.setMinute(100_000);
        limit.setDay(100_000);
        role.setLimits(Map.of("model", role.getLimits().get("model"), "app", limit));
        return config;
    }

    private static Config budgetConfig(SpendingLimitMode mode, String... assignmentIds) {
        Role role = new Role();
        Limit limit = new Limit();
        limit.setMinute(100_000);
        limit.setDay(100_000);
        role.setLimits(Map.of("model", limit));
        role.setCostLimit(costLimit("100"));
        Config config = new Config();
        config.setRoles(Map.of("role", role));
        Model model = model("model");
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        pricing.setCompletion(PricingRate.flat("0.002"));
        model.setPricing(pricing);
        config.setModels(Map.of("model", model));
        config.getSpendingLimits().setMode(mode);

        Map<String, Policy> policies = new HashMap<>();
        Map<String, PolicyAssignment> assignments = new HashMap<>();
        int priority = 1;
        for (String id : assignmentIds) {
            Policy policy = new Policy();
            policy.setPriority(priority++);
            policy.setKind(PolicyKind.BUDGET);
            policy.setQuantity(PolicyQuantity.COST);
            policy.setObject(PolicyObjectSet.all());
            PolicyAmounts cost = new PolicyAmounts();
            cost.setDay(new BigDecimal("1000"));
            policy.setCost(cost);
            String name = id.replace('/', '-');
            policies.put(name, policy);
            PolicySubjectRule rule = new PolicySubjectRule();
            rule.setSource("roles");
            rule.setFunction(PolicySubjectRule.Function.EQUAL);
            rule.setTargets(List.of("role"));
            PolicyAssignment assignment = new PolicyAssignment();
            assignment.setPolicy(name);
            assignment.setSubject(List.of(rule));
            assignments.put(id, assignment);
        }
        config.setCostObjectIndex(CostObjectIndex.build(policies, assignments, Map.of()));
        return config;
    }

    private static TokenUsage pricedUsage() {
        TokenUsage usage = new TokenUsage();
        usage.setPromptTokens(1000);
        usage.setCompletionTokens(2000);
        usage.setTotalTokens(3000);
        return usage;
    }

    private static Map<String, Long> countRoundTrips(ResourceService resourceSpy, BlobStorage blobSpy) {
        Map<String, Long> calls = new TreeMap<>();
        for (Invocation invocation : mockingDetails(resourceSpy).getInvocations()) {
            String name = invocation.getMethod().getName();
            if (Set.of("getResource", "listResources", "computeResource", "computeResourceWithoutLock").contains(name)) {
                calls.merge(name, 1L, Long::sum);
            }
        }
        for (Invocation invocation : mockingDetails(blobSpy).getInvocations()) {
            if (invocation.getMethod().getName().equals("list")) {
                calls.merge("blob.list", 1L, Long::sum);
            }
        }
        return calls;
    }

    private ProxyContext spendCapContext(String dayCap) {
        Config config = new Config();
        Role role = new Role();
        Limit limit = new Limit();
        limit.setMinute(1000);
        limit.setDay(1000);
        limit.setWeek(1000);
        limit.setMonth(1000);
        role.setLimits(Map.of("model", limit));
        CostLimit costLimit = new CostLimit();
        costLimit.setDay(new BigDecimal(dayCap));
        role.setCostLimit(costLimit);
        config.setRoles(Map.of("role", role));
        stubInlineExecutor();
        return userContext(config, List.of("role"));
    }

    private void seedCost(ProxyContext proxyContext, String cost) {
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        CostRateLimit costs = new CostRateLimit();
        costs.add(System.currentTimeMillis(), new RateLimitSchedule(), new BigDecimal(cost));
        resourceService.computeResource(
                ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, "costs"),
                json -> ProxyUtil.convertToString(costs));
    }

    private void seedRecord(ProxyContext proxyContext, String path, String json) {
        String bucket = BucketBuilder.buildInitiatorBucket(proxyContext);
        resourceService.computeResource(ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, bucket, bucket, path), ignore -> json);
    }

    private static String tokensOver(long tokens) {
        TokenRateLimit limit = new TokenRateLimit();
        limit.add(System.currentTimeMillis(), new RateLimitSchedule(), tokens);
        return ProxyUtil.convertToString(limit);
    }

    private ProxyContext userContext(Config config, List<String> roles) {
        ExtractedClaims claims = new ExtractedClaims("sub", roles, "user-hash",
                ProxyUtil.MAPPER.createObjectNode(), null, null, null);
        return new ProxyContext(mockProxy(config), request, new ApiKeyData(), claims, "trace-id", "span-id", "01");
    }

    // a caller of their own, so the records one case writes are not read by another
    private ProxyContext userContext(Config config, List<String> roles, String userId) {
        ExtractedClaims claims = new ExtractedClaims(userId, roles, userId + "-hash",
                ProxyUtil.MAPPER.createObjectNode(), null, null, null);
        return new ProxyContext(mockProxy(config), request, new ApiKeyData(), claims, "trace-id", "span-id", "01");
    }

    // priced, so the cost limit applies to it
    private static Model model(String name) {
        Model model = unpricedModel(name);
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        model.setPricing(pricing);
        return model;
    }

    private static Model unpricedModel(String name) {
        Model model = new Model();
        model.setName(name);
        return model;
    }

    private static CostLimit costLimit(String perWindow) {
        CostLimit costLimit = new CostLimit();
        costLimit.setMinute(new BigDecimal(perWindow));
        costLimit.setDay(new BigDecimal(perWindow));
        costLimit.setWeek(new BigDecimal(perWindow));
        costLimit.setMonth(new BigDecimal(perWindow));
        return costLimit;
    }

    @SuppressWarnings("unchecked")
    private void stubInlineExecutor() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
    }

    // as the real executor does, a task that throws gives a failed future rather than throwing at submit
    @SuppressWarnings("unchecked")
    private void stubInlineExecutorReturningFailures() {
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            try {
                return Future.succeededFuture(callable.call());
            } catch (Exception e) {
                return Future.failedFuture(e);
            }
        });
    }

}
