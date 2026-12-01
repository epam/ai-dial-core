package com.epam.aidial.core.config.policy;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyAssignmentValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Policy validPolicy() {
        Policy policy = new Policy();
        policy.setPriority(10);
        policy.setKind(PolicyKind.BUDGET);
        policy.setQuantity(PolicyQuantity.COST);
        policy.setObject(PolicyObjectSet.all());
        policy.setPer(List.of("subject"));
        PolicyAmounts cost = new PolicyAmounts();
        cost.setMonth(BigDecimal.valueOf(500));
        policy.setCost(cost);
        return policy;
    }

    private static PolicySubjectRule rule(String source, PolicySubjectRule.Function function, String... targets) {
        PolicySubjectRule rule = new PolicySubjectRule();
        rule.setSource(source);
        rule.setFunction(function);
        rule.setTargets(targets.length == 0 ? null : List.of(targets));
        return rule;
    }

    @Test
    void testValidPolicy() {
        assertNull(PolicyAssignmentValidator.validatePolicy(validPolicy()));
    }

    @Test
    void testPolicyRequiresKindQuantityPriorityObjectPerAndAmount() {
        Policy policy = validPolicy();
        policy.setKind(null);
        assertEquals("kind is required", PolicyAssignmentValidator.validatePolicy(policy));

        policy = validPolicy();
        policy.setQuantity(null);
        assertEquals("quantity is required", PolicyAssignmentValidator.validatePolicy(policy));

        policy = validPolicy();
        policy.setPriority(null);
        assertTrue(PolicyAssignmentValidator.validatePolicy(policy).startsWith("priority is required"));

        policy = validPolicy();
        policy.setObject(null);
        assertEquals("object is required", PolicyAssignmentValidator.validatePolicy(policy));

        policy = validPolicy();
        policy.setPer(null);
        assertEquals("per is required", PolicyAssignmentValidator.validatePolicy(policy));

        policy = validPolicy();
        policy.setCost(new PolicyAmounts());
        assertTrue(PolicyAssignmentValidator.validatePolicy(policy).startsWith("cost must set an amount"));
    }

    @Test
    void testKeyRuleRefusedInPolicyAndAssignment() {
        for (PolicySubjectRule keyRule : List.of(rule("key", PolicySubjectRule.Function.EQUAL, "keys/platform/imf-app"),
                rule("key", PolicySubjectRule.Function.TRUE))) {
            Policy policy = validPolicy();
            policy.setSubject(List.of(rule("roles", PolicySubjectRule.Function.TRUE), keyRule));
            assertTrue(PolicyAssignmentValidator.validatePolicy(policy).contains("'budget' field"));

            PolicyAssignment assignment = new PolicyAssignment();
            assignment.setPolicy("p");
            assignment.setSubject(List.of(keyRule));
            assertTrue(PolicyAssignmentValidator.validateAssignment(assignment).contains("'budget' field"));
        }
    }

    @Test
    void testReservedAssignmentId() {
        assertTrue(PolicyAssignmentValidator.validateAssignmentPath("IMF/key:imf-app").contains("reserved"));
        assertNull(PolicyAssignmentValidator.validateAssignmentPath("IMF/a1"));
        assertNull(PolicyAssignmentValidator.validateAssignmentPath("IMF/monkey:x"));
    }

    @Test
    void testPerShapes() {
        for (List<String> per : List.of(List.of("subject"), List.<String>of(), List.of("object"), List.of("subject", "object"))) {
            Policy policy = validPolicy();
            policy.setPer(per);
            assertNull(PolicyAssignmentValidator.validatePolicy(policy), per.toString());
        }
    }

    @Test
    void testUnsupportedPerShapes() {
        for (List<String> per : List.of(List.of("object", "subject"), List.of("subject", "subject"), List.of("project"), List.of("object", "object"))) {
            Policy policy = validPolicy();
            policy.setPer(per);
            String error = PolicyAssignmentValidator.validatePolicy(policy);
            assertTrue(error.startsWith("per " + per + " is not supported"), error);
            assertTrue(error.contains("[\"subject\", \"object\"]"), error);
        }
    }

    @Test
    void testBudgetQuantityMustBeCost() {
        Policy policy = validPolicy();
        policy.setQuantity(PolicyQuantity.TOKENS);
        assertEquals("a budget must have quantity 'cost', got 'tokens'", PolicyAssignmentValidator.validatePolicy(policy));
    }

    @Test
    void testAmountMustBePositive() {
        Policy policy = validPolicy();
        policy.getCost().setMonth(BigDecimal.ZERO);
        assertEquals("cost.month must be greater than 0", PolicyAssignmentValidator.validatePolicy(policy));

        policy = validPolicy();
        policy.getCost().setDay(BigDecimal.valueOf(-1));
        assertEquals("cost.day must be greater than 0", PolicyAssignmentValidator.validatePolicy(policy));
    }

    @Test
    void testReservedFieldsAreRejected() throws Exception {
        for (String field : List.of("harness", "broker", "packages")) {
            Policy policy = validPolicy();
            switch (field) {
                case "harness" -> policy.setHarness(MAPPER.readTree("[\"x\"]"));
                case "broker" -> policy.setBroker(MAPPER.readTree("{}"));
                default -> policy.setPackages(MAPPER.readTree("[\"x\"]"));
            }
            assertEquals("'" + field + "' is not supported yet", PolicyAssignmentValidator.validatePolicy(policy));
        }
        Policy policy = validPolicy();
        policy.setHarness(MAPPER.readTree("null"));
        assertNull(PolicyAssignmentValidator.validatePolicy(policy));
    }

    private static Policy validCap() {
        Policy policy = validPolicy();
        policy.setKind(PolicyKind.CAP);
        policy.setPriority(null);
        return policy;
    }

    @Test
    void testValidCap() {
        assertNull(PolicyAssignmentValidator.validatePolicy(validCap()));
    }

    @Test
    void testCapHasNoPriorityAndCostQuantity() {
        Policy cap = validCap();
        cap.setPriority(10);
        assertTrue(PolicyAssignmentValidator.validatePolicy(cap).startsWith("a cap has no priority"));

        cap = validCap();
        cap.setQuantity(PolicyQuantity.TOKENS);
        assertEquals("a cap must have quantity 'cost', got 'tokens'", PolicyAssignmentValidator.validatePolicy(cap));

        cap = validCap();
        cap.setQuantity(PolicyQuantity.REQUESTS);
        assertEquals("a cap must have quantity 'cost', got 'requests'", PolicyAssignmentValidator.validatePolicy(cap));
    }

    @Test
    void testCapUsesTheSameShapesAndAmounts() {
        Policy cap = validCap();
        for (List<String> per : List.of(List.<String>of(), List.of("object"), List.of("subject", "object"))) {
            cap.setPer(per);
            assertNull(PolicyAssignmentValidator.validatePolicy(cap));
        }
        cap.setPer(List.of("object", "subject"));
        assertTrue(PolicyAssignmentValidator.validatePolicy(cap).contains("is not supported"));

        cap = validCap();
        cap.setCost(new PolicyAmounts());
        assertTrue(PolicyAssignmentValidator.validatePolicy(cap).startsWith("cost must set an amount"));
    }

    @Test
    void testAttachedToBelongsToTheAssignment() throws Exception {
        Policy policy = validCap();
        policy.setAttachedTo(MAPPER.readTree("\"IMF/host\""));
        assertEquals("'attachedTo' belongs to the assignment of a cap, not to a policy", PolicyAssignmentValidator.validatePolicy(policy));
        policy.setAttachedTo(MAPPER.readTree("null"));
        assertNull(PolicyAssignmentValidator.validatePolicy(policy));

        assertNull(PolicyAssignmentValidator.rejectPolicyFieldsOn(MAPPER.createObjectNode().put("attachedTo", "IMF/host")));
    }

    @Test
    void testAttachedToShapeOnAssignment() {
        PolicyAssignment assignment = new PolicyAssignment();
        assignment.setPolicy("p");
        assignment.setAttachedTo("IMF/host");
        assertNull(PolicyAssignmentValidator.validateAssignment(assignment));
        for (String bad : List.of("host", "IMF/host/x", "/host", "IMF/", " /host")) {
            assignment.setAttachedTo(bad);
            assertTrue(PolicyAssignmentValidator.validateAssignment(assignment).startsWith("attachedTo must be"), bad);
        }
    }

    @Test
    void testCapSelfAppliesWithSubjectOnly() {
        Policy cap = validCap();
        assertFalse(cap.isSelfApplying());
        cap.setSubject(List.of(rule("sub", PolicySubjectRule.Function.TRUE)));
        assertTrue(cap.isSelfApplying());
        cap.setCostObject("IMF");
        assertTrue(cap.isSelfApplying());

        Policy budget = validPolicy();
        budget.setSubject(List.of(rule("sub", PolicySubjectRule.Function.TRUE)));
        assertFalse(budget.isSelfApplying());
        budget.setCostObject("IMF");
        assertTrue(budget.isSelfApplying());
    }

    @Test
    void testCapsIsReservedAsCostObject() {
        assertNull(PolicyAssignmentValidator.validatePlacement("IMF/p", "IMF"));
        assertNull(PolicyAssignmentValidator.validatePlacement("p", null));
        assertNull(PolicyAssignmentValidator.validatePlacement("IMF/caps", null));
        assertTrue(PolicyAssignmentValidator.validatePlacement("caps/p", null).contains("reserved"));
        assertTrue(PolicyAssignmentValidator.validatePlacement("p", "caps").contains("reserved"));
    }

    @Test
    void testSubjectRules() {
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of()).contains("at least one rule"));
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of(rule(" ", PolicySubjectRule.Function.TRUE))).contains("source"));
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of(rule("sub", null))).contains("function"));
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of(rule("sub", PolicySubjectRule.Function.EQUAL))).contains("targets"));
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of(rule("sub", PolicySubjectRule.Function.CONTAIN, ""))).contains("targets"));
        assertTrue(PolicyAssignmentValidator.validateSubject(List.of(rule("sub", PolicySubjectRule.Function.REGEX, "(unclosed")))
                .contains("invalid pattern"));
        assertNull(PolicyAssignmentValidator.validateSubject(List.of(
                rule("sub", PolicySubjectRule.Function.TRUE),
                rule("roles", PolicySubjectRule.Function.FALSE),
                rule("roles", PolicySubjectRule.Function.REGEX, "costLimit-\\d+"),
                rule("sub", PolicySubjectRule.Function.EQUAL, "alice", "bob"))));
    }

    @Test
    void testAssignment() {
        PolicyAssignment assignment = new PolicyAssignment();
        assertEquals("policy is required", PolicyAssignmentValidator.validateAssignment(assignment));

        assignment.setPolicy("anthropic-pro-500");
        assertNull(PolicyAssignmentValidator.validateAssignment(assignment));

        assignment.setExpiresAt("tomorrow");
        assertTrue(PolicyAssignmentValidator.validateAssignment(assignment).startsWith("expiresAt must be an ISO-8601"));

        assignment.setExpiresAt("2099-01-01T00:00:00Z");
        assertNull(PolicyAssignmentValidator.validateAssignment(assignment));

        assignment.setSubject(List.of());
        assertTrue(PolicyAssignmentValidator.validateAssignment(assignment).contains("at least one rule"));
    }

    @Test
    void testPolicyOnlyFieldsOnAssignment() throws Exception {
        assertEquals("'displayName' belongs to the policy, not to an assignment",
                PolicyAssignmentValidator.rejectPolicyFieldsOn(MAPPER.readTree("{\"policy\": \"p\", \"displayName\": \"Team Budget\"}")));
        assertEquals("'priority' belongs to the policy, not to an assignment",
                PolicyAssignmentValidator.rejectPolicyFieldsOn(MAPPER.readTree("{\"policy\": \"p\", \"priority\": 1}")));
        assertEquals("'cost' belongs to the policy, not to an assignment",
                PolicyAssignmentValidator.rejectPolicyFieldsOn(MAPPER.readTree("{\"policy\": \"p\", \"cost\": {}}")));
        assertNull(PolicyAssignmentValidator.rejectPolicyFieldsOn(MAPPER.readTree("{\"policy\": \"p\", \"ticket\": \"T-1\"}")));
    }

    @Test
    void testSubjectOverlap() {
        PolicySubjectRule alice = rule("sub", PolicySubjectRule.Function.EQUAL, "alice");
        PolicySubjectRule aliceUpper = rule("sub", PolicySubjectRule.Function.EQUAL, "ALICE");
        PolicySubjectRule bob = rule("sub", PolicySubjectRule.Function.EQUAL, "bob");
        PolicySubjectRule everyone = rule("sub", PolicySubjectRule.Function.TRUE);
        PolicySubjectRule nobody = rule("sub", PolicySubjectRule.Function.FALSE);
        PolicySubjectRule gold = rule("plan", PolicySubjectRule.Function.EQUAL, "gold");
        PolicySubjectRule goldMember = rule("plan", PolicySubjectRule.Function.CONTAIN, "old");
        PolicySubjectRule silverMember = rule("plan", PolicySubjectRule.Function.CONTAIN, "silver");
        PolicySubjectRule tier = rule("plan", PolicySubjectRule.Function.REGEX, "gol.");
        PolicySubjectRule otherTier = rule("plan", PolicySubjectRule.Function.REGEX, "silv.");
        PolicySubjectRule goldUpper = rule("plan", PolicySubjectRule.Function.EQUAL, "GOLD");

        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(alice), List.of(aliceUpper)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(alice), List.of(bob)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(alice, bob), List.of(bob)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(everyone), List.of(bob)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(nobody), List.of(everyone)));
        // one caller can satisfy rules on two sources
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(alice), List.of(gold)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(gold), List.of(goldMember)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(gold), List.of(silverMember)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(goldMember), List.of(silverMember)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(tier), List.of(gold)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(otherTier), List.of(gold)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(tier), List.of(tier)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(tier), List.of(otherTier)));
        // EQUAL ignores case, so "GOLD" also matches the value "gold" that the pattern matches
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(tier), List.of(goldUpper)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(goldUpper), List.of(tier)));
        // whether a substring and a pattern share a value is not decidable here, so they are taken to overlap
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(tier), List.of(silverMember)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(silverMember), List.of(otherTier)));
    }

    @Test
    void testRoleRulesAlwaysOverlap() {
        // a caller holds several roles at once, so two rules on roles can both match
        PolicySubjectRule gold = rule("roles", PolicySubjectRule.Function.EQUAL, "gold");
        PolicySubjectRule silver = rule("roles", PolicySubjectRule.Function.EQUAL, "silver");
        PolicySubjectRule silverTier = rule("roles", PolicySubjectRule.Function.REGEX, "silv.");
        PolicySubjectRule nobody = rule("roles", PolicySubjectRule.Function.FALSE);

        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(gold), List.of(silver)));
        assertTrue(PolicyAssignmentValidator.subjectsOverlap(List.of(gold), List.of(silverTier)));
        assertFalse(PolicyAssignmentValidator.subjectsOverlap(List.of(gold), List.of(nobody)));
    }

    @Test
    void testObjectSetJson() throws Exception {
        assertEquals("\"*\"", MAPPER.writeValueAsString(PolicyObjectSet.all()));
        assertEquals("[\"opus\",\"sonnet\"]", MAPPER.writeValueAsString(PolicyObjectSet.of(List.of("sonnet", "opus"))));
        assertTrue(MAPPER.readValue("\"*\"", PolicyObjectSet.class).isAll());
        PolicyObjectSet listed = MAPPER.readValue("[\"opus\", \"sonnet\"]", PolicyObjectSet.class);
        assertFalse(listed.isAll());
        assertTrue(listed.contains("opus"));
        assertFalse(listed.contains("gpt"));
        assertThrows(Exception.class, () -> MAPPER.readValue("\"opus\"", PolicyObjectSet.class));
        assertThrows(Exception.class, () -> MAPPER.readValue("[]", PolicyObjectSet.class));
        assertThrows(Exception.class, () -> MAPPER.readValue("[\"*\"]", PolicyObjectSet.class));
        assertThrows(Exception.class, () -> MAPPER.readValue("[\"\"]", PolicyObjectSet.class));
        assertThrows(Exception.class, () -> MAPPER.readValue("7", PolicyObjectSet.class));
    }

    @Test
    void testObjectSetIntersection() {
        PolicyObjectSet all = PolicyObjectSet.all();
        PolicyObjectSet opus = PolicyObjectSet.of(List.of("opus"));
        PolicyObjectSet both = PolicyObjectSet.of(List.of("opus", "sonnet"));
        PolicyObjectSet gpt = PolicyObjectSet.of(List.of("gpt"));

        assertTrue(all.intersects(opus));
        assertTrue(opus.intersects(all));
        assertTrue(opus.intersects(both));
        assertFalse(opus.intersects(gpt));
    }

    @Test
    void testValidPackage() {
        assertNull(PolicyAssignmentValidator.validatePackage(policyPackage(List.of("weak", "retired-model"))));
    }

    @Test
    void testPackageMustListPlainDeploymentNames() {
        assertEquals("deployments must be a non-empty list of deployment names",
                PolicyAssignmentValidator.validatePackage(policyPackage(null)));
        assertEquals("deployments must be a non-empty list of deployment names",
                PolicyAssignmentValidator.validatePackage(policyPackage(List.of())));
        assertEquals("deployments must not hold a blank name",
                PolicyAssignmentValidator.validatePackage(policyPackage(List.of("weak", " "))));
        assertTrue(PolicyAssignmentValidator.validatePackage(policyPackage(List.of("*"))).contains("\"*\""));
        assertTrue(PolicyAssignmentValidator.validatePackage(policyPackage(List.of("@engineering")))
                .contains("a package cannot include another package"));
    }

    private static PolicyPackage policyPackage(List<String> deployments) {
        PolicyPackage policyPackage = new PolicyPackage();
        policyPackage.setDeployments(deployments);
        return policyPackage;
    }
}
