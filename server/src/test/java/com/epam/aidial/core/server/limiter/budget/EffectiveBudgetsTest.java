package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.config.policy.PolicyKind;
import com.epam.aidial.core.config.policy.PolicyObjectSet;
import com.epam.aidial.core.config.policy.PolicyPackage;
import com.epam.aidial.core.config.policy.PolicyQuantity;
import com.epam.aidial.core.config.policy.PolicySubjectRule;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EffectiveBudgetsTest {

    private static final Instant NOW = Instant.parse("2026-11-03T10:00:00Z");
    private static final String COST_OBJECT = "projA";
    private static final List<String> ROUTED = List.of("strong", "r1", "claude-opus-vertex", "m");
    private static final String COUNTER = "dial_budget_ambiguous_priority_total";

    private SimpleMeterRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
    }

    @AfterEach
    void tearDown() {
        Metrics.removeRegistry(registry);
    }

    @Test
    void testAllMatchingBudgetsAreCandidatesInPriorityThenIdOrder() {
        Map<String, Policy> policies = new LinkedHashMap<>();
        policies.put("tier-b", policy(2, PolicyObjectSet.all()));
        policies.put("tier-a", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = new LinkedHashMap<>();
        assignments.put("projA/g1", assignment("tier-b", null, anyone()));
        assignments.put("projA/g2", assignment("tier-a", null, anyone()));

        List<String> ids = ids(resolve(policies, assignments, user("alice"), "gpt"));

        assertEquals(List.of("projA/g2", "projA/g1"), ids);
    }

    @Test
    void testTwoTiersForOneUserBothMatch() {
        // trace 15
        Map<String, Policy> policies = Map.of("base", policy(1, PolicyObjectSet.all()), "extra", policy(2, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/base-alice", assignment("base", null, equal("sub", "alice")),
                "projA/extra-alice", assignment("extra", null, equal("sub", "alice")));

        assertEquals(List.of("projA/base-alice", "projA/extra-alice"), ids(resolve(policies, assignments, user("alice"), "gpt")));
    }

    @Test
    void testOrderIsStableWhateverTheIndexOrder() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        List<String> assignmentIds = new ArrayList<>(List.of("projA/c", "projA/a", "projA/b"));
        Collections.shuffle(assignmentIds);
        Map<String, PolicyAssignment> assignments = new LinkedHashMap<>();
        assignmentIds.forEach(id -> assignments.put(id, assignment("p", null, anyone())));

        assertEquals(List.of("projA/a", "projA/b", "projA/c"), ids(resolve(policies, assignments, user("alice"), "gpt")));
    }

    @Test
    void testOwnerChangesTheOrder() {
        // trace 12
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("one", null, anyone()),
                "projA/g2", assignment("two", null, anyone()));

        Map<String, Policy> before = Map.of("one", policy(1, PolicyObjectSet.all()), "two", policy(2, PolicyObjectSet.all()));
        Map<String, Policy> after = Map.of("one", policy(3, PolicyObjectSet.all()), "two", policy(2, PolicyObjectSet.all()));

        assertEquals(List.of("projA/g1", "projA/g2"), ids(resolve(before, assignments, user("alice"), "gpt")));
        assertEquals(List.of("projA/g2", "projA/g1"), ids(resolve(after, assignments, user("alice"), "gpt")));
    }

    @Test
    void testEqualPrioritiesOfDifferentPoliciesAreMetered() {
        // trace 13
        Map<String, Policy> policies = Map.of("one", policy(1, PolicyObjectSet.all()), "two", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g2", assignment("two", null, anyone()),
                "projA/g1", assignment("one", null, anyone()));

        assertEquals(List.of("projA/g1", "projA/g2"), ids(resolve(policies, assignments, user("alice"), "gpt")));
        assertEquals(1, registry.counter(COUNTER).count());
    }

    @Test
    void testEqualPrioritiesOfOnePolicyAreNotMetered() {
        Map<String, Policy> policies = Map.of("one", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("one", null, anyone()),
                "projA/g2", assignment("one", null, anyone()));

        assertEquals(2, resolve(policies, assignments, user("alice"), "gpt").size());
        assertEquals(0, registry.counter(COUNTER).count());
    }

    @Test
    void testEqualPrioritiesOfBudgetsThatDoNotBothMatchAreNotMetered() {
        Map<String, Policy> policies = Map.of("one", policy(1, PolicyObjectSet.all()), "two", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("one", null, equal("sub", "alice")),
                "projA/g2", assignment("two", null, equal("sub", "bob")));

        assertEquals(List.of("projA/g1"), ids(resolve(policies, assignments, user("alice"), "gpt")));
        assertEquals(0, registry.counter(COUNTER).count());
    }

    @Test
    void testExpiredAssignmentIsSkipped() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/past", assignment("p", "2026-11-03T10:00:00Z", anyone()),
                "projA/future", assignment("p", "2026-11-03T10:00:01Z", anyone()),
                "projA/forever", assignment("p", null, anyone()));

        assertEquals(List.of("projA/forever", "projA/future"), ids(resolve(policies, assignments, user("alice"), "gpt")));
    }

    @Test
    void testExpiryIsComparedAsAnInstant() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("p", "2026-11-03T11:00:00+02:00", anyone()));

        assertTrue(resolve(policies, assignments, user("alice"), "gpt").isEmpty());
    }

    @Test
    void testModelOutsideObjectSetIsSkipped() {
        Map<String, Policy> policies = Map.of(
                "some", policy(1, PolicyObjectSet.of(List.of("gpt"))),
                "all", policy(2, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("some", null, anyone()),
                "projA/g2", assignment("all", null, anyone()));

        assertEquals(List.of("projA/g1", "projA/g2"), ids(resolve(policies, assignments, user("alice"), "gpt")));
        assertEquals(List.of("projA/g2"), ids(resolve(policies, assignments, user("alice"), "claude")));
    }

    @Test
    void testSubjectFunctions() {
        assertMatched(rule("sub", PolicySubjectRule.Function.TRUE), true);
        assertMatched(rule("sub", PolicySubjectRule.Function.FALSE), false);
        assertMatched(rule("sub", PolicySubjectRule.Function.EQUAL, "ALICE"), true);
        assertMatched(rule("sub", PolicySubjectRule.Function.EQUAL, "bob"), false);
        assertMatched(rule("sub", PolicySubjectRule.Function.CONTAIN, "lic"), true);
        assertMatched(rule("sub", PolicySubjectRule.Function.CONTAIN, "xyz"), false);
        assertMatched(rule("sub", PolicySubjectRule.Function.REGEX, "al.*"), true);
        assertMatched(rule("sub", PolicySubjectRule.Function.REGEX, "lic"), false);
        assertMatched(rule("roles", PolicySubjectRule.Function.EQUAL, "staff"), true);
        assertMatched(rule("missing", PolicySubjectRule.Function.TRUE), false);
    }

    @Test
    void testSubjectRulesAreOrComposed() {
        assertMatchedAny(List.of(rule("sub", PolicySubjectRule.Function.EQUAL, "bob"),
                rule("roles", PolicySubjectRule.Function.EQUAL, "staff")), true);
        assertMatchedAny(List.of(rule("sub", PolicySubjectRule.Function.EQUAL, "bob"),
                rule("roles", PolicySubjectRule.Function.EQUAL, "guest")), false);
    }

    @Test
    void testApiKeyCallerMatchesNothing() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of("projA/g1", assignment("p", null, anyone()));

        assertTrue(resolve(policies, assignments, null, "gpt").isEmpty());
    }

    @Test
    void testSelfApplyingPolicyIsCandidate() {
        Policy policy = policy(1, PolicyObjectSet.all());
        policy.setCostObject(COST_OBJECT);
        policy.setSubject(anyone());

        assertEquals(List.of("projA/self"), ids(resolve(Map.of("projA/self", policy), Map.of(), user("alice"), "gpt")));
    }

    @Test
    void testBudgetWithoutSubjectIsSkipped() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of("projA/g1", assignment("p", null, null));

        assertTrue(resolve(policies, assignments, user("alice"), "gpt").isEmpty());
    }

    @Test
    void testOtherCostObjectIsNotConsidered() {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of("projB/g1", assignment("p", null, anyone()));

        assertTrue(resolve(policies, assignments, user("alice"), "gpt").isEmpty());
    }

    @Test
    void testAllMatchingBudgetsAreListedByCostObjectAndPriority() {
        Map<String, Policy> policies = Map.of(
                "low", costPolicy(2, PolicyObjectSet.of(List.of("gpt"))),
                "high", costPolicy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("low", null, anyone()),
                "projA/g2", assignment("high", null, anyone()),
                "projB/g1", assignment("low", null, anyone()),
                "projC/g1", assignment("low", null, equal("sub", "bob")));

        List<BudgetInstance> all = EffectiveBudgets
                .resolveAll(CostObjectIndex.build(policies, assignments, Map.of()), user("alice"), NOW);

        assertEquals(List.of("projA/g2", "projA/g1", "projB/g1"), ids(all));
    }

    @Test
    void testReportingSkipsExpiredAndNonCostAndApiKey() {
        Policy tokens = costPolicy(1, PolicyObjectSet.all());
        tokens.setQuantity(PolicyQuantity.TOKENS);
        Map<String, Policy> policies = Map.of("cost", costPolicy(1, PolicyObjectSet.all()), "tokens", tokens);
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/expired", assignment("cost", "2026-11-03T09:00:00Z", anyone()),
                "projB/tokens", assignment("tokens", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertTrue(EffectiveBudgets.resolveAll(index, user("alice"), NOW).isEmpty());
        assertTrue(EffectiveBudgets.resolveAll(index, null, NOW).isEmpty());
    }

    @Test
    void testInCostObjectIgnoresTheModel() {
        Map<String, Policy> policies = Map.of(
                "opus-only", costPolicy(1, PolicyObjectSet.of(List.of("opus"))),
                "all", costPolicy(2, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("all", null, anyone()),
                "projA/g2", assignment("opus-only", null, anyone()));

        List<BudgetInstance> budgets = EffectiveBudgets
                .resolveInCostObject(CostObjectIndex.build(policies, assignments, Map.of()), COST_OBJECT, user("alice"), NOW);

        assertEquals(List.of("projA/g2", "projA/g1"), ids(budgets));
        assertEquals(0, registry.counter(COUNTER).count());
    }

    @Test
    void testInCostObjectSkipsExpiredAndOtherSubjects() {
        Policy tokens = costPolicy(3, PolicyObjectSet.all());
        tokens.setQuantity(PolicyQuantity.TOKENS);
        Map<String, Policy> policies = Map.of("cost", costPolicy(1, PolicyObjectSet.all()), "tokens", tokens);
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/live", assignment("cost", null, anyone()),
                "projA/expired", assignment("cost", "2026-11-03T09:00:00Z", anyone()),
                "projA/bob", assignment("cost", null, equal("sub", "bob")),
                "projA/tokens", assignment("tokens", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertEquals(List.of("projA/live"), ids(EffectiveBudgets.resolveInCostObject(index, COST_OBJECT, user("alice"), NOW)));
        assertTrue(EffectiveBudgets.resolveInCostObject(index, COST_OBJECT, null, NOW).isEmpty());
    }

    @Test
    void testInCostObjectSkipsOtherCostObjects() {
        Map<String, Policy> policies = Map.of("cost", costPolicy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/g1", assignment("cost", null, anyone()),
                "projB/g1", assignment("cost", null, anyone()),
                "ORG/g1", assignment("cost", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertEquals(List.of("projA/g1"), ids(EffectiveBudgets.resolveInCostObject(index, COST_OBJECT, user("alice"), NOW)));
        assertTrue(EffectiveBudgets.resolveInCostObject(index, "projZ", user("alice"), NOW).isEmpty());
    }

    @Test
    void testKeyCallerIsReachedByKeyRules() {
        assertKeyMatched(rule("key", PolicySubjectRule.Function.EQUAL, "keys/platform/imf-app"), true);
        assertKeyMatched(rule("key", PolicySubjectRule.Function.EQUAL, "keys/platform/edu-app"), false);
        assertKeyMatched(rule("key", PolicySubjectRule.Function.CONTAIN, "imf"), true);
        assertKeyMatched(rule("key", PolicySubjectRule.Function.REGEX, "keys/platform/imf-.*"), true);
        assertKeyMatched(rule("key", PolicySubjectRule.Function.TRUE), true);
        assertKeyMatched(rule("key", PolicySubjectRule.Function.FALSE), false);
    }

    @Test
    void testKeyCallerIsReachedByItsRoles() {
        assertKeyMatched(rule("roles", PolicySubjectRule.Function.CONTAIN, "imf-apps"), true);
        assertKeyMatched(rule("roles", PolicySubjectRule.Function.EQUAL, "staff"), false);
    }

    @Test
    void testKeyCallerIsNotReachedByClaimRules() {
        assertKeyMatched(rule("sub", PolicySubjectRule.Function.TRUE), false);
        assertKeyMatched(rule("email", PolicySubjectRule.Function.TRUE), false);
        assertKeyMatched(rule("project", PolicySubjectRule.Function.EQUAL, "keys/platform/imf-app"), false);
    }

    @Test
    void testJwtCallerIsNotReachedByKeyRules() {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode().put("sub", "alice").put("key", "keys/platform/imf-app");
        ExtractedClaims alice = new ExtractedClaims("alice", List.of("staff"), "hash", claims, COST_OBJECT, "alice", null);
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));

        for (PolicySubjectRule keyRule : List.of(rule("key", PolicySubjectRule.Function.EQUAL, "keys/platform/imf-app"),
                rule("key", PolicySubjectRule.Function.TRUE))) {
            Map<String, PolicyAssignment> assignments = Map.of("projA/g1", assignment("p", null, List.of(keyRule)));
            assertTrue(resolve(policies, assignments, alice, "gpt").isEmpty(), keyRule.toString());
        }
    }

    @Test
    void testKeyCallerFindsItsHeldBudget() {
        Map<String, Policy> policies = Map.of("p", costPolicy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/key:imf-app", assignment("p", null, equal("key", "keys/platform/imf-app")));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertEquals("projA/key:imf-app", EffectiveBudgets.findHeldByCaller(index, COST_OBJECT, "projA/key:imf-app", imfKey(), NOW, true).id());
        assertNull(EffectiveBudgets.findHeldByCaller(index, COST_OBJECT, "projA/key:imf-app",
                BudgetCaller.ofKey("keys/platform/edu-app", List.of()), NOW, true));
    }

    private void assertKeyMatched(PolicySubjectRule rule, boolean expected) {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of("projA/g1", assignment("p", null, List.of(rule)));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertEquals(expected, !EffectiveBudgets.resolveForCaller(index, COST_OBJECT, imfKey(), List.of("gpt"), NOW, true).isEmpty(), rule.toString());
    }

    private static BudgetCaller imfKey() {
        return BudgetCaller.ofKey("keys/platform/imf-app", List.of("imf-apps"));
    }

    private void assertMatched(PolicySubjectRule rule, boolean expected) {
        assertMatchedAny(List.of(rule), expected);
    }

    private void assertMatchedAny(List<PolicySubjectRule> rules, boolean expected) {
        Map<String, Policy> policies = Map.of("p", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of("projA/g1", assignment("p", null, rules));

        assertEquals(expected, !resolve(policies, assignments, user("alice"), "gpt").isEmpty());
    }

    @Test
    void testBudgetOfTheEarliestChainPositionTakesTheCall() {
        Map<String, Policy> policies = Map.of(
                "alias-budget", policy(20, PolicyObjectSet.of(List.of("strong"))),
                "model-budget", policy(10, PolicyObjectSet.of(List.of("m"))));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/a", assignment("alias-budget", null, anyone()),
                "projA/b", assignment("model-budget", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertEquals(List.of("projA/a"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), ROUTED, NOW)));
        assertEquals(List.of("projA/b"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("m"), NOW)));
        assertTrue(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("hi-end", "m2"), NOW).isEmpty());
    }

    @Test
    void testBudgetsAtTheSamePositionKeepThePriorityOrder() {
        Map<String, Policy> policies = Map.of(
                "first", policy(10, PolicyObjectSet.of(List.of("@engineering"))),
                "second", policy(20, PolicyObjectSet.of(List.of("@engineering"))),
                "model-budget", policy(5, PolicyObjectSet.of(List.of("m"))));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/first", assignment("first", null, anyone()),
                "projA/second", assignment("second", null, anyone()),
                "projA/model", assignment("model-budget", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of("engineering", engineering()));

        assertEquals(List.of("projA/first", "projA/second"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), ROUTED, NOW)));
    }

    @Test
    void testBudgetForEveryDeploymentCoversAtTheModel() {
        Map<String, Policy> policies = Map.of(
                "api", policy(10, PolicyObjectSet.all()),
                "eng", policy(20, PolicyObjectSet.of(List.of("@engineering"))),
                "model-budget", policy(5, PolicyObjectSet.of(List.of("m"))));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/api", assignment("api", null, anyone()),
                "projA/eng", assignment("eng", null, anyone()),
                "projA/model", assignment("model-budget", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of("engineering", engineering()));

        // the tier budget names an earlier name than the model, where "*" covers the call
        assertEquals(List.of("projA/eng"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), ROUTED, NOW)));
        // at the model "*" ties with the budget naming the model, by priority
        assertEquals(List.of("projA/model", "projA/api"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("m"), NOW)));
    }

    /**
     * Measures resolve over a chain of ten names against a chain of the model alone, which is what resolve looked up
     * before chains, with 100 budgets in the cost object. Prints the numbers; asserts only the results.
     */
    @Test
    void testResolveCostWithLongChainAndManyBudgets() {
        Map<String, Policy> policies = new LinkedHashMap<>();
        Map<String, PolicyAssignment> assignments = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) {
            policies.put("p" + i, policy(i, PolicyObjectSet.of(List.of("model-" + i, "alias-" + i))));
            assignments.put("projA/a" + i, assignment("p" + i, null, anyone()));
        }
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());
        List<String> longChain = List.of("alias-0", "n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "model-99");
        List<String> modelOnly = List.of("model-99");

        long modelOnlyNanos = time(() -> EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), modelOnly, NOW));
        long longChainNanos = time(() -> EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), longChain, NOW));

        System.out.printf("resolve, 100 budgets: model only %d ns/call, 10-name chain %d ns/call%n", modelOnlyNanos, longChainNanos);
        assertEquals(List.of("projA/a99"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), modelOnly, NOW)));
        assertEquals(List.of("projA/a0"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), longChain, NOW)));
    }

    private static long time(Runnable call) {
        int warmup = 20_000;
        int measured = 50_000;
        for (int i = 0; i < warmup; i++) {
            call.run();
        }
        long start = System.nanoTime();
        for (int i = 0; i < measured; i++) {
            call.run();
        }
        return (System.nanoTime() - start) / measured;
    }

    @Test
    void testHeldBudgetIsFoundWhateverItCovers() {
        Policy claude = costPolicy(1, PolicyObjectSet.of(List.of("claude")));
        CostObjectIndex index = CostObjectIndex.build(Map.of("p", claude), Map.of("projA/t1", assignment("p", null, equal("sub", "alice"))), Map.of());

        BudgetInstance held = EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/t1", user("alice"), NOW, true);

        assertEquals("projA/t1", held.id());
        assertFalse(EffectiveBudgets.isCovered(held, List.of("gpt")));
        assertTrue(EffectiveBudgets.isCovered(held, List.of("claude")));
    }

    @Test
    void testBudgetNotHeld() {
        Map<String, Policy> policies = Map.of("p", costPolicy(1, PolicyObjectSet.all()), "tokens", policy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/bob", assignment("p", null, equal("sub", "bob")),
                "projA/old", assignment("p", "2026-11-01T00:00:00Z", anyone()),
                "projA/tok", assignment("tokens", null, anyone()));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/bob", user("alice"), NOW, true));
        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/old", user("alice"), NOW, true));
        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/tok", user("alice"), NOW, true));
        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/missing", user("alice"), NOW, true));
    }

    @Test
    void testUnattestedCostObjectSkipsTrueRules() {
        Map<String, Policy> policies = Map.of("p", costPolicy(1, PolicyObjectSet.all()));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/team", assignment("p", null, anyone()),
                "projA/open", assignment("p", null, List.of()),
                "projA/mixed", assignment("p", null, List.of(rule("sub", PolicySubjectRule.Function.TRUE),
                        rule("sub", PolicySubjectRule.Function.EQUAL, "alice"))));
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());

        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/team", user("alice"), NOW, false));
        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/open", user("alice"), NOW, false));
        assertEquals("projA/mixed", EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/mixed", user("alice"), NOW, false).id());
        assertNull(EffectiveBudgets.findHeld(index, COST_OBJECT, "projA/mixed", user("dave"), NOW, false));
        assertEquals(List.of("projA/mixed"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("gpt"), NOW, false)));
        assertEquals(3, EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("gpt"), NOW, true).size());
    }

    @Test
    void testMatchedObjectIsTheAliasForTierPackages() {
        BudgetInstance instance = instanceCovering(PolicyObjectSet.of(List.of("weak", "medium", "strong")));

        assertEquals("strong", EffectiveBudgets.resolveMatchedObject(instance, ROUTED));
    }

    @Test
    void testMatchedObjectIsTheModelForModelLists() {
        BudgetInstance instance = instanceCovering(PolicyObjectSet.of(List.of("m", "m2")));

        assertEquals("m", EffectiveBudgets.resolveMatchedObject(instance, List.of("m")));
    }

    @Test
    void testMatchedObjectIsTheModelForEveryDeployment() {
        assertEquals("m", EffectiveBudgets.resolveMatchedObject(instanceCovering(PolicyObjectSet.all()), ROUTED));
    }

    @Test
    void testMatchedObjectIsTheEarliestNameOfTheChain() {
        BudgetInstance instance = instanceCovering(PolicyObjectSet.of(List.of("strong", "m")));

        assertEquals("strong", EffectiveBudgets.resolveMatchedObject(instance, ROUTED));
    }

    @Test
    void testLimitPackageIsThePackageHoldingTheMatchedObject() {
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@engineering")), packages());

        assertEquals("engineering", EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages()));
    }

    @Test
    void testLimitPackageIsNullForEveryDeployment() {
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.all(), packages());

        assertNull(EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages()));
    }

    @Test
    void testLimitPackageIsNullWhenTheObjectListsTheMatchedObjectByName() {
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@engineering", "strong")), packages());

        assertNull(EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages()));
    }

    @Test
    void testLimitPackageIsNullWhenAnotherNameOfTheChainIsListed() {
        // the matched object is the earliest name of the chain the object holds: "m" is listed, "strong" is not
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("m")), packages());

        assertNull(EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages()));
    }

    @Test
    void testLimitPackageIsTheFirstByNameWhenSeveralHoldTheMatchedObject() {
        Map<String, PolicyPackage> packages = Map.of("zeta", packageOf("strong"), "alpha", packageOf("strong"));
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@zeta", "@alpha")), packages);

        assertEquals("alpha", EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages));
    }

    @Test
    void testLimitPackageSkipsPackageThatDoesNotHoldTheMatchedObject() {
        Map<String, PolicyPackage> packages = Map.of("alpha", packageOf("weak"), "zeta", packageOf("strong"));
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@zeta", "@alpha")), packages);

        assertEquals("zeta", EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages));
    }

    @Test
    void testLimitPackageSkipsPackageMissingFromTheConfig() {
        Map<String, PolicyPackage> packages = Map.of("alpha", packageOf("strong"));
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@a-gone", "@alpha")), packages);

        assertEquals("alpha", EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages));
    }

    @Test
    void testLimitPackageSkipsPackageWithoutDeployments() {
        Map<String, PolicyPackage> packages = Map.of("alpha", packageOf("strong"), "a-empty", new PolicyPackage());
        BudgetInstance instance = instanceWithPackages(PolicyObjectSet.of(List.of("@a-empty", "@alpha")), packages);

        assertEquals("alpha", EffectiveBudgets.resolveLimitPackage(instance, ROUTED, packages));
    }

    private static BudgetInstance instanceCovering(PolicyObjectSet object) {
        return new BudgetInstance("projA/a", "p", policy(10, object), null, List.of(), object);
    }

    private static BudgetInstance instanceWithPackages(PolicyObjectSet object, Map<String, PolicyPackage> packages) {
        return new BudgetInstance("projA/a", "p", policy(10, object), null, List.of(), object.expand(packages));
    }

    private static Map<String, PolicyPackage> packages() {
        return Map.of("engineering", engineering());
    }

    private static PolicyPackage packageOf(String... deployments) {
        PolicyPackage policyPackage = new PolicyPackage();
        policyPackage.setDeployments(List.of(deployments));
        return policyPackage;
    }

    private static PolicyPackage engineering() {
        PolicyPackage engineering = new PolicyPackage();
        engineering.setDeployments(List.of("weak", "medium", "strong"));
        return engineering;
    }

    private static List<BudgetInstance> resolve(Map<String, Policy> policies, Map<String, PolicyAssignment> assignments,
                                                ExtractedClaims claims, String model) {
        return EffectiveBudgets.resolve(CostObjectIndex.build(policies, assignments, Map.of()), COST_OBJECT, claims, List.of(model), NOW);
    }

    private static List<String> ids(List<BudgetInstance> instances) {
        return instances.stream().map(BudgetInstance::id).toList();
    }

    private static Policy policy(int priority, PolicyObjectSet object) {
        Policy policy = new Policy();
        policy.setPriority(priority);
        policy.setKind(PolicyKind.BUDGET);
        policy.setObject(object);
        return policy;
    }

    private static Policy costPolicy(int priority, PolicyObjectSet object) {
        Policy policy = policy(priority, object);
        policy.setQuantity(PolicyQuantity.COST);
        return policy;
    }

    private static PolicyAssignment assignment(String policy, String expiresAt, List<PolicySubjectRule> subject) {
        PolicyAssignment assignment = new PolicyAssignment();
        assignment.setPolicy(policy);
        assignment.setExpiresAt(expiresAt);
        assignment.setSubject(subject);
        return assignment;
    }

    private static List<PolicySubjectRule> anyone() {
        return List.of(rule("sub", PolicySubjectRule.Function.TRUE));
    }

    private static List<PolicySubjectRule> equal(String source, String target) {
        return List.of(rule(source, PolicySubjectRule.Function.EQUAL, target));
    }

    private static PolicySubjectRule rule(String source, PolicySubjectRule.Function function, String... targets) {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource(source);
        rule.setFunction(function);
        rule.setTargets(List.of(targets));
        return rule;
    }

    private static ExtractedClaims user(String sub) {
        ObjectNode claims = ProxyUtil.MAPPER.createObjectNode();
        claims.put("sub", sub);
        return new ExtractedClaims(sub, List.of("staff"), "hash", claims, COST_OBJECT, sub, null);
    }

    private static Policy capPolicy(PolicyObjectSet object, List<PolicySubjectRule> subject, String costObject) {
        Policy policy = new Policy();
        policy.setKind(PolicyKind.CAP);
        policy.setQuantity(PolicyQuantity.COST);
        policy.setObject(object);
        policy.setSubject(subject);
        policy.setCostObject(costObject);
        return policy;
    }

    private static List<String> capIds(List<EffectiveCap> caps) {
        return caps.stream().map(cap -> cap.cap().id()).toList();
    }

    @Test
    void testStandaloneCapsOfTheCostObjectAndOfNoneAreEffective() {
        Map<String, Policy> policies = Map.of(
                "projA/ceiling", capPolicy(PolicyObjectSet.all(), anyone(), COST_OBJECT),
                "projB/ceiling", capPolicy(PolicyObjectSet.all(), anyone(), "projB"),
                "company", capPolicy(PolicyObjectSet.all(), anyone(), null));

        List<EffectiveCap> caps = EffectiveBudgets.resolveStandaloneCaps(CostObjectIndex.build(policies, Map.of(), Map.of()), COST_OBJECT,
                BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW);

        assertEquals(List.of("company", "projA/ceiling"), capIds(caps));
        assertEquals("m", caps.get(0).object());
    }

    @Test
    void testCapReachesKeyCallerByTrueOrByRoles() {
        PolicySubjectRule roles = rule("roles", PolicySubjectRule.Function.EQUAL, "imf-apps");
        Map<String, Policy> policies = Map.of(
                "company", capPolicy(PolicyObjectSet.all(), anyone(), null),
                "projA/by-role", capPolicy(PolicyObjectSet.all(), List.of(roles), COST_OBJECT),
                "projA/by-claim", capPolicy(PolicyObjectSet.all(), equal("sub", "alice"), COST_OBJECT));
        BudgetCaller key = BudgetCaller.ofKey("keys/platform/imf-app", List.of("imf-apps"));

        List<EffectiveCap> caps = EffectiveBudgets.resolveStandaloneCaps(CostObjectIndex.build(policies, Map.of(), Map.of()), COST_OBJECT, key,
                List.of("m"), NOW);

        assertEquals(List.of("company", "projA/by-role"), capIds(caps));
    }

    @Test
    void testCapSubjectTrueReachesCallWhoseCostObjectCameByHeader() {
        Map<String, Policy> policies = Map.of("projA/ceiling", capPolicy(PolicyObjectSet.all(), anyone(), COST_OBJECT));
        CostObjectIndex index = CostObjectIndex.build(policies, Map.of(), Map.of());

        assertEquals(1, EffectiveBudgets.resolveStandaloneCaps(index, COST_OBJECT, BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW).size());
        assertTrue(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("m"), NOW, false).isEmpty());
    }

    @Test
    void testCapIsEffectiveOnlyWhereItsObjectCoversTheChain() {
        Map<String, Policy> policies = Map.of("projA/opus", capPolicy(PolicyObjectSet.of(List.of("claude-opus-vertex")), anyone(), COST_OBJECT));
        CostObjectIndex index = CostObjectIndex.build(policies, Map.of(), Map.of());

        assertEquals("claude-opus-vertex", EffectiveBudgets.resolveStandaloneCaps(index, COST_OBJECT, BudgetCaller.ofClaims(user("alice")), ROUTED, NOW).get(0).object());
        assertTrue(EffectiveBudgets.resolveStandaloneCaps(index, COST_OBJECT, BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW).isEmpty());
    }

    @Test
    void testCapOfAnotherSubjectOrExpiredIsNotEffective() {
        Map<String, Policy> policies = Map.of("cap", capPolicy(PolicyObjectSet.all(), null, null));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/for-bob", assignment("cap", null, equal("sub", "bob")),
                "projA/expired", assignment("cap", "2026-11-03T09:00:00Z", anyone()),
                "projA/for-alice", assignment("cap", null, equal("sub", "alice")));
        assignments.values().forEach(assignment -> assignment.setCostObject(COST_OBJECT));

        List<EffectiveCap> caps = EffectiveBudgets.resolveStandaloneCaps(CostObjectIndex.build(policies, assignments, Map.of()), COST_OBJECT,
                BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW);

        assertEquals(List.of("projA/for-alice"), capIds(caps));
    }

    @Test
    void testAttachedCapsAreEffectiveOnlyForTheirHost() {
        Map<String, Policy> policies = Map.of("pool", policy(10, PolicyObjectSet.all()), "opus", capPolicy(PolicyObjectSet.all(), null, null));
        PolicyAssignment attached = assignment("opus", null, anyone());
        attached.setAttachedTo("projA/host");
        Map<String, PolicyAssignment> assignments = Map.of("projA/host", assignment("pool", null, anyone()),
                "projA/other", assignment("pool", null, anyone()), "projA/opus-cap", attached);
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());
        BudgetInstance host = index.getInstances(COST_OBJECT).stream().filter(instance -> instance.id().equals("projA/host")).findFirst().orElseThrow();
        BudgetInstance other = index.getInstances(COST_OBJECT).stream().filter(instance -> instance.id().equals("projA/other")).findFirst().orElseThrow();

        assertEquals(List.of("projA/opus-cap"), capIds(EffectiveBudgets.resolveAttachedCaps(index, host, BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW)));
        assertTrue(EffectiveBudgets.resolveAttachedCaps(index, other, BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW).isEmpty());
        assertTrue(EffectiveBudgets.resolveStandaloneCaps(index, COST_OBJECT, BudgetCaller.ofClaims(user("alice")), List.of("m"), NOW).isEmpty());
        assertEquals(List.of("projA/host", "projA/other"), ids(EffectiveBudgets.resolve(index, COST_OBJECT, user("alice"), List.of("m"), NOW)).stream().sorted().toList());
    }

    @Test
    void testListedCapsIgnoreTheCallsChain() {
        Map<String, Policy> policies = Map.of(
                "projA/opus", capPolicy(PolicyObjectSet.of(List.of("claude-opus-vertex")), anyone(), COST_OBJECT),
                "company", capPolicy(PolicyObjectSet.all(), anyone(), null),
                "projB/other", capPolicy(PolicyObjectSet.all(), anyone(), "projB"));
        CostObjectIndex index = CostObjectIndex.build(policies, Map.of(), Map.of());
        BudgetCaller alice = BudgetCaller.ofClaims(user("alice"));

        assertEquals(List.of("company", "projA/opus"), EffectiveBudgets.listStandaloneCaps(index, COST_OBJECT, alice, NOW).stream()
                .map(BudgetInstance::id).toList());
        // the same caps count no call that the chain does not cover
        assertTrue(EffectiveBudgets.resolveStandaloneCaps(index, COST_OBJECT, alice, List.of("m"), NOW).stream()
                .noneMatch(cap -> cap.cap().id().equals("projA/opus")));
    }

    @Test
    void testListedCapsSkipOtherSubjectsAndExpired() {
        Map<String, Policy> policies = Map.of("cap", capPolicy(PolicyObjectSet.all(), null, null));
        Map<String, PolicyAssignment> assignments = Map.of(
                "projA/for-bob", assignment("cap", null, equal("sub", "bob")),
                "projA/expired", assignment("cap", "2026-11-03T09:00:00Z", anyone()),
                "projA/for-alice", assignment("cap", null, equal("sub", "alice")));
        assignments.values().forEach(assignment -> assignment.setCostObject(COST_OBJECT));

        List<BudgetInstance> caps = EffectiveBudgets.listStandaloneCaps(CostObjectIndex.build(policies, assignments, Map.of()), COST_OBJECT,
                BudgetCaller.ofClaims(user("alice")), NOW);

        assertEquals(List.of("projA/for-alice"), caps.stream().map(BudgetInstance::id).toList());
    }

    @Test
    void testListedAttachedCapsBelongToTheirHost() {
        Map<String, Policy> policies = Map.of("pool", policy(10, PolicyObjectSet.all()),
                "opus", capPolicy(PolicyObjectSet.of(List.of("opus")), null, null));
        PolicyAssignment attached = assignment("opus", null, anyone());
        attached.setAttachedTo("projA/host");
        Map<String, PolicyAssignment> assignments = Map.of("projA/host", assignment("pool", null, anyone()),
                "projA/other", assignment("pool", null, anyone()), "projA/opus-cap", attached);
        CostObjectIndex index = CostObjectIndex.build(policies, assignments, Map.of());
        BudgetInstance host = index.getInstances(COST_OBJECT).stream().filter(instance -> instance.id().equals("projA/host")).findFirst().orElseThrow();
        BudgetInstance other = index.getInstances(COST_OBJECT).stream().filter(instance -> instance.id().equals("projA/other")).findFirst().orElseThrow();
        BudgetCaller alice = BudgetCaller.ofClaims(user("alice"));

        assertEquals(List.of("projA/opus-cap"), EffectiveBudgets.listAttachedCaps(index, host, alice, NOW).stream().map(BudgetInstance::id).toList());
        assertTrue(EffectiveBudgets.listAttachedCaps(index, other, alice, NOW).isEmpty());
    }
}
