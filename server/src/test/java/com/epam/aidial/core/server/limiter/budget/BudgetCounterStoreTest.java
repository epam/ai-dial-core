package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.config.policy.PolicyKind;
import com.epam.aidial.core.server.FileUtil;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.blobstore.Storage;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.service.TimerService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;
import org.redisson.config.ConfigSupport;
import redis.embedded.RedisServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class BudgetCounterStoreTest {

    private static final String COST_OBJECT = "projA";
    private static final RateLimitSchedule SCHEDULE = new RateLimitSchedule();
    private static final long DAY1 = Instant.parse("2026-11-03T10:00:00Z").toEpochMilli();
    private static final long DAY2 = Instant.parse("2026-11-04T10:00:00Z").toEpochMilli();
    private static final long NEXT_MONTH = Instant.parse("2026-12-03T10:00:00Z").toEpochMilli();

    private static RedisServer redisServer;
    private static RedissonClient redissonClient;

    private BlobStorage blobStorage;
    private Path testDir;
    private BudgetCounterStore store;
    private ResourceService resourceService;

    @BeforeAll
    static void beforeAll() throws IOException {
        redisServer = RedisServer.newRedisServer()
                .port(16371)
                .bind("127.0.0.1")
                .setting("maxmemory 16M")
                .setting("maxmemory-policy volatile-lfu")
                .build();
        redisServer.start();
        org.redisson.config.Config redisClientConfig = new ConfigSupport().fromYAML("""
                {
                  "singleServerConfig": {
                     "address": "redis://localhost:16371"
                  }
                }
                """, org.redisson.config.Config.class);
        redissonClient = Redisson.create(redisClientConfig);
    }

    @AfterAll
    static void afterAll() throws IOException {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (redisServer != null) {
            redisServer.stop();
        }
    }

    @BeforeEach
    void beforeEach() throws IOException {
        RKeys keys = redissonClient.getKeys();
        for (String key : keys.getKeys()) {
            keys.delete(key);
        }

        testDir = FileUtil.baseTestPath(BudgetCounterStoreTest.class);
        FileUtil.deleteDir(testDir);
        FileUtil.createDir(testDir.resolve("test"));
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

        ResourceService.Settings settings = new ResourceService.Settings(64 * 1048576, 1048576, 60000, 120000, 4096, 300000, 256);
        resourceService = new ResourceService(mock(TimerService.class), redissonClient, blobStorage,
                new LockService(redissonClient, null), settings, null);
        AsyncTaskExecutor taskExecutor = mock(AsyncTaskExecutor.class);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        store = new BudgetCounterStore(taskExecutor, resourceService);
    }

    @AfterEach
    void afterEach() {
        if (blobStorage != null) {
            blobStorage.close();
        }
        FileUtil.deleteDir(testDir);
    }

    @Test
    void testEmptyStoreCountsZero() {
        BudgetUsage usage = load(instance("projA/g1"), "alice", DAY1);

        assertEquals(0, BigDecimal.ZERO.compareTo(usage.day()));
        assertEquals(0, BigDecimal.ZERO.compareTo(usage.month()));
        assertEquals(Instant.parse("2026-11-04T00:00:00Z").toEpochMilli(), usage.dayResetsAt());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilli(), usage.monthResetsAt());
    }

    @Test
    void testChargesAccumulateAcrossModels() {
        BudgetInstance instance = instance("projA/g1");

        charge(instance, "alice", "gpt", "1.50", DAY1);
        charge(instance, "alice", "claude", "2.25", DAY1);
        charge(instance, "alice", "gpt", "0.25", DAY1);

        BudgetUsage usage = load(instance, "alice", DAY1);
        assertEquals(0, new BigDecimal("4.00").compareTo(usage.day()));
        assertEquals(0, new BigDecimal("4.00").compareTo(usage.month()));
    }

    @Test
    void testCountersAreKeptPerUserAndInstance() {
        BudgetInstance first = instance("projA/g1");
        BudgetInstance second = instance("projA/g2");

        charge(first, "alice", "gpt", "1", DAY1);
        charge(first, "bob", "gpt", "10", DAY1);

        assertEquals(0, BigDecimal.ONE.compareTo(load(first, "alice", DAY1).day()));
        assertEquals(0, BigDecimal.TEN.compareTo(load(first, "bob", DAY1).day()));
        assertEquals(0, BigDecimal.ZERO.compareTo(load(second, "alice", DAY1).day()));
    }

    @Test
    void testStaleDayCountsZeroAndMonthSurvives() {
        // trace 11
        BudgetInstance instance = instance("projA/g1");
        charge(instance, "alice", "gpt", "3", DAY1);

        BudgetUsage nextDay = load(instance, "alice", DAY2);
        assertEquals(0, BigDecimal.ZERO.compareTo(nextDay.day()));
        assertEquals(0, new BigDecimal("3").compareTo(nextDay.month()));

        BudgetUsage nextMonth = load(instance, "alice", NEXT_MONTH);
        assertEquals(0, BigDecimal.ZERO.compareTo(nextMonth.day()));
        assertEquals(0, BigDecimal.ZERO.compareTo(nextMonth.month()));
    }

    @Test
    void testChargeRollsStaleWindowsOver() {
        BudgetInstance instance = instance("projA/g1");
        charge(instance, "alice", "gpt", "3", DAY1);

        charge(instance, "alice", "gpt", "2", DAY2);

        BudgetUsage usage = load(instance, "alice", DAY2);
        assertEquals(0, new BigDecimal("2").compareTo(usage.day()));
        assertEquals(0, new BigDecimal("5").compareTo(usage.month()));
    }

    @Test
    void testUpdateKeepsCounterAndRegrantStartsAtZero() {
        BudgetInstance original = instance("projA/g1");
        charge(original, "alice", "gpt", "4", DAY1);

        // an update of the policy keeps the instance id
        BudgetInstance updated = new BudgetInstance("projA/g1", "p", new Policy(), null, null);
        assertEquals(0, new BigDecimal("4").compareTo(load(updated, "alice", DAY1).day()));

        // a re-grant gets a new id
        assertEquals(0, BigDecimal.ZERO.compareTo(load(instance("projA/g1-regrant"), "alice", DAY1).day()));
    }

    @Test
    void testOverLimitChargeIsRecordedInFull() {
        BudgetInstance instance = instance("projA/g1");

        charge(instance, "alice", "gpt", "1000000", DAY1);

        assertEquals(0, new BigDecimal("1000000").compareTo(load(instance, "alice", DAY1).day()));
    }

    @Test
    void testNonPositiveChargeIsIgnored() {
        BudgetInstance instance = instance("projA/g1");

        charge(instance, "alice", "gpt", "0", DAY1);
        charge(instance, "alice", "gpt", "-5", DAY1);
        store.charge(COST_OBJECT, instance, "alice", null, "gpt", null, DAY1, SCHEDULE);

        assertEquals(0, BigDecimal.ZERO.compareTo(load(instance, "alice", DAY1).day()));
    }

    @Test
    void testPercentInUserIdIsStoredOnceEncoded() {
        BudgetInstance instance = instance("projA/g1");

        charge(instance, "50%25", "gpt", "1", DAY1);
        charge(instance, "50%", "gpt", "2", DAY1);

        assertEquals(0, BigDecimal.ONE.compareTo(load(instance, "50%25", DAY1).day()));
        assertEquals(0, new BigDecimal("2").compareTo(load(instance, "50%", DAY1).day()));
    }

    @Test
    void testUserIdAndModelWithSpecialCharactersAreStored() {
        BudgetInstance instance = instance("projA/g1");

        charge(instance, "a@b.com", "claude-opus-4-8[1m]", "1", DAY1);

        assertEquals(0, BigDecimal.ONE.compareTo(load(instance, "a@b.com", DAY1).day()));
    }

    @Test
    void testUnstorableUserIdIsRejected() {
        BudgetInstance instance = instance("projA/g1");

        assertThrows(IllegalArgumentException.class, () -> load(instance, "a/b", DAY1));
        assertThrows(IllegalArgumentException.class, () -> load(instance, "a\"b", DAY1));
        assertThrows(IllegalArgumentException.class, () -> charge(instance, "a{b}", "gpt", "1", DAY1));
    }

    @Test
    void testOverLongUserIdIsRejected() {
        BudgetInstance instance = instance("projA/g1");
        String userId = "u".repeat(1000);

        assertThrows(IllegalArgumentException.class, () -> load(instance, userId, DAY1));
        assertThrows(IllegalArgumentException.class, () -> charge(instance, userId, "gpt", "1", DAY1));
    }

    @Test
    void testPoolIsSharedByEverySubject() {
        BudgetInstance pool = instance("projA/g1", List.of());

        charge(pool, "alice", null, "gpt", "1", DAY1);
        charge(pool, "bob", null, "claude", "2", DAY1);

        assertEquals(0, new BigDecimal("3").compareTo(load(pool, "carol", null, DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/_/gpt/costs"));
        assertTrue(hasRow("projA/budgets/g1/_/claude/costs"));
    }

    @Test
    void testSubjectCalledUnderscoreDoesNotShareThePool() {
        BudgetInstance perSubject = instance("projA/g1", List.of("subject"));
        BudgetInstance pool = instance("projA/g2", List.of());

        charge(perSubject, "_", null, "gpt", "1", DAY1);
        charge(pool, "alice", null, "gpt", "5", DAY1);

        assertEquals(0, BigDecimal.ONE.compareTo(load(perSubject, "_", null, DAY1).day()));
        assertEquals(0, new BigDecimal("5").compareTo(load(pool, "alice", null, DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/%5F/gpt/costs"));
        assertFalse(hasRow("projA/budgets/g1/_/gpt/costs"));
    }

    @Test
    void testKeyAndUserSpelledLikeItDoNotShareRows() {
        BudgetInstance perSubject = instance("projA/g1", List.of("subject"));
        String keySubject = BudgetCaller.ofKey("keys/platform/x", List.of()).resolveSubjectId();
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode().put("sub", "key:x");
        String userSubject = BudgetCaller.ofClaims(new ExtractedClaims("key:x", List.of(), "hash", claims, null, "x", null))
                .resolveSubjectId();

        charge(perSubject, keySubject, null, "gpt", "1", DAY1);
        charge(perSubject, userSubject, null, "gpt", "5", DAY1);

        assertEquals("key:x", keySubject);
        assertEquals(0, BigDecimal.ONE.compareTo(load(perSubject, keySubject, null, DAY1).day()));
        assertEquals(0, new BigDecimal("5").compareTo(load(perSubject, userSubject, null, DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/key:x/gpt/costs"));
    }

    @Test
    void testRaiseNeverLowersAndCountsNothingTwice() {
        BudgetInstance perSubject = instance("projA/g1", List.of("subject"));
        charge(perSubject, "key:k", null, "gpt", "2", DAY1);

        store.raiseBlocking(COST_OBJECT, perSubject, "key:k", "gpt", new BigDecimal("5"), new BigDecimal("40"), DAY1, SCHEDULE);
        store.raiseBlocking(COST_OBJECT, perSubject, "key:k", "gpt", new BigDecimal("5"), new BigDecimal("40"), DAY1, SCHEDULE);
        store.raiseBlocking(COST_OBJECT, perSubject, "key:k", "gpt", new BigDecimal("1"), new BigDecimal("1"), DAY1, SCHEDULE);

        BudgetUsage usage = load(perSubject, "key:k", null, DAY1);
        assertEquals(0, new BigDecimal("5").compareTo(usage.day()));
        assertEquals(0, new BigDecimal("40").compareTo(usage.month()));
    }

    @Test
    void testObjectSliceIgnoresTheModel() {
        BudgetInstance perObject = instance("projA/g1", List.of("object"));

        charge(perObject, "alice", "strong", "gpt", "1", DAY1);
        charge(perObject, "bob", "strong", "claude", "2", DAY1);
        charge(perObject, "bob", "medium", "claude", "10", DAY1);

        assertEquals(0, new BigDecimal("3").compareTo(load(perObject, "carol", "strong", DAY1).day()));
        assertEquals(0, BigDecimal.TEN.compareTo(load(perObject, "carol", "medium", DAY1).day()));
        assertEquals(0, BigDecimal.ZERO.compareTo(load(perObject, "carol", "weak", DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/_/strong/gpt/costs"));
    }

    @Test
    void testSubjectAndObjectSlicesAreKeptApart() {
        BudgetInstance both = instance("projA/g1", List.of("subject", "object"));

        charge(both, "alice", "strong", "gpt", "1", DAY1);
        charge(both, "alice", "medium", "gpt", "2", DAY1);
        charge(both, "bob", "strong", "gpt", "4", DAY1);

        assertEquals(0, BigDecimal.ONE.compareTo(load(both, "alice", "strong", DAY1).day()));
        assertEquals(0, new BigDecimal("2").compareTo(load(both, "alice", "medium", DAY1).day()));
        assertEquals(0, new BigDecimal("4").compareTo(load(both, "bob", "strong", DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/alice/strong/gpt/costs"));
    }

    @Test
    void testObjectIsIgnoredWhenPerHasNone() {
        BudgetInstance perSubject = instance("projA/g1", List.of("subject"));

        charge(perSubject, "alice", "strong", "gpt", "1", DAY1);
        charge(perSubject, "alice", "medium", "gpt", "2", DAY1);

        assertEquals(0, new BigDecimal("3").compareTo(load(perSubject, "alice", "weak", DAY1).day()));
        assertTrue(hasRow("projA/budgets/g1/alice/gpt/costs"));
    }

    @Test
    void testRowsOfAnEarlierPerAreNotCounted() {
        charge(instance("projA/g1", List.of("object")), "alice", "strong", "gpt", "7", DAY1);
        BudgetInstance pool = instance("projA/g1", List.of());

        assertEquals(0, BigDecimal.ZERO.compareTo(load(pool, "alice", null, DAY1).day()));

        charge(pool, "alice", null, "gpt", "1", DAY1);
        assertEquals(0, BigDecimal.ONE.compareTo(load(pool, "alice", null, DAY1).day()));
    }

    @Test
    void testSlicesListEveryObjectThatSpentOrIsNamed() {
        BudgetInstance both = instance("projA/g1", List.of("subject", "object"));
        charge(both, "alice", "strong", "gpt", "1", DAY1);
        charge(both, "alice", "strong", "claude", "2", DAY1);
        charge(both, "alice", "stale", "gpt", "9", DAY1);
        charge(both, "bob", "strong", "gpt", "4", DAY1);

        Map<String, BudgetUsage> named = store.loadSlicesBlocking(COST_OBJECT, both, "alice", List.of("strong", "medium"), DAY1, SCHEDULE);
        Map<String, BudgetUsage> all = store.loadSlicesBlocking(COST_OBJECT, both, "alice", null, DAY1, SCHEDULE);

        assertEquals(List.of("medium", "strong"), List.copyOf(named.keySet()));
        assertEquals(0, new BigDecimal("3").compareTo(named.get("strong").day()));
        assertEquals(0, BigDecimal.ZERO.compareTo(named.get("medium").day()));
        assertEquals(List.of("stale", "strong"), List.copyOf(all.keySet()));
        assertEquals(0, new BigDecimal("9").compareTo(all.get("stale").day()));
    }

    private boolean hasRow(String path) {
        return resourceService.hasResource(ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path));
    }

    private BudgetUsage load(BudgetInstance instance, String userId, long timestamp) {
        return load(instance, userId, null, timestamp);
    }

    private BudgetUsage load(BudgetInstance instance, String userId, String object, long timestamp) {
        return store.load(COST_OBJECT, instance, userId, object, timestamp, SCHEDULE).result();
    }

    private void charge(BudgetInstance instance, String userId, String model, String cost, long timestamp) {
        charge(instance, userId, null, model, cost, timestamp);
    }

    private void charge(BudgetInstance instance, String userId, String object, String model, String cost, long timestamp) {
        store.charge(COST_OBJECT, instance, userId, object, model, new BigDecimal(cost), timestamp, SCHEDULE);
    }

    private static BudgetInstance instance(String id, List<String> per) {
        Policy policy = new Policy();
        policy.setPer(per);
        return new BudgetInstance(id, "p", policy, null, null);
    }

    private static BudgetInstance instance(String id) {
        return new BudgetInstance(id, "p", new Policy(), null, null);
    }

    private static BudgetInstance cap(String id, String attachedTo, List<String> per) {
        Policy policy = new Policy();
        policy.setKind(PolicyKind.CAP);
        policy.setPer(per);
        PolicyAssignment assignment = null;
        if (!id.equals("company")) {
            assignment = new PolicyAssignment();
            assignment.setAttachedTo(attachedTo);
        }
        return new BudgetInstance(id, "p", policy, assignment, null);
    }

    private void chargeCap(BudgetInstance cap, String userId, String object, String cost, long timestamp) {
        store.chargeCap(cap, userId, object, new BigDecimal(cost), timestamp, SCHEDULE);
    }

    private BudgetUsage loadCap(BudgetInstance cap, String userId, String object, long timestamp) {
        return store.loadCap(cap, userId, object, timestamp, SCHEDULE).result();
    }

    @Test
    void testAttachedCapRowSitsUnderItsHost() {
        BudgetInstance cap = cap("projA/opus-cap", "projA/pool", List.of("subject"));

        chargeCap(cap, "alice", null, "0.5", DAY1);

        assertTrue(hasRow("projA/budgets/pool/caps/opus-cap/alice/costs"));
        assertEquals(new BigDecimal("0.5"), loadCap(cap, "alice", null, DAY1).day());
        assertEquals(BigDecimal.ZERO, loadCap(cap, "bob", null, DAY1).day());
    }

    @Test
    void testBlockingCapLoadReadsTheSliceOfTheCaller() {
        BudgetInstance cap = cap("projA/ceiling", null, List.of("subject"));
        chargeCap(cap, "alice", null, "0.5", DAY1);

        assertEquals(new BigDecimal("0.5"), store.loadCapBlocking(cap, "alice", null, DAY1, SCHEDULE).day());
        assertEquals(BigDecimal.ZERO, store.loadCapBlocking(cap, "bob", null, DAY1, SCHEDULE).day());
    }

    @Test
    void testCapSlicesListEveryNamedObjectAndEverySpentOne() {
        BudgetInstance cap = cap("projA/tier-cap", null, List.of("object"));
        chargeCap(cap, "alice", "strong", "1", DAY1);
        chargeCap(cap, "alice", "weak", "2", DAY1);

        Map<String, BudgetUsage> named = store.loadCapSlicesBlocking(cap, "alice", List.of("strong", "medium"), DAY1, SCHEDULE);
        Map<String, BudgetUsage> all = store.loadCapSlicesBlocking(cap, "alice", null, DAY1, SCHEDULE);

        assertEquals(List.of("medium", "strong"), List.copyOf(named.keySet()));
        assertEquals(new BigDecimal("1"), named.get("strong").day());
        assertEquals(BigDecimal.ZERO, named.get("medium").day());
        assertEquals(List.of("strong", "weak"), List.copyOf(all.keySet()));
    }

    @Test
    void testCapSlicesOfOneSubjectDoNotIncludeAnother() {
        BudgetInstance cap = cap("projA/user-tier", null, List.of("subject", "object"));
        chargeCap(cap, "alice", "strong", "1", DAY1);
        chargeCap(cap, "bob", "strong", "5", DAY1);

        assertEquals(new BigDecimal("1"), store.loadCapSlicesBlocking(cap, "alice", null, DAY1, SCHEDULE).get("strong").day());
    }

    @Test
    void testStandaloneCapRowsFollowTheCostObjectAndTheShape() {
        chargeCap(cap("projA/ceiling", null, List.of()), "alice", null, "1", DAY1);
        chargeCap(cap("projA/tier-cap", null, List.of("object")), "alice", "strong", "1", DAY1);
        chargeCap(cap("projA/user-tier", null, List.of("subject", "object")), "alice", "strong", "1", DAY1);
        chargeCap(cap("company", null, List.of()), "alice", null, "1", DAY1);

        assertTrue(hasRow("projA/caps/ceiling/_/costs"));
        assertTrue(hasRow("projA/caps/tier-cap/_/strong/costs"));
        assertTrue(hasRow("projA/caps/user-tier/alice/strong/costs"));
        assertTrue(hasRow("caps/company/_/costs"));
    }

    @Test
    void testCapRowCountsEveryChargeOfTheSlice() {
        BudgetInstance pool = cap("projA/ceiling", null, List.of());

        chargeCap(pool, "alice", null, "0.5", DAY1);
        chargeCap(pool, "bob", null, "0.25", DAY1);

        assertEquals(new BigDecimal("0.75"), loadCap(pool, "carol", null, DAY1).day());
        assertEquals(BigDecimal.ZERO, loadCap(pool, "carol", null, DAY2).day());
        assertEquals(new BigDecimal("0.75"), loadCap(pool, "carol", null, DAY2).month());
    }

    @Test
    void testSubjectCalledCapsDoesNotShareCapsOfBudget() {
        BudgetInstance budget = instance("projA/pool");
        BudgetInstance cap = cap("projA/opus-cap", "projA/pool", List.of("subject"));

        charge(budget, "caps", "m", "1", DAY1);
        chargeCap(cap, "alice", null, "2", DAY1);

        assertTrue(hasRow("projA/budgets/pool/%63aps/m/costs"));
        assertEquals(new BigDecimal("1"), load(budget, "caps", DAY1).day());
        assertEquals(BigDecimal.ZERO, load(budget, "alice", DAY1).day());
        assertEquals(new BigDecimal("2"), loadCap(cap, "alice", null, DAY1).day());
    }

    @Test
    void testCapChargeOverItsAmountIsRecordedInFull() {
        BudgetInstance cap = cap("projA/ceiling", null, List.of());

        chargeCap(cap, "alice", null, "499", DAY1);
        chargeCap(cap, "alice", null, "2", DAY1);

        assertEquals(new BigDecimal("501"), loadCap(cap, "alice", null, DAY1).day());
    }

    @Test
    void testNonPositiveCapChargeIsIgnored() {
        BudgetInstance cap = cap("projA/ceiling", null, List.of());

        chargeCap(cap, "alice", null, "0", DAY1);

        assertFalse(hasRow("projA/caps/ceiling/_/costs"));
    }

    private static AsyncTaskExecutor inlineExecutor() {
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        when(executor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        return executor;
    }

    private static long calls(ResourceService service, String method) {
        return mockingDetails(service).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals(method)).count();
    }

    @Test
    void testCapIsReadWithoutListingAndChargedWithOneUpdate() {
        ResourceService counted = spy(resourceService);
        BudgetCounterStore countingStore = new BudgetCounterStore(inlineExecutor(), counted);
        BudgetInstance cap = cap("projA/opus-cap", "projA/pool", List.of("subject"));
        countingStore.chargeCap(cap, "alice", null, BigDecimal.ONE, DAY1, SCHEDULE).result();
        assertTrue(calls(counted, "computeResource") > 0);
        assertEquals(0, calls(counted, "listResources"));
        clearInvocations(counted);

        countingStore.loadCap(cap, "alice", null, DAY1, SCHEDULE).result();

        assertEquals(0, calls(counted, "listResources"));
        assertTrue(calls(counted, "getResource") > 0);

        countingStore.load(COST_OBJECT, instance("projA/pool"), "alice", null, DAY1, SCHEDULE).result();

        assertEquals(1, calls(counted, "listResources"));
    }
}
