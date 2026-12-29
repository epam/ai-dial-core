package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.KeyBudget;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Pricing;
import com.epam.aidial.core.config.PricingRate;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.config.SpendingLimitMode;
import com.epam.aidial.core.config.SpendingLimits;
import com.epam.aidial.core.config.ToolSet;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAmounts;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.config.policy.PolicyKind;
import com.epam.aidial.core.config.policy.PolicyObjectSet;
import com.epam.aidial.core.config.policy.PolicyQuantity;
import com.epam.aidial.core.config.policy.PolicySubjectRule;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.RateLimitResult;
import com.epam.aidial.core.server.limiter.SpendCap;
import com.epam.aidial.core.server.limiter.SpendCaps;
import com.epam.aidial.core.server.limiter.SpendReadException;
import com.epam.aidial.core.server.limiter.SpendingRefusal;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BudgetEnforcerTest {

    private static final long NOW = Instant.parse("2026-11-03T10:00:00Z").toEpochMilli();
    private static final long DAY_RESET = Instant.parse("2026-11-04T00:00:00Z").toEpochMilli();
    private static final long MONTH_RESET = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
    private static final RateLimitSchedule SCHEDULE = new RateLimitSchedule();
    private static final String TWO_POW_53 = "9007199254740992";

    private BudgetCounterStore store;
    private DefaultBudgetService defaultBudgets;
    private BudgetEnforcer enforcer;
    private Config config;
    private ProxyContext context;
    private Model model;

    @BeforeEach
    void setUp() {
        store = mock(BudgetCounterStore.class);
        defaultBudgets = mock(DefaultBudgetService.class);
        AsyncTaskExecutor taskExecutor = mock(AsyncTaskExecutor.class);
        when(taskExecutor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> callable = invocation.getArgument(0);
            return Future.succeededFuture(callable.call());
        });
        enforcer = new BudgetEnforcer(store, defaultBudgets, taskExecutor);
        config = new Config();
        config.getSpendingLimits().setMode(SpendingLimitMode.ENFORCE);
        context = mock(ProxyContext.class);
        when(context.getConfig()).thenReturn(config);
        when(context.getExtractedClaims()).thenReturn(claims());
        model = new Model();
        model.setName("gpt");
        // priced, so a used-up budget refuses it
        Pricing pricing = new Pricing();
        pricing.setUnit("token");
        pricing.setPrompt(PricingRate.flat("0.001"));
        model.setPricing(pricing);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        when(context.getDeployment()).thenReturn(model);
    }

    @Test
    void testCoverageChainOfTierAliasThroughRouter() {
        deployments();
        incomingPath("strong", "r1", "claude-opus-vertex");

        assertEquals(List.of("strong", "r1", "claude-opus-vertex", "gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testCoverageChainStartsAfterApplication() {
        deployments();
        incomingPath("codemie", "strong", "r1", "claude-opus-vertex");

        assertEquals(List.of("strong", "r1", "claude-opus-vertex", "gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testCoverageChainStartsAfterApplicationResource() {
        deployments();
        incomingPath("applications/bucket/app", "strong");

        assertEquals(List.of("strong", "gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testInterceptorInFrontOfTheModelBreaksTheChain() {
        deployments();
        incomingPath("strong", "r1", "claude-opus-vertex", "icpt");

        assertEquals(List.of("gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testToolsetBreaksTheChain() {
        deployments();
        incomingPath("strong", "tools");

        assertEquals(List.of("gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testCoverageChainOfRouterInProxyMode() {
        deployments();
        incomingPath("strong", "r2");

        assertEquals(List.of("strong", "r2", "gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testCoverageChainOfDirectCall() {
        deployments();

        assertEquals(List.of("gpt"), BudgetEnforcer.resolveCoverageChain(context));
    }

    @Test
    void testBudgetOfTheAliasPaysBeforeTheModelBudget() {
        deployments();
        incomingPath("strong", "r1", "claude-opus-vertex");
        Policy aliasBudget = policy(20, "5", null);
        aliasBudget.setObject(PolicyObjectSet.of(List.of("strong")));
        Policy modelBudget = policy(10, "5", null);
        modelBudget.setObject(PolicyObjectSet.of(List.of("gpt")));
        index(Map.of("alias-budget", aliasBudget, "model-budget", modelBudget),
                Map.of("ORG/a", assignment("alias-budget"), "ORG/b", assignment("model-budget")));
        usage("ORG/a", "0", "0");
        usage("ORG/b", "0", "0");

        assertEquals(RateLimitResult.SUCCESS, enforcer.check(context, model, NOW, SCHEDULE).result());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    private void deployments() {
        config.setApplications(Map.of("codemie", new Application()));
        config.setInterceptors(Map.of("icpt", new Interceptor()));
        config.setToolsets(Map.of("tools", new ToolSet()));
        config.setRouters(Map.of("r1", new Router(), "r2", new Router()));
    }

    private void incomingPath(String... names) {
        ApiKeyData incoming = new ApiKeyData();
        incoming.setPerRequestKey("per-request-key");
        incoming.setExecutionPath(List.of(names));
        when(context.getApiKeyData()).thenReturn(incoming);
    }

    @Test
    void testFirstBudgetWithRoomPaysAndFallsThrough() {
        // traces 1 and 2
        index(Map.of("first", policy(1, "1", null), "second", policy(2, "5", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/a", "1", "1");
        usage("ORG/b", "0", "0");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/b", "ORG", "alice");
    }

    @Test
    void testEveryWindowOfTheBudgetMustHaveRoom() {
        index(Map.of("p", policy(1, "10", "20")), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "1", "20");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.BUDGET_EXHAUSTED, result.refusal());
    }

    @Test
    void testAllDryRejectsWithRetryAfterOfTheEarliestBudgetToRecover() {
        // trace 4
        index(Map.of("first", policy(1, "1", "5"), "second", policy(2, "1", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/a", "1", "5");
        usage("ORG/b", "2", "2");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        // the first budget needs its month to reset, the second only its day
        assertEquals((DAY_RESET - NOW) / 1000, result.replyAfterSeconds());
        assertTrue(MONTH_RESET > DAY_RESET);
    }

    @Test
    void testModelOutsideEveryBudgetHasNoBudget() {
        // trace 3
        Policy other = policy(1, "1", null);
        other.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", other), Map.of("ORG/a", assignment("p")));

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, result.status());
        assertEquals(SpendingRefusal.NO_BUDGET, result.refusal());
        assertEquals(-1, result.replyAfterSeconds());
        assertFalse(result.isClientRetryDisabled());
    }

    @Test
    void testProjectWithoutAssignmentHasNoBudget() {
        // trace 5
        when(context.getUserProject()).thenReturn("projA");
        index(Map.of("p", policy(1, "1", null)), Map.of("ORG/a", assignment("p")));

        assertEquals(HttpStatus.FORBIDDEN, enforcer.check(context, model, NOW, SCHEDULE).result().status());
    }

    @Test
    void testShadowNeverRejectsButStillPicksThePayer() {
        // trace 9
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        index(Map.of("p", policy(1, "1", null)), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "5", "5");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        config.setCostObjectIndex(CostObjectIndex.EMPTY);
        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
    }

    @Test
    void testShadowPayerIsSetWhenThereIsRoom() {
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        index(Map.of("p", policy(1, "1", null)), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "0", "0");

        enforcer.check(context, model, NOW, SCHEDULE).result();

        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    @Test
    void testBudgetOfAnotherQuantityIsSkipped() {
        Policy tokens = policy(1, "1", null);
        tokens.setQuantity(PolicyQuantity.TOKENS);
        index(Map.of("p", tokens), Map.of("ORG/a", assignment("p")));

        assertEquals(HttpStatus.FORBIDDEN, enforcer.check(context, model, NOW, SCHEDULE).result().status());
    }

    @Test
    void testCostObjectIsTheProjectOfTheCallOtherwiseTheConfiguredDefault() {
        // traces 6 and 14
        assertEquals("ORG", BudgetEnforcer.resolveCostObject(context));

        config.getSpendingLimits().setDefaultCostObject("PERSONAL");
        assertEquals("PERSONAL", BudgetEnforcer.resolveCostObject(context));

        Key key = new Key();
        key.setProject("keyProject");
        when(context.getKey()).thenReturn(key);
        assertEquals("keyProject", BudgetEnforcer.resolveCostObject(context));

        when(context.getUserProject()).thenReturn("jwtProject");
        assertEquals("jwtProject", BudgetEnforcer.resolveCostObject(context));

        when(context.getHeaderCostObject()).thenReturn("IMF");
        assertEquals("IMF", BudgetEnforcer.resolveCostObject(context));
    }

    @Test
    void testApplicability() {
        assertTrue(BudgetEnforcer.isApplicable(context, model));
        assertTrue(BudgetEnforcer.isEnforced(context, model));

        // trace 7: an API key caller has no claims
        when(context.getExtractedClaims()).thenReturn(null);
        assertFalse(BudgetEnforcer.isApplicable(context, model));
        when(context.getExtractedClaims()).thenReturn(claims());

        assertFalse(BudgetEnforcer.isApplicable(context, new Application()));

        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        assertTrue(BudgetEnforcer.isApplicable(context, model));
        assertFalse(BudgetEnforcer.isEnforced(context, model));

        // the mode does not change which calls budgets cover, only whether they are checked
        config.getSpendingLimits().setMode(SpendingLimitMode.OFF);
        assertTrue(BudgetEnforcer.isApplicable(context, model));
        assertFalse(BudgetEnforcer.isEnforced(context, model));
    }

    @Test
    void testChargeGoesToThePayersRowOfTheModel() {
        index(Map.of("p", policy(1, "1", null)), Map.of("ORG/a", assignment("p")));
        var instance = config.getCostObjectIndex().getInstances("ORG").get(0);
        BudgetPayer payer = new BudgetPayer("ORG", instance, "alice", "gpt");
        when(store.charge(any(), any(), any(), any(), any(), any(), anyLong(), any())).thenReturn(Future.succeededFuture());

        enforcer.charge(payer, "gpt", BigDecimal.TEN, NOW, SCHEDULE);

        verify(store).charge("ORG", instance, "alice", "gpt", "gpt", BigDecimal.TEN, NOW, SCHEDULE);
    }

    @Test
    void testDefaultSettingsAreOff() {
        assertEquals(SpendingLimitMode.OFF, new SpendingLimits().getMode());
        assertNull(context.getBudgetPayer());
    }

    @Test
    void testSpendCapsOfDayAndMonth() {
        index(Map.of("p", policy(1, "10", "20.5")), Map.of("ORG/a", assignment("p")));

        SpendCaps caps = BudgetEnforcer.toSpendCaps(onlyInstance(), budgetUsage("8.2", "8.2"));

        assertEquals(List.of(CalendarPeriod.DAY, CalendarPeriod.MONTH), caps.windows().stream().map(SpendCap::period).toList());
        assertEquals(CalendarPeriod.DAY, caps.reported().period());
        assertEquals(82, caps.reported().percent());
        assertEquals(DAY_RESET, caps.reported().resetsAtMillis());
        assertEquals(40, caps.findSecondary().percent());
        assertEquals(MONTH_RESET, caps.findSecondary().resetsAtMillis());
    }

    @Test
    void testSpendCapsLeaveOutAnUnsetWindow() {
        index(Map.of("p", policy(1, null, "100")), Map.of("ORG/a", assignment("p")));

        SpendCaps caps = BudgetEnforcer.toSpendCaps(onlyInstance(), budgetUsage("0", "30"));

        assertEquals(List.of(CalendarPeriod.MONTH), caps.windows().stream().map(SpendCap::period).toList());
        assertEquals(30, caps.reported().percent());
        assertNull(caps.findSecondary());
    }

    @Test
    void testSpendCapsLeaveOutHugeWindows() {
        index(Map.of("big", policy(1, TWO_POW_53, null), "mixed", policy(2, TWO_POW_53, "100")),
                Map.of("ORG/big", assignment("big"), "ORG/mixed", assignment("mixed")));
        BudgetInstance big = instance("ORG/big");
        BudgetInstance mixed = instance("ORG/mixed");

        assertEquals(SpendCaps.EMPTY, BudgetEnforcer.toSpendCaps(big, budgetUsage("1", "1")));
        assertFalse(BudgetEnforcer.hasLimitedWindow(big));
        assertEquals(List.of(CalendarPeriod.MONTH),
                BudgetEnforcer.toSpendCaps(mixed, budgetUsage("1", "1")).windows().stream().map(SpendCap::period).toList());
        assertTrue(BudgetEnforcer.hasLimitedWindow(mixed));
    }

    @Test
    void testSpendCapsReportTheExceededWindow() {
        index(Map.of("p", policy(1, "10", "100")), Map.of("ORG/a", assignment("p")));

        SpendCaps caps = BudgetEnforcer.toSpendCaps(onlyInstance(), budgetUsage("10", "50"));

        assertEquals(CalendarPeriod.DAY, caps.reported().period());
        assertTrue(caps.reported().isExceeded());
    }

    @Test
    void testWithSpendCapsReportsTheOneBudget() {
        index(Map.of("p", policy(1, "10", "20.5")), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "8.2", "8.2");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        assertEquals(CalendarPeriod.DAY, result.spendCaps().reported().period());
        assertEquals(82, result.spendCaps().reported().percent());
        assertEquals(40, result.spendCaps().findSecondary().percent());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    @Test
    void testWithSpendCapsReportsThePayerOfTwoBudgets() {
        Policy other = policy(2, "10", null);
        other.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("first", policy(1, "10", null), "other", other), Map.of("ORG/a", assignment("first"), "ORG/b", assignment("other")));
        usage("ORG/a", "1", "1");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        assertEquals(new SpendCap(CalendarPeriod.DAY, BigDecimal.ONE, BigDecimal.TEN, DAY_RESET), result.spendCaps().reported());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    @Test
    void testWithSpendCapsRejectsWithTheEarliestCap() {
        index(Map.of("first", policy(1, "1", "5"), "second", policy(2, "1", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/a", "1", "5");
        usage("ORG/b", "2", "2");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();
        RateLimitResult plain = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertNull(result.displayErrorMessage());
        SpendCap cap = result.spendCaps().reported();
        // the first budget needs its month to reset, the second only its day
        assertEquals(CalendarPeriod.DAY, cap.period());
        assertTrue(cap.isExceeded());
        assertEquals(DAY_RESET, cap.resetsAtMillis());
        assertEquals(Math.ceilDiv(cap.resetsAtMillis() - NOW, 1000L), plain.replyAfterSeconds());
    }

    @Test
    void testWithSpendCapsRejectsZeroCapWithoutReportingIt() {
        index(Map.of("p", policy(1, "0", null)), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "0", "0");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendCaps.EMPTY, result.spendCaps());
        assertEquals(Math.ceilDiv(DAY_RESET - NOW, 1000L), result.replyAfterSeconds());
    }

    @Test
    void testTieKeepsTheEarlierBudget() {
        long lastDayOfMonth = Instant.parse("2026-11-30T10:00:00Z").toEpochMilli();
        index(Map.of("first", policy(1, null, "20"), "second", policy(2, "10", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        // on the last day of a month the day and the month reset at the same instant
        when(store.load(eq("ORG"), eq(instance("ORG/a")), eq("alice"), any(), eq(lastDayOfMonth), any())).thenReturn(Future.succeededFuture(
                new BudgetUsage(BigDecimal.ZERO, new BigDecimal("20"), MONTH_RESET, MONTH_RESET)));
        when(store.load(eq("ORG"), eq(instance("ORG/b")), eq("alice"), any(), eq(lastDayOfMonth), any())).thenReturn(Future.succeededFuture(
                new BudgetUsage(new BigDecimal("10"), new BigDecimal("10"), MONTH_RESET, MONTH_RESET)));

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, lastDayOfMonth, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(CalendarPeriod.MONTH, result.spendCaps().reported().period());
    }

    @Test
    void testWithSpendCapsNoBudgetHasNoCaps() {
        Policy other = policy(1, "1", null);
        other.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", other), Map.of("ORG/a", assignment("p")));

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        // the Messages and Responses routes keep a 429 inside Core and answer their client in their own way
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.NO_BUDGET, result.refusal());
        assertTrue(result.isNoBudget());
        assertTrue(result.isClientRetryDisabled());
        assertNull(result.spendCaps());
        assertEquals(-1, result.replyAfterSeconds());
    }

    @Test
    void testWithSpendCapsWrapsFailedLoad() {
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p")));
        failLoad("ORG/a");

        Throwable error = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).cause();

        assertTrue(error instanceof SpendReadException, String.valueOf(error));
    }

    @Test
    void testWithSpendCapsDoesNotWrapForHugeBudgets() {
        index(Map.of("p", policy(1, TWO_POW_53, null)), Map.of("ORG/a", assignment("p")));
        failLoad("ORG/a");

        Throwable error = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).cause();

        assertTrue(error instanceof IllegalArgumentException, String.valueOf(error));
    }

    @Test
    void testCheckDoesNotWrapFailedLoad() {
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p")));
        failLoad("ORG/a");

        Throwable error = enforcer.check(context, model, NOW, SCHEDULE).cause();

        assertTrue(error instanceof IllegalArgumentException, String.valueOf(error));
    }

    @Test
    void testIsReadFromBudgets() {
        // no deployment: the usage endpoint
        assertTrue(BudgetEnforcer.isReadFromBudgets(context));
        when(context.getDeployment()).thenReturn(model);
        assertTrue(BudgetEnforcer.isReadFromBudgets(context));

        when(context.getDeployment()).thenReturn(new Application());
        assertFalse(BudgetEnforcer.isReadFromBudgets(context));
        when(context.getDeployment()).thenReturn(model);

        when(context.getExtractedClaims()).thenReturn(null);
        assertFalse(BudgetEnforcer.isReadFromBudgets(context));
        when(context.getExtractedClaims()).thenReturn(claims());

        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        assertFalse(BudgetEnforcer.isReadFromBudgets(context));
    }

    @Test
    void testReadSpendCapsOfTheOneBudget() {
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "8.2", "8.2");

        SpendCaps caps = enforcer.readSpendCaps(context, NOW, SCHEDULE).result();

        assertEquals(82, caps.reported().percent());
    }

    @Test
    void testReadSpendCapsReportsNothingForTwoBudgetsWithoutReading() {
        index(Map.of("first", policy(1, "10", null), "second", policy(2, "10", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));

        assertEquals(SpendCaps.EMPTY, enforcer.readSpendCaps(context, NOW, SCHEDULE).result());
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void testReadSpendCapsSkipsTheLoadForHugeBudgets() {
        index(Map.of("p", policy(1, TWO_POW_53, null)), Map.of("ORG/a", assignment("p")));

        assertEquals(SpendCaps.EMPTY, enforcer.readSpendCaps(context, NOW, SCHEDULE).result());
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void testReadSpendCapsPassesFailedLoadOn() {
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p")));
        failLoad("ORG/a");

        Throwable error = enforcer.readSpendCaps(context, NOW, SCHEDULE).cause();

        assertTrue(error instanceof IllegalArgumentException, String.valueOf(error));
    }

    @Test
    void testPayerOfBudgetKeptPerObjectCarriesTheMatchedObject() {
        Policy perObject = policy(1, "10", null);
        perObject.setPer(List.of("object"));
        index(Map.of("p", perObject), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "1", "1");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        assertEquals(1, result.spendCaps().windows().size());
        var captor = org.mockito.ArgumentCaptor.forClass(BudgetCheck.class);
        verify(context, org.mockito.Mockito.atLeastOnce()).setBudgetCheck(captor.capture());
        assertEquals("gpt", captor.getValue().payer().object());
        verify(store).load(eq("ORG"), eq(instance("ORG/a")), eq("alice"), eq("gpt"), eq(NOW), any());
    }

    @Test
    void testReadSpendCapsOfBudgetKeptPerObjectIsEmptyWithoutReading() {
        Policy perObject = policy(1, "10", null);
        perObject.setPer(List.of("subject", "object"));
        index(Map.of("p", perObject), Map.of("ORG/a", assignment("p")));

        assertEquals(SpendCaps.EMPTY, enforcer.readSpendCaps(context, NOW, SCHEDULE).result());
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
    }

    private void failLoad(String instanceId) {
        when(store.load(eq("ORG"), eq(instance(instanceId)), eq("alice"), any(), eq(NOW), any()))
                .thenReturn(Future.failedFuture(new IllegalArgumentException("not a counter")));
    }

    private BudgetInstance onlyInstance() {
        List<BudgetInstance> instances = config.getCostObjectIndex().getInstances("ORG");
        assertEquals(1, instances.size());
        return instances.get(0);
    }

    private BudgetInstance instance(String instanceId) {
        return config.getCostObjectIndex().getInstances("ORG").stream()
                .filter(candidate -> candidate.id().equals(instanceId)).findFirst().orElseThrow();
    }

    private static BudgetUsage budgetUsage(String day, String month) {
        return new BudgetUsage(new BigDecimal(day), new BigDecimal(month), DAY_RESET, MONTH_RESET);
    }

    @Test
    void testIndicatedBudgetPaysOverTheWalk() {
        index(Map.of("first", policy(1, "10", null), "second", policy(2, "10", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/b", "0", "0");
        when(context.getBudgetIndication()).thenReturn("ORG/b");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/b", "ORG", "alice");
        verify(defaultBudgets, never()).findDefault(any());
    }

    @Test
    void testIndicatedBudgetOfAnotherSubjectIsNotHeld() {
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p"), "ORG/b", assignmentFor("p", "bob")));

        when(context.getBudgetIndication()).thenReturn("ORG/b");
        RateLimitResult another = enforcer.check(context, model, NOW, SCHEDULE).result();
        when(context.getBudgetIndication()).thenReturn("ORG/missing");
        RateLimitResult missing = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, another.status());
        assertEquals(SpendingRefusal.NO_BUDGET, another.refusal());
        assertEquals("Budget ORG/b is not available to you", another.errorMessage());
        assertEquals("Budget ORG/missing is not available to you", missing.errorMessage());
    }

    @Test
    void testIndicatedBudgetThatDoesNotCoverTheCall() {
        deployments();
        incomingPath("strong");
        Policy claude = policy(1, "10", null);
        claude.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", claude, "all", policy(2, "10", null)), Map.of("ORG/a", assignment("p"), "ORG/b", assignment("all")));
        when(context.getBudgetIndication()).thenReturn("ORG/a");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, result.status());
        assertEquals(SpendingRefusal.BUDGET_NOT_APPLICABLE, result.refusal());
        assertEquals("Budget ORG/a does not cover strong", result.errorMessage());
        assertTrue(result.isNoBudget());
    }

    @Test
    void testIndicatedBudgetUsedUpIsNotReplacedByAnother() {
        index(Map.of("first", policy(1, "10", null), "second", policy(2, "1", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/b", "1", "1");
        when(context.getBudgetIndication()).thenReturn("ORG/b");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.BUDGET_EXHAUSTED, result.refusal());
        verify(store, never()).load(eq("ORG"), eq(instance("ORG/a")), any(), any(), anyLong(), any());
    }

    @Test
    void testDefaultBudgetPaysOverTheWalk() {
        index(Map.of("first", policy(1, "10", null), "second", policy(2, "10", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        usage("ORG/b", "0", "0");
        when(defaultBudgets.findDefault(context)).thenReturn(instance("ORG/b"));

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/b", "ORG", "alice");
    }

    @Test
    void testDefaultOnAnotherCostObjectIsNotInEffect() {
        index(Map.of("first", policy(1, "10", null), "edu", policy(2, "10", null)),
                Map.of("ORG/a", assignment("first"), "EDU/e1", assignment("edu")));
        usage("ORG/a", "0", "0");
        when(defaultBudgets.findDefault(context)).thenReturn(config.getCostObjectIndex().getInstances("EDU").getFirst());

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    @Test
    void testDefaultThatDoesNotCoverTheCallRefusesEvenWhenAnotherCovers() {
        Policy claude = policy(1, "10", null);
        claude.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", claude, "all", policy(2, "10", null)), Map.of("ORG/a", assignment("p"), "ORG/b", assignment("all")));
        when(defaultBudgets.findDefault(context)).thenReturn(instance("ORG/a"));

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, result.status());
        assertEquals(SpendingRefusal.DEFAULT_BUDGET_NOT_APPLICABLE, result.refusal());
        assertEquals("Your default budget ORG/a does not cover gpt. Indicate a budget with the X-DIAL-BUDGET header.", result.errorMessage());
    }

    @Test
    void testWalkTurnedOffAsksForAnIndication() {
        config.getSpendingLimits().setAutoBudgetSelection(false);
        index(Map.of("p", policy(1, "10", null)), Map.of("ORG/a", assignment("p")));

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, result.status());
        assertEquals(SpendingRefusal.NO_BUDGET, result.refusal());
        assertEquals("No budget is indicated for gpt. Indicate a budget with the X-DIAL-BUDGET header or set a default budget.",
                result.errorMessage());
    }

    @Test
    void testHeaderCostObjectReachesOnlyBudgetsNamingTheCaller() {
        when(context.getHeaderCostObject()).thenReturn("ORG");
        index(Map.of("team", policy(1, "10", null), "ticket", policy(2, "10", null)),
                Map.of("ORG/a", assignment("team"), "ORG/b", assignmentFor("ticket", "alice")));
        usage("ORG/b", "0", "0");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/b", "ORG", "alice");

        when(context.getBudgetIndication()).thenReturn("ORG/a");
        assertEquals(SpendingRefusal.NO_BUDGET, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());
    }

    @Test
    void testShadowLogsDefaultThatDoesNotCover() {
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        Policy claude = policy(1, "10", null);
        claude.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", claude), Map.of("ORG/a", assignment("p")));
        when(defaultBudgets.findDefault(context)).thenReturn(instance("ORG/a"));

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
    }

    @Test
    void testWithSpendCapsKeepsNotApplicableRefusalInsideCore() {
        Policy claude = policy(1, "10", null);
        claude.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", claude), Map.of("ORG/a", assignment("p")));
        when(context.getBudgetIndication()).thenReturn("ORG/a");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.BUDGET_NOT_APPLICABLE, result.refusal());
        assertTrue(result.isClientRetryDisabled());
    }

    @Test
    void testBoundKeyIsPaidOnlyByItsBinding() {
        Key key = keyCaller("IMF/apps");
        bindingIndex(key, Map.of("ORG/a", assignment("p")));
        BudgetInstance bound = config.getCostObjectIndex().getInstances("IMF").get(0);
        when(store.load(eq("IMF"), eq(bound), eq("key:imf-app"), any(), eq(NOW), any()))
                .thenReturn(Future.succeededFuture(new BudgetUsage(BigDecimal.ZERO, BigDecimal.ZERO, DAY_RESET, MONTH_RESET)));

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        ArgumentCaptorHolder.verifyPayer(context, "IMF/key:imf-app", "IMF", "key:imf-app");
    }

    @Test
    void testBoundKeyWithBudgetUsedUpDoesNotFallThrough() {
        Key key = keyCaller("IMF/apps");
        bindingIndex(key, Map.of());
        BudgetInstance bound = config.getCostObjectIndex().getInstances("IMF").get(0);
        when(store.load(eq("IMF"), eq(bound), any(), any(), eq(NOW), any()))
                .thenReturn(Future.succeededFuture(new BudgetUsage(new BigDecimal("5"), new BigDecimal("5"), DAY_RESET, MONTH_RESET)));

        assertEquals(SpendingRefusal.BUDGET_EXHAUSTED, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());
    }

    @Test
    void testWithdrawnBindingHasNoBudget() {
        Key key = keyCaller("IMF/gone");
        bindingIndex(key, Map.of());

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.FORBIDDEN, result.status());
        assertEquals(SpendingRefusal.NO_BUDGET, result.refusal());
        assertEquals("Budget IMF/key:imf-app bound to this key is withdrawn", result.errorMessage());
    }

    @Test
    void testBoundBudgetNotCoveringTheModel() {
        Key key = keyCaller("IMF/apps");
        Policy apps = policy(1, "1", null);
        apps.setObject(PolicyObjectSet.of(List.of("claude")));
        config.setKeys(Map.of(key.getId(), key));
        config.setCostObjectIndex(CostObjectIndex.build(Map.of("IMF/apps", apps), Map.of(), Map.of(), List.of(key)));

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(SpendingRefusal.BUDGET_NOT_APPLICABLE, result.refusal());
        assertEquals("Budget IMF/key:imf-app does not cover gpt", result.errorMessage());
    }

    @Test
    void testUnboundKeyIsWalkedOverItsProjectInShadow() {
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        Key key = keyCaller(null);
        key.setProject("ORG");
        PolicySubjectRule roles = new PolicySubjectRule();
        roles.setSource("roles");
        roles.setFunction(PolicySubjectRule.Function.CONTAIN);
        roles.setTargets(List.of("apps"));
        PolicyAssignment byRole = assignment("p");
        byRole.setSubject(List.of(roles));
        index(Map.of("p", policy(1, "5", null)), Map.of("ORG/a", byRole, "ORG/b", assignment("p")));
        BudgetInstance roleBudget = instance("ORG/a");
        when(store.load(eq("ORG"), eq(roleBudget), eq("key:imf-app"), any(), eq(NOW), any()))
                .thenReturn(Future.succeededFuture(new BudgetUsage(BigDecimal.ZERO, BigDecimal.ZERO, DAY_RESET, MONTH_RESET)));

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "key:imf-app");
    }

    @Test
    void testKeyApplicabilityByMode() {
        keyCaller("IMF/apps");

        assertTrue(BudgetEnforcer.isApplicable(context, model));
        assertTrue(BudgetEnforcer.isRoleCostLimitSkipped(context));
        assertTrue(BudgetEnforcer.isEnforced(context, model));

        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        assertTrue(BudgetEnforcer.isApplicable(context, model));
        assertFalse(BudgetEnforcer.isRoleCostLimitSkipped(context));

        config.getSpendingLimits().setMode(SpendingLimitMode.OFF);
        assertFalse(BudgetEnforcer.isApplicable(context, model));

        config.getSpendingLimits().setMode(SpendingLimitMode.ENFORCE);
        when(context.getKeyId()).thenReturn(null);
        assertFalse(BudgetEnforcer.isApplicable(context, model));
        assertFalse(BudgetEnforcer.isRoleCostLimitSkipped(context));
    }

    @Test
    void testUnpricedModelIsPaidByUsedUpBindingWithoutReadingIt() {
        Key key = keyCaller("IMF/apps");
        bindingIndex(key, Map.of());
        model.setPricing(null);

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(RateLimitResult.SUCCESS, result);
        ArgumentCaptorHolder.verifyPayer(context, "IMF/key:imf-app", "IMF", "key:imf-app");
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void testUnpricedModelWithSpendCapsReportsNone() {
        index(Map.of("p", policy(1, "1", null)), Map.of("ORG/a", assignment("p")));
        model.setPricing(null);

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.OK, result.status());
        assertEquals(SpendCaps.EMPTY, result.spendCaps());
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
    }

    @Test
    void testUnpricedModelIsPaidByTheFirstCandidate() {
        index(Map.of("first", policy(1, "1", null), "second", policy(2, "5", null)),
                Map.of("ORG/a", assignment("first"), "ORG/b", assignment("second")));
        model.setPricing(null);

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        ArgumentCaptorHolder.verifyPayer(context, "ORG/a", "ORG", "alice");
    }

    @Test
    void testUnpricedModelStillHasNoBudget() {
        Policy other = policy(1, "1", null);
        other.setObject(PolicyObjectSet.of(List.of("claude")));
        index(Map.of("p", other), Map.of("ORG/a", assignment("p")));
        model.setPricing(null);

        assertEquals(SpendingRefusal.NO_BUDGET, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());
    }

    @Test
    void testUnpricedModelStillNeedsCoverageByTheBinding() {
        Key key = keyCaller("IMF/apps");
        Policy apps = policy(1, "1", null);
        apps.setObject(PolicyObjectSet.of(List.of("claude")));
        config.setKeys(Map.of(key.getId(), key));
        config.setCostObjectIndex(CostObjectIndex.build(Map.of("IMF/apps", apps), Map.of(), Map.of(), List.of(key)));
        model.setPricing(null);

        assertEquals(SpendingRefusal.BUDGET_NOT_APPLICABLE, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());
    }

    @Test
    void testUnpricedModelSkipsStandaloneCaps() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        model.setPricing(null);

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());
        assertTrue(payer().caps().isEmpty());
        verify(store, never()).loadCap(any(), any(), any(), anyLong(), any());
    }

    /**
     * Makes the context a call of key {@code keys/platform/imf-app} with role {@code apps}, bound to the policy in
     * {@code IMF} when one is given.
     */
    private Key keyCaller(String boundPolicy) {
        Key key = new Key();
        key.setKey("imf-secret");
        key.setId("keys/platform/imf-app");
        key.setProject("platform-team");
        key.setRole("apps");
        if (boundPolicy != null) {
            KeyBudget budget = new KeyBudget();
            budget.setPolicy(boundPolicy);
            budget.setCostObject("IMF");
            key.setBudget(budget);
        }
        config.setKeys(Map.of(key.getId(), key));
        when(context.getExtractedClaims()).thenReturn(null);
        when(context.getKey()).thenReturn(key);
        when(context.getKeyId()).thenReturn(key.getId());
        when(context.getUserRoles()).thenReturn(List.of("apps"));
        return key;
    }

    /**
     * An index with the policy {@code IMF/apps}, the key's binding, and other assignments of a budget that would pay
     * anyone.
     */
    private void bindingIndex(Key key, Map<String, PolicyAssignment> others) {
        config.setCostObjectIndex(CostObjectIndex.build(Map.of("IMF/apps", policy(1, "5", null), "p", policy(0, "5", null)), others,
                Map.of(), List.of(key)));
    }

    private static PolicyAssignment assignmentFor(String policy, String sub) {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource("sub");
        rule.setFunction(PolicySubjectRule.Function.EQUAL);
        rule.setTargets(List.of(sub));
        PolicyAssignment assignment = new PolicyAssignment();
        assignment.setPolicy(policy);
        assignment.setSubject(List.of(rule));
        return assignment;
    }

    private void index(Map<String, Policy> policies, Map<String, PolicyAssignment> assignments) {
        config.setCostObjectIndex(CostObjectIndex.build(policies, assignments, Map.of()));
    }

    private void usage(String instanceId, String day, String month) {
        var instance = config.getCostObjectIndex().getInstances("ORG").stream()
                .filter(candidate -> candidate.id().equals(instanceId)).findFirst().orElseThrow();
        when(store.load(eq("ORG"), eq(instance), eq("alice"), any(), eq(NOW), any())).thenReturn(Future.succeededFuture(
                new BudgetUsage(new BigDecimal(day), new BigDecimal(month), DAY_RESET, MONTH_RESET)));
    }

    private static Policy policy(int priority, String day, String month) {
        Policy policy = new Policy();
        policy.setPriority(priority);
        policy.setKind(PolicyKind.BUDGET);
        policy.setQuantity(PolicyQuantity.COST);
        policy.setObject(PolicyObjectSet.all());
        PolicyAmounts cost = new PolicyAmounts();
        cost.setDay(day == null ? null : new BigDecimal(day));
        cost.setMonth(month == null ? null : new BigDecimal(month));
        policy.setCost(cost);
        return policy;
    }

    private static PolicyAssignment assignment(String policy) {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource("sub");
        rule.setFunction(PolicySubjectRule.Function.TRUE);
        PolicyAssignment assignment = new PolicyAssignment();
        assignment.setPolicy(policy);
        assignment.setSubject(List.of(rule));
        return assignment;
    }

    private static ExtractedClaims claims() {
        return new ExtractedClaims("alice", List.of("staff"), "hash", com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("sub", "alice"),
                null, "Alice", null);
    }

    private static final class ArgumentCaptorHolder {
        static void verifyPayer(ProxyContext context, String instanceId, String costObject, String userId) {
            var captor = org.mockito.ArgumentCaptor.forClass(BudgetCheck.class);
            verify(context, org.mockito.Mockito.atLeastOnce()).setBudgetCheck(captor.capture());
            BudgetPayer payer = captor.getValue().payer();
            assertEquals(instanceId, payer.instance().id());
            assertEquals(costObject, payer.costObject());
            assertEquals(userId, payer.userId());
        }
    }

    // caps

    private static Policy capPolicy(String day, String month, List<PolicySubjectRule> subject, String object) {
        Policy policy = policy(1, day, month);
        policy.setKind(PolicyKind.CAP);
        policy.setPriority(null);
        policy.setSubject(subject);
        policy.setObject(object == null ? PolicyObjectSet.all() : PolicyObjectSet.of(List.of(object)));
        return policy;
    }

    private static List<PolicySubjectRule> everyone() {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource("sub");
        rule.setFunction(PolicySubjectRule.Function.TRUE);
        return List.of(rule);
    }

    private static PolicyAssignment attachedCap(String policy, String host) {
        PolicyAssignment assignment = assignment(policy);
        assignment.setAttachedTo(host);
        return assignment;
    }

    private BudgetInstance cap(String id) {
        return Stream.concat(config.getCostObjectIndex().getInstances("ORG").stream(),
                        config.getCostObjectIndex().getUnscopedCaps().stream())
                .filter(candidate -> candidate.id().equals(id)).findFirst().orElseThrow();
    }

    private void capUsage(String id, String day, String month) {
        when(store.loadCap(eq(cap(id)), eq("alice"), any(), eq(NOW), any())).thenReturn(Future.succeededFuture(budgetUsage(day, month)));
    }

    private BudgetPayer payer() {
        var captor = org.mockito.ArgumentCaptor.forClass(BudgetCheck.class);
        verify(context, org.mockito.Mockito.atLeastOnce()).setBudgetCheck(captor.capture());
        return captor.getValue().payer();
    }

    @Test
    void testStandaloneCapRefusesBeforeAnyBudgetIsRead() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        capUsage("company", "5", "5");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.CAP_EXHAUSTED, result.refusal());
        assertEquals((DAY_RESET - NOW) / 1000, result.replyAfterSeconds());
        verify(store, never()).load(any(), any(), any(), any(), anyLong(), any());
        verify(defaultBudgets, never()).findDefault(any());
    }

    @Test
    void testStandaloneCapRefusesCallWithoutBudget() {
        index(Map.of("company", capPolicy("5", null, everyone(), null)), Map.of());
        capUsage("company", "5", "5");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(SpendingRefusal.CAP_EXHAUSTED, result.refusal());
    }

    @Test
    void testStandaloneCapRefusesIndicatedAndDefaultPayers() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        capUsage("company", "5", "5");
        usage("ORG/a", "0", "0");
        when(context.getBudgetIndication()).thenReturn("ORG/a");
        assertEquals(SpendingRefusal.CAP_EXHAUSTED, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());

        when(context.getBudgetIndication()).thenReturn(null);
        when(defaultBudgets.findDefault(context)).thenReturn(instance("ORG/a"));
        assertEquals(SpendingRefusal.CAP_EXHAUSTED, enforcer.check(context, model, NOW, SCHEDULE).result().refusal());
    }

    @Test
    void testStandaloneCapWithRoomIsChargedWithThePayer() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        capUsage("company", "4", "4");
        usage("ORG/a", "0", "0");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        assertEquals(List.of(new EffectiveCap(cap("company"), "gpt")), payer().caps());
    }

    @Test
    void testCapOutsideTheChainIsNeitherReadNorCharged() {
        index(Map.of("p", policy(1, "10", null), "claude-cap", capPolicy("5", null, everyone(), "claude")), Map.of("ORG/a", assignment("p")));
        usage("ORG/a", "0", "0");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        verify(store, never()).loadCap(any(), any(), any(), anyLong(), any());
        assertTrue(payer().caps().isEmpty());
    }

    @Test
    void testRetryAfterOfUsedUpCapsIsTheLatestReset() {
        index(Map.of("day-cap", capPolicy("5", null, everyone(), null), "month-cap", capPolicy(null, "50", everyone(), null)), Map.of());
        capUsage("day-cap", "5", "5");
        capUsage("month-cap", "5", "50");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals((MONTH_RESET - NOW) / 1000, result.replyAfterSeconds());
    }

    @Test
    void testShadowLogsAndMetersCapAndGoesOn() {
        config.getSpendingLimits().setMode(SpendingLimitMode.SHADOW);
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        capUsage("company", "5", "5");
        usage("ORG/a", "0", "0");
        var registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try {
            assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

            assertEquals(1, registry.counter("dial_budget_rejections_total", "reason", "cap_exhausted", "mode", "shadow").count());
        } finally {
            Metrics.removeRegistry(registry);
        }
        assertEquals("ORG/a", payer().instance().id());
        assertEquals(1, payer().caps().size());
    }

    @Test
    void testUsedUpCapOnTheMessagesRouteReportsItsWindow() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        capUsage("company", "5", "5");

        RateLimitResult result = enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).result();

        assertEquals(SpendingRefusal.CAP_EXHAUSTED, result.refusal());
        assertEquals(CalendarPeriod.DAY, result.spendCaps().reported().period());
    }

    @Test
    void testUnreadableCapFailsOnlyWhereItCapsTheCaller() {
        index(Map.of("p", policy(1, "10", null), "company", capPolicy("5", null, everyone(), null)), Map.of("ORG/a", assignment("p")));
        when(store.loadCap(eq(cap("company")), eq("alice"), any(), eq(NOW), any())).thenReturn(Future.failedFuture(new IllegalStateException("boom")));

        assertTrue(enforcer.checkWithSpendCaps(context, model, NOW, SCHEDULE).cause() instanceof SpendReadException);
        assertFalse(enforcer.check(context, model, NOW, SCHEDULE).cause() instanceof SpendReadException);
    }

    @Test
    void testAttachedCapMakesItsHostDryAndTheWalkFallsThrough() {
        index(Map.of("pool", policy(1, "100", null), "personal", policy(2, "10", null), "opus", capPolicy("5", null, null, null)),
                Map.of("ORG/pool", assignment("pool"), "ORG/personal", assignment("personal"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        usage("ORG/pool", "1", "1");
        usage("ORG/personal", "0", "0");
        capUsage("ORG/opus-cap", "5", "5");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        assertEquals("ORG/personal", payer().instance().id());
        assertTrue(payer().caps().isEmpty());
    }

    @Test
    void testIndicatedHostWithUsedUpCapAnswersBudgetExhausted() {
        index(Map.of("pool", policy(1, "100", null), "personal", policy(2, "10", null), "opus", capPolicy("5", null, null, null)),
                Map.of("ORG/pool", assignment("pool"), "ORG/personal", assignment("personal"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        usage("ORG/pool", "1", "1");
        capUsage("ORG/opus-cap", "5", "5");
        when(context.getBudgetIndication()).thenReturn("ORG/pool");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, result.status());
        assertEquals(SpendingRefusal.BUDGET_EXHAUSTED, result.refusal());
        verify(store, never()).load(eq("ORG"), eq(instance("ORG/personal")), any(), any(), anyLong(), any());
    }

    @Test
    void testCapThatDoesNotCoverTheCallLeavesTheHostToPay() {
        index(Map.of("pool", policy(1, "100", null), "opus", capPolicy("5", null, null, "claude")),
                Map.of("ORG/pool", assignment("pool"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        usage("ORG/pool", "1", "1");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        assertEquals("ORG/pool", payer().instance().id());
        verify(store, never()).loadCap(any(), any(), any(), anyLong(), any());
    }

    @Test
    void testRetryAfterCoversTheHostAndItsCap() {
        index(Map.of("pool", policy(1, null, "10"), "opus", capPolicy("5", null, null, null)),
                Map.of("ORG/pool", assignment("pool"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        usage("ORG/pool", "1", "10");
        capUsage("ORG/opus-cap", "5", "5");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals((MONTH_RESET - NOW) / 1000, result.replyAfterSeconds());
    }

    @Test
    void testPayerCarriesItsAttachedCapsAndTheStandaloneOnes() {
        index(Map.of("pool", policy(1, "100", null), "opus", capPolicy("5", null, null, null), "company", capPolicy("50", null, everyone(), null)),
                Map.of("ORG/pool", assignment("pool"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        usage("ORG/pool", "1", "1");
        capUsage("ORG/opus-cap", "1", "1");
        capUsage("company", "1", "1");

        assertEquals(HttpStatus.OK, enforcer.check(context, model, NOW, SCHEDULE).result().status());

        assertEquals(List.of("ORG/opus-cap", "company"), payer().caps().stream().map(effective -> effective.cap().id()).toList());
    }

    @Test
    void testChargeAddsTheCostToEveryCap() {
        index(Map.of("pool", policy(1, "100", null), "opus", capPolicy("5", null, null, null), "company", capPolicy("50", null, everyone(), null)),
                Map.of("ORG/pool", assignment("pool"), "ORG/opus-cap", attachedCap("opus", "ORG/pool")));
        BudgetPayer payer = new BudgetPayer("ORG", instance("ORG/pool"), "alice", "gpt",
                List.of(new EffectiveCap(cap("ORG/opus-cap"), "gpt"), new EffectiveCap(cap("company"), "gpt")));
        when(store.charge(any(), any(), any(), any(), any(), any(), anyLong(), any())).thenReturn(Future.succeededFuture());
        when(store.chargeCap(any(), any(), any(), any(), anyLong(), any())).thenReturn(Future.succeededFuture());

        enforcer.charge(payer, "gpt", BigDecimal.TEN, NOW, SCHEDULE);

        verify(store).charge("ORG", instance("ORG/pool"), "alice", "gpt", "gpt", BigDecimal.TEN, NOW, SCHEDULE);
        verify(store).chargeCap(cap("ORG/opus-cap"), "alice", "gpt", BigDecimal.TEN, NOW, SCHEDULE);
        verify(store).chargeCap(cap("company"), "alice", "gpt", BigDecimal.TEN, NOW, SCHEDULE);
    }

    @Test
    void testNoCapChargesWithoutPayer() {
        index(Map.of("company", capPolicy("50", null, everyone(), null)), Map.of());
        capUsage("company", "1", "1");

        RateLimitResult result = enforcer.check(context, model, NOW, SCHEDULE).result();

        assertEquals(SpendingRefusal.NO_BUDGET, result.refusal());
        var captor = org.mockito.ArgumentCaptor.forClass(BudgetCheck.class);
        verify(context, org.mockito.Mockito.atLeastOnce()).setBudgetCheck(captor.capture());
        assertNull(captor.getValue().payer());
    }
}
