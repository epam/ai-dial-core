package com.epam.aidial.core.server;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.CalendarWindowCalculator;
import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.BudgetCounter;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The package of an exhausted budget or cap in the analytics row (spec: analytics-log). {@code strong} is an alias of
 * {@code m} through the router {@code r1}, which decides the alias {@code claude-opus-vertex}. A call to {@code m}
 * costs $0.50, and the day amounts below are $0.50, so the first call uses a budget up.
 */
class BudgetPackageAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/budget-chain-coverage.json";
    private static final String SHADOW_CONFIG = "dial-config/budget-caps-shadow.json";
    // the file key imf-secret, id keys/platform/imf-app and role apps, is bound to the policy IMF/apps, which each key test writes
    private static final String KEY_CONFIG = "dial-config/api-key-budgets.json";
    private static final String IMF_KEY = "imf-secret";
    private static final String ALICE = "path:alice@projA";
    private static final String MANAGER = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Manager"] } ]""";
    private static final String INTERN = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Intern"] } ]""";
    private static final String EVERYONE = """
            [ { "source": "sub", "function": "TRUE" } ]""";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetUsedUpThroughPackage() {
        pack("engineering", "[\"m\"]");
        budget("projA/pool", 10, "\"@engineering\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            Response refused = chat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("budget_exhausted", errorCode(refused));
            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("engineering", check.packageName());
            assertEquals("projA", check.costObject());
        }
    }

    @Test
    @DialConfigLocation(SHADOW_CONFIG)
    void testShadowMode() {
        pack("engineering", "[\"m\"]");
        budget("projA/pool", 10, "\"@engineering\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            assertEquals(200, chat("m").status());

            assertEquals("engineering", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCoveredThroughAlias() {
        pack("tiers", "[\"strong\"]");
        budget("projA/pool", 10, "\"@tiers\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            assertEquals(429, chat("strong").status());

            assertEquals("tiers", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAttachedCapUsedUp() {
        pack("opus", "[\"strong\"]");
        budget("projA/pool", 10, "\"*\"", "10", "10");
        attachedCap("projA/opus", "projA/pool", "\"@opus\"", "0.5", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong").status());
            awaitSpent("projA/budgets/pool/caps/opus/_/costs", "0.5");

            Response refused = chat("strong");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("budget_exhausted", errorCode(refused));
            assertEquals("opus", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetAndItsAttachedCapUsedUp() {
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // the budget is used up for the month and its cap for the day: the budget resets later, so it decides
        budget("projA/pool", 10, "\"@pa\"", "10", "0.5");
        attachedCap("projA/limit", "projA/pool", "\"@pb\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");
            awaitSpent("projA/budgets/pool/caps/limit/_/costs", "0.5");

            Response refused = chat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("budget_exhausted", errorCode(refused));
            assertEquals("pa", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStandaloneCapUsedUp() {
        pack("opus", "[\"strong\"]");
        budget("projA/own", 10, "\"*\"", "10", "10");
        standaloneCap("projA/ceiling", "\"@opus\"", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong").status());
            awaitSpent("projA/caps/ceiling/_/costs", "0.5");

            Response refused = chat("strong");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("cap_exhausted", errorCode(refused));
            assertEquals("opus", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(SHADOW_CONFIG)
    void testStandaloneCapInShadowMode() {
        pack("opus", "[\"m\"]");
        budget("projA/own", 10, "\"*\"", "10", "10");
        standaloneCap("projA/ceiling", "\"@opus\"", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/caps/ceiling/_/costs", "0.5");

            // the cap is used up, and shadow mode lets the call go on
            assertEquals(200, chat("m").status());

            for (AnalyticsLogContext row : awaitAnalyticsRows(2)) {
                assertEquals(BudgetCheck.Outcome.PAID, row.getBudgetCheck().outcome());
                assertNull(row.getBudgetCheck().packageName());
            }
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTwoUsedUpBudgets() {
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // a is used up for the day, b for the month, which resets later
        budget("projA/a", 10, "\"@pa\"", "0.5", "10");
        budget("projA/b", 20, "\"@pb\"", "10", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/a/_/m/costs", "0.5");
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/b/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("pa", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTwoBudgetsUsedUpForTheSameTimeTheFirstDecides() {
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // both are used up for the day: they reset together, and a tie keeps the first candidate
        budget("projA/a", 10, "\"@pa\"", "0.5", "10");
        budget("projA/b", 20, "\"@pb\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/a/_/m/costs", "0.5");
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/b/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("pa", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetAndItsAttachedCapUsedUpForTheSameTimeTheBudgetDecides() {
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // both are used up for the day: a tie keeps the budget
        budget("projA/pool", 10, "\"@pa\"", "0.5", "10");
        attachedCap("projA/limit", "projA/pool", "\"@pb\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");
            awaitSpent("projA/budgets/pool/caps/limit/_/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("pa", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStandaloneCapsUsedUpForTheSameTimeTheFirstDecides() {
        pack("c1", "[\"m\"]");
        pack("c2", "[\"m\"]");
        budget("projA/own", 10, "\"*\"", "10", "10");
        // the caps are checked by id, both are used up for the day, and a tie keeps the first
        standaloneCap("projA/ceiling-a", "\"@c1\"", "0.5", "10");
        standaloneCap("projA/ceiling-b", "\"@c2\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/caps/ceiling-a/_/costs", "0.5");
            awaitSpent("projA/caps/ceiling-b/_/costs", "0.5");

            Response refused = chat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("cap_exhausted", errorCode(refused));
            assertEquals("c1", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTwoUsedUpBudgetsTheLowerPriorityOneResetsFirst() {
        assumeDayAndMonthEndApart();
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // a is first by priority and used up for the month, b is used up for the day, which resets sooner
        budget("projA/a", 10, "\"@pa\"", "10", "0.5");
        budget("projA/b", 20, "\"@pb\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/a/_/m/costs", "0.5");
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/b/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("pb", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAttachedCapUsedUpUntilLaterThanItsBudget() {
        assumeDayAndMonthEndApart();
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        // the budget is used up for the day and its cap for the month, which resets later: the cap decides
        budget("projA/pool", 10, "\"@pa\"", "0.5", "10");
        attachedCap("projA/limit", "projA/pool", "\"@pb\"", "10", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");
            awaitSpent("projA/budgets/pool/caps/limit/_/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("pb", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStandaloneCapThatResetsLastDecides() {
        assumeDayAndMonthEndApart();
        pack("c1", "[\"m\"]");
        pack("c2", "[\"m\"]");
        budget("projA/own", 10, "\"*\"", "10", "10");
        // the caps are checked by id: a is used up for the day, b for the month, which resets later
        standaloneCap("projA/ceiling-a", "\"@c1\"", "0.5", "10");
        standaloneCap("projA/ceiling-b", "\"@c2\"", "10", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/caps/ceiling-a/_/costs", "0.5");
            awaitSpent("projA/caps/ceiling-b/_/costs", "0.5");

            Response refused = chat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("cap_exhausted", errorCode(refused));
            assertEquals("c2", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRouterLastCandidateRefused() {
        pack("engineering", "[\"claude-opus-vertex\"]");
        budget("projA/pool", 10, "\"@engineering\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            Response refused = chat("strong");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("engineering", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testEveryDeployment() {
        budget("projA/pool", 10, "\"*\"", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertNull(awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDeploymentListedByName() {
        pack("engineering", "[\"m\"]");
        budget("projA/pool", 10, "[\"@engineering\", \"m\"]", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertNull(awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTwoPackagesContainTheMatchedObject() {
        pack("zeta", "[\"m\"]");
        pack("alpha", "[\"m\"]");
        budget("projA/pool", 10, "[\"@zeta\", \"@alpha\"]", "0.5", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/pool/_/m/costs", "0.5");

            assertEquals(429, chat("m").status());

            assertEquals("alpha", awaitCheck(BudgetCheck.Outcome.EXHAUSTED).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoBudget() {
        pack("engineering", "[\"m2\"]");
        budget("projA/pool", 10, "\"@engineering\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            Response refused = chat("m");

            assertEquals(403, refused.status(), refused.body());
            assertEquals("no_budget", errorCode(refused));
            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.NO_BUDGET);
            assertNull(check.packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoBudgetWhenTheCallerDoesNotHoldTheBudgetThatCoversTheCall() {
        pack("engineering", "[\"m\"]");
        // the budget covers m through a package and is not used up, but Alice is not an intern
        budget("projA/pool", 10, "\"@engineering\"", "10", "10", INTERN);
        try (TestWebServer server = upstreams()) {
            Response refused = chat("m");

            assertEquals(403, refused.status(), refused.body());
            assertEquals("no_budget", errorCode(refused));
            assertNull(awaitCheck(BudgetCheck.Outcome.NO_BUDGET).packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetPaysThroughPackage() {
        pack("engineering", "[\"m\"]");
        budget("projA/pool", 10, "\"@engineering\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());

            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.PAID);
            assertNotNull(check.payer());
            assertEquals("engineering", check.packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetPaysThroughItsOwnPackageNotThatOfItsCaps() {
        // the payer's package sorts last, so "first by name among the budget and its caps" would name another one
        pack("zeta", "[\"m\"]");
        pack("opus", "[\"m\"]");
        pack("other", "[\"m\"]");
        budget("projA/pool", 10, "\"@zeta\"", "10", "10");
        attachedCap("projA/limit", "projA/pool", "\"@other\"", "10", "10");
        standaloneCap("projA/ceiling", "\"@opus\"", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());

            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.PAID);
            assertNotNull(check.payer());
            assertEquals("zeta", check.packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetPaysAfterAnEarlierOneIsUsedUp() {
        pack("pa", "[\"m\"]");
        pack("pb", "[\"m\"]");
        budget("projA/a", 10, "\"@pa\"", "0.5", "10");
        budget("projA/b", 20, "\"@pb\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());
            awaitSpent("projA/budgets/a/_/m/costs", "0.5");

            // a is used up for the day, so b pays, and the row names the package of b
            assertEquals(200, chat("m").status());

            List<AnalyticsLogContext> rows = awaitAnalyticsRows(2);
            assertEquals(BudgetCheck.Outcome.PAID, rows.get(0).getBudgetCheck().outcome());
            assertEquals("pa", rows.get(0).getBudgetCheck().packageName());
            assertEquals(BudgetCheck.Outcome.PAID, rows.get(1).getBudgetCheck().outcome());
            assertEquals("pb", rows.get(1).getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetPaysThroughTheRouterAlias() {
        // the package holds the alias that the router decided, which is not the name the caller used
        pack("engineering", "[\"claude-opus-vertex\"]");
        budget("projA/pool", 10, "\"@engineering\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong").status());

            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.PAID);
            assertNotNull(check.payer());
            assertEquals("engineering", check.packageName());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetPaysThroughEveryDeployment() {
        budget("projA/pool", 10, "\"*\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());

            BudgetCheck check = awaitCheck(BudgetCheck.Outcome.PAID);
            assertNotNull(check.payer());
            assertNull(check.packageName());
        }
    }

    @Test
    @DialConfigLocation(SHADOW_CONFIG)
    void testBudgetPaysThroughPackageInShadowMode() {
        pack("engineering", "[\"m\"]");
        budget("projA/pool", 10, "\"@engineering\"", "10", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m").status());

            assertEquals("engineering", awaitCheck(BudgetCheck.Outcome.PAID).packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testBoundKeyBudgetUsedUpThroughPackage() {
        pack("engineering", "[\"m\"]");
        keyBudget("\"@engineering\"", "0.5");
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m").status());
            awaitSpent("IMF/budgets/key:imf-app/_/m/costs", "0.5");

            Response refused = keyChat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("budget_exhausted", errorCode(refused));
            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("engineering", row.getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testPerRequestKey() {
        pack("engineering", "[\"m\"]");
        keyBudget("\"@engineering\"", "0.5");
        AtomicReference<Response> callback = new AtomicReference<>();
        try (TestWebServer server = keyUpstreams(callback)) {
            assertEquals(200, keyChat("app").status());
            awaitSpent("IMF/budgets/key:imf-app/_/m/costs", "0.5");

            keyChat("app");

            // the application's own call to m carries a per-request key, and names the key that started the chain
            assertEquals(429, callback.get().status(), callback.get().body());
            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("engineering", row.getBudgetCheck().packageName());
            // the row of the application's own call to m, not that of the call to the application
            assertEquals("m", row.getDeploymentName());
            assertEquals("IMF", row.getBudgetCheck().costObject());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testBoundKeyShadowMode() {
        pack("engineering", "[\"m\"]");
        keyBudget("\"@engineering\"", "0.5");
        setMode("shadow");
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m").status());
            awaitSpent("IMF/budgets/key:imf-app/_/m/costs", "0.5");

            assertEquals(200, keyChat("m").status());

            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("engineering", row.getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testBoundKeyWithoutPackage() {
        keyBudget("\"*\"", "0.5");
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m").status());
            awaitSpent("IMF/budgets/key:imf-app/_/m/costs", "0.5");

            assertEquals(429, keyChat("m").status());

            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertNull(row.getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testUnboundKeyInShadowMode() {
        pack("engineering", "[\"m\"]");
        setMode("off");
        verify(send(HttpMethod.PUT, "/v1/keys/platform/edu-app", null, """
                {"key": "edu-secret", "project": "EDU", "roles": ["user"]}
                """, "authorization", "admin"), 200);
        setMode("shadow");
        verify(send(HttpMethod.PUT, "/v1/policies/platform/roles-user", null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": "@engineering", "per": ["subject"],
                  "cost": { "day": 0.5, "month": 10 } }
                """, "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/EDU/roles-user", null, """
                { "policy": "roles-user", "costObject": "EDU",
                  "subject": [ { "source": "roles", "function": "CONTAIN", "targets": ["user"] } ] }
                """, "authorization", "admin"), 200);
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m", "edu-secret").status());
            awaitSpent("EDU/budgets/roles-user/key:edu-app/m/costs", "0.5");

            assertEquals(200, keyChat("m", "edu-secret").status());

            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("engineering", row.getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testBoundKeyRefusedByStandaloneCap() {
        pack("opus", "[\"m\"]");
        keyBudget("\"*\"", "10");
        // a ceiling over the cost object counts users and keys alike, and is not the key's own budget
        standaloneCap("IMF/ceiling", "\"@opus\"", "0.5");
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m").status());
            awaitSpent("IMF/caps/ceiling/_/costs", "0.5");

            Response refused = keyChat("m");

            assertEquals(429, refused.status(), refused.body());
            assertEquals("cap_exhausted", errorCode(refused));
            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.EXHAUSTED);
            assertEquals("opus", row.getBudgetCheck().packageName());
        }
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testBoundKeyBudgetPays() {
        pack("engineering", "[\"m\"]");
        keyBudget("\"@engineering\"", "10");
        try (TestWebServer server = keyUpstreams(new AtomicReference<>())) {
            assertEquals(200, keyChat("m").status());

            AnalyticsLogContext row = awaitRow(BudgetCheck.Outcome.PAID);
            assertNotNull(row.getBudgetCheck().payer());
            assertEquals("engineering", row.getBudgetCheck().packageName());
        }
    }

    /**
     * The check of the last row that has the outcome, once a row has it.
     */
    private BudgetCheck awaitCheck(BudgetCheck.Outcome outcome) {
        return awaitRow(outcome).getBudgetCheck();
    }

    private AnalyticsLogContext awaitRow(BudgetCheck.Outcome outcome) {
        awaitCondition(() -> findRow(outcome) != null);
        return findRow(outcome);
    }

    private AnalyticsLogContext findRow(BudgetCheck.Outcome outcome) {
        List<AnalyticsLogContext> rows = List.copyOf(analyticsRows);
        for (int i = rows.size() - 1; i >= 0; i--) {
            BudgetCheck check = rows.get(i).getBudgetCheck();
            if (check != null && check.outcome() == outcome) {
                return rows.get(i);
            }
        }
        return null;
    }

    @SneakyThrows
    private static String errorCode(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body()).get("error").get("code").asText();
    }

    private Response chat(String deployment) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "authorization", ALICE);
    }

    private TestWebServer upstreams() {
        TestWebServer server = new TestWebServer(4848, null);
        for (String model : List.of("m", "m2")) {
            server.map(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", 200, CHAT_ANSWER, "Content-Type", "application/json");
        }
        server.map(HttpMethod.POST, "/decide", 200, "{\"candidates\": [\"claude-opus-vertex\"]}", "Content-Type", "application/json");
        return server;
    }

    private Response keyChat(String deployment) {
        return keyChat(deployment, IMF_KEY);
    }

    private Response keyChat(String deployment, String apiKey) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", apiKey);
    }

    /**
     * The models answer, and the application {@code app} calls {@code m} with the key of its request, the answer of which is kept.
     */
    private TestWebServer keyUpstreams(AtomicReference<Response> callback) {
        TestWebServer server = upstreams();
        server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
            Response answer = keyChat("m", request.getHeader("api-key"));
            callback.set(answer);
            return TestWebServer.createResponse(answer.status(), answer.body(), "Content-Type", "application/json");
        });
        return server;
    }

    /**
     * The policy {@code IMF/apps}, to which the key {@code keys/platform/imf-app} is bound, with a day amount.
     */
    private void keyBudget(String object, String day) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/IMF/apps", null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": %s, "per": [],
                  "cost": { "day": %s, "month": 10 } }
                """.formatted(object, day), "authorization", "admin"), 200);
    }

    private void setMode(String mode) {
        verify(send(HttpMethod.PUT, "/v1/settings/platform/global", null, "{\"spendingLimits\": {\"mode\": \"" + mode + "\"}}",
                "authorization", "admin"), 200);
    }

    private void pack(String name, String deployments) {
        verify(send(HttpMethod.PUT, "/v1/packages/platform/" + name, null, "{ \"deployments\": " + deployments + " }",
                "authorization", "admin"), 200);
    }

    /**
     * A pool budget, with no {@code per}, that Alice holds as a manager.
     */
    private void budget(String instanceId, int priority, String object, String day, String month) {
        budget(instanceId, priority, object, day, month, MANAGER);
    }

    private void budget(String instanceId, int priority, String object, String day, String month, String subject) {
        String costObject = instanceId.substring(0, instanceId.indexOf('/'));
        String policy = "model-policy-" + instanceId.replace('/', '-');
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + policy, null, """
                { "priority": %d, "kind": "budget", "quantity": "cost", "object": %s, "per": [],
                  "cost": { "day": %s, "month": %s } }
                """.formatted(priority, object, day, month), "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + instanceId, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s }
                """.formatted(policy, costObject, subject), "authorization", "admin"), 200);
    }

    private void attachedCap(String capId, String hostId, String object, String day, String month) {
        String costObject = capId.substring(0, capId.indexOf('/'));
        String policy = "cap-policy-" + capId.replace('/', '-');
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + policy, null, """
                { "kind": "cap", "quantity": "cost", "object": %s, "per": [], "cost": { "day": %s, "month": %s } }
                """.formatted(object, day, month), "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + capId, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s, "attachedTo": "%s" }
                """.formatted(policy, costObject, MANAGER, hostId), "authorization", "admin"), 200);
    }

    private void standaloneCap(String path, String object, String amount) {
        standaloneCap(path, object, amount, amount);
    }

    private void standaloneCap(String path, String object, String day, String month) {
        String costObject = path.substring(0, path.indexOf('/'));
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + path, null, """
                { "kind": "cap", "quantity": "cost", "object": %s, "per": [], "cost": { "day": %s, "month": %s },
                  "subject": %s, "costObject": "%s" }
                """.formatted(object, day, month, EVERYONE, costObject), "authorization", "admin"), 200);
    }

    /**
     * The day and the month windows end together on the last day of a month, and a tie keeps the first candidate, so a test
     * that needs the day to reset before the month does not run then.
     */
    private void assumeDayAndMonthEndApart() {
        RateLimitSchedule schedule = dial.getProxy().getConfigStore().get().getRateLimitSchedule();
        long now = System.currentTimeMillis();
        assumeTrue(CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.DAY, now, schedule)
                != CalendarWindowCalculator.nextPeriodStart(CalendarPeriod.MONTH, now, schedule),
                "the day and the month windows end together");
    }

    private BigDecimal spent(String path) {
        ResourceDescriptor row = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path);
        String json = dial.getProxy().getResourceService().getResource(row);
        return json == null ? BigDecimal.ZERO
                : ProxyUtil.convertToObject(json, BudgetCounter.class).getDay().getCount();
    }

    private void awaitSpent(String path, String amount) {
        awaitCondition(() -> spent(path).compareTo(new BigDecimal(amount)) >= 0);
    }
}
