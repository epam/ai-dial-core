package com.epam.aidial.core.server;

import com.epam.aidial.core.server.limiter.budget.BudgetCounter;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Attached and standalone caps (specs: budget-counters, budget-resolution, spending-refusals). {@code strong} is an
 * alias of {@code m} through the router {@code r1}, which decides the alias {@code claude-opus-vertex}; {@code hi-end}
 * is an alias of {@code m2}. Each call costs $0.50.
 */
class BudgetCapsApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/budget-chain-coverage.json";
    private static final String OFF_CONFIG = "dial-config/budget-caps-off.json";
    private static final String SHADOW_CONFIG = "dial-config/budget-caps-shadow.json";
    private static final String ALICE = "path:alice@projA";
    private static final String BOB = "path:bob@projA";
    private static final String CAROL = "path:carol@projB";
    private static final String DAVE = "path:dave@projC";
    private static final String MANAGER = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Manager"] } ]""";
    private static final String EVERYONE = """
            [ { "source": "sub", "function": "TRUE" } ]""";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Test
    @DialConfigLocation(CONFIG)
    void testCeilingOfCostObjectRefusesEveryCallOnceReachedIncludingIndicated() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("projA/ceiling", "projA", "\"*\"", "[]", "1");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("m", BOB).status());
            awaitSpent("projA/caps/ceiling/_/costs", "1");

            assertCapExhausted(chat("m", ALICE));
            assertCapExhausted(chat("m", BOB));
            assertCapExhausted(chat("m", ALICE, "X-DIAL-BUDGET", "projA/own"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCapOfNoCostObjectCountsEveryCostObject() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        budget("projB/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("company-day", null, "\"*\"", "[]", "1");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("m", CAROL).status());
            awaitSpent("caps/company-day/_/costs", "1");

            assertCapExhausted(chat("m", ALICE));
            assertCapExhausted(chat("m", CAROL));
            // a caller with no budget meets the cap before the missing budget
            assertCapExhausted(chat("m", DAVE));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStandaloneCapOnOneRoutingTargetAliasRefusesOnlyThroughIt() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("projA/opus-ceiling", "projA", "[\"claude-opus-vertex\"]", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitSpent("projA/caps/opus-ceiling/_/costs", "0.5");

            assertCapExhausted(chat("strong", ALICE));
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("hi-end", ALICE).status());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAttachedCapOnOneRoutingTargetAliasRefusesOnlyThroughIt() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        attachedCap("projA/opus", "projA/pool", "[\"claude-opus-vertex\"]", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitSpent("projA/budgets/pool/caps/opus/_/costs", "0.5");

            assertBudgetExhausted(chat("strong", ALICE));
            assertEquals(200, chat("m", ALICE).status());
            // the host paid for the call the cap does not cover, and the cap did not count it
            awaitSpent("projA/budgets/pool/_/m/costs", "1");
            assertEquals(0, new BigDecimal("0.5").compareTo(spent("projA/budgets/pool/caps/opus/_/costs")));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAttachedCapOnPoolFallsThroughToTheNextCandidate() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        budget("projA/personal", 20, "\"*\"", "[\"subject\"]", "10");
        attachedCap("projA/opus", "projA/pool", "[\"claude-opus-vertex\"]", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitSpent("projA/budgets/pool/caps/opus/_/costs", "0.5");

            assertEquals(200, chat("strong", ALICE).status());
            awaitSpent("projA/budgets/personal/alice/m/costs", "0.5");

            // the pool and its cap paid for the first call only
            assertEquals(0, new BigDecimal("0.5").compareTo(spent("projA/budgets/pool/_/m/costs")));
            assertEquals(0, new BigDecimal("0.5").compareTo(spent("projA/budgets/pool/caps/opus/_/costs")));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testIndicatedHostWithUsedUpCapAnswersBudgetExhausted() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        budget("projA/personal", 20, "\"*\"", "[\"subject\"]", "10");
        attachedCap("projA/opus", "projA/pool", "[\"claude-opus-vertex\"]", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE, "X-DIAL-BUDGET", "projA/pool").status());
            awaitSpent("projA/budgets/pool/caps/opus/_/costs", "0.5");

            Response refused = chat("strong", ALICE, "X-DIAL-BUDGET", "projA/pool");

            assertBudgetExhausted(refused);
            assertNotNull(refused.headers().get("retry-after"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPerUserAttachedCapExhaustsOnlyTheCallerSlice() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        attachedCap("projA/each", "projA/pool", "\"*\"", "[\"subject\"]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            awaitSpent("projA/budgets/pool/caps/each/alice/costs", "0.5");

            assertBudgetExhausted(chat("m", ALICE));
            assertEquals(200, chat("m", BOB).status());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testHostWithAttachedCapsCannotBeDeleted() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        attachedCap("projA/opus", "projA/pool", "\"*\"", "[]", "5");

        Response refused = send(HttpMethod.DELETE, "/v1/policy_assignments/platform/projA/pool", null, "", "authorization", "admin");

        assertEquals(409, refused.status(), refused.body());
        assertTrue(refused.body().contains("projA/opus"), refused.body());
        verify(send(HttpMethod.DELETE, "/v1/policy_assignments/platform/projA/opus", null, "", "authorization", "admin"), 204);
        verify(send(HttpMethod.DELETE, "/v1/policy_assignments/platform/projA/pool", null, "", "authorization", "admin"), 204);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCallNoBudgetPaysChargesNoCap() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("company-day", null, "\"*\"", "[]", "10");
        try (TestWebServer server = upstreams()) {
            Response refused = chat("m", DAVE);
            assertEquals(403, refused.status(), refused.body());
            assertEquals(200, chat("m", ALICE).status());
            awaitSpent("caps/company-day/_/costs", "0.5");

            assertEquals(0, new BigDecimal("0.5").compareTo(spent("caps/company-day/_/costs")));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMalformedIndicationIsRefusedBeforeTheCaps() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("projA/ceiling", "projA", "\"*\"", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            awaitSpent("projA/caps/ceiling/_/costs", "0.5");

            Response refused = chat("m", ALICE, "X-DIAL-BUDGET", "x");

            assertEquals(400, refused.status(), refused.body());
            assertEquals("invalid_budget_indication", errorCode(refused));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCapRowsAreKeptWhereTheSpecSays() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        attachedCap("projA/opus", "projA/pool", "\"*\"", "[\"subject\"]", "10");
        standaloneCap("projA/ceiling", "projA", "\"*\"", "[\"object\"]", "10");
        standaloneCap("company-day", null, "\"*\"", "[\"subject\", \"object\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());

            awaitCondition(() -> hasRow("projA/budgets/pool/caps/opus/alice/costs"));
            awaitCondition(() -> hasRow("projA/caps/ceiling/_/claude-opus-vertex/costs") || hasRow("projA/caps/ceiling/_/m/costs"));
            awaitCondition(() -> hasRow("caps/company-day/alice/m/costs"));
            assertFalse(hasRow("projA/budgets/pool/caps/opus/_/costs"));
        }
    }

    @Test
    @DialConfigLocation(OFF_CONFIG)
    void testModeOffReadsAndChargesNoCap() {
        budget("projA/pool", 10, "\"*\"", "[]", "10");
        attachedCap("projA/opus", "projA/pool", "\"*\"", "[]", "0.5");
        standaloneCap("company-day", null, "\"*\"", "[]", "0.5");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("m", ALICE).status());

            assertFalse(hasRow("caps/company-day/_/costs"));
            assertFalse(hasRow("projA/budgets/pool/caps/opus/_/costs"));
            assertFalse(hasRow("projA/budgets/pool/_/m/costs"));
        }
    }

    @Test
    @DialConfigLocation(SHADOW_CONFIG)
    void testShadowLogsAndMetersUsedUpCapAndLetsTheCallThrough() {
        budget("projA/own", 10, "\"*\"", "[\"subject\"]", "10");
        standaloneCap("projA/ceiling", "projA", "\"*\"", "[]", "0.5");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            awaitSpent("projA/caps/ceiling/_/costs", "0.5");

            assertEquals(200, chat("m", ALICE).status());
            // the budget pays in shadow mode, so the cap goes on counting
            awaitSpent("projA/caps/ceiling/_/costs", "1");
            assertEquals(1, registry.counter("dial_budget_rejections_total", "reason", "cap_exhausted", "mode", "shadow").count());
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    @SneakyThrows
    private static String errorCode(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body()).get("error").get("code").asText();
    }

    private Response chat(String deployment, String caller, String... headers) {
        String[] all = new String[headers.length + 4];
        all[0] = "content-type";
        all[1] = "application/json";
        all[2] = "authorization";
        all[3] = caller;
        System.arraycopy(headers, 0, all, 4, headers.length);
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY, all);
    }

    private TestWebServer upstreams() {
        TestWebServer server = new TestWebServer(4848, null);
        for (String model : List.of("m", "m2")) {
            server.map(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", 200, CHAT_ANSWER, "Content-Type", "application/json");
        }
        server.map(HttpMethod.POST, "/decide", 200, "{\"candidates\": [\"claude-opus-vertex\"]}", "Content-Type", "application/json");
        return server;
    }

    private void budget(String instanceId, int priority, String object, String per, String amount) {
        String costObject = instanceId.substring(0, instanceId.indexOf('/'));
        String policy = "model-policy-" + instanceId.replace('/', '-');
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + policy, null, """
                { "priority": %d, "kind": "budget", "quantity": "cost", "object": %s, "per": %s,
                  "cost": { "day": %s, "month": %s } }
                """.formatted(priority, object, per, amount, amount), "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + instanceId, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s }
                """.formatted(policy, costObject, MANAGER), "authorization", "admin"), 200);
    }

    private void attachedCap(String capId, String hostId, String object, String per, String amount) {
        String costObject = capId.substring(0, capId.indexOf('/'));
        String policy = "cap-policy-" + capId.replace('/', '-');
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + policy, null, """
                { "kind": "cap", "quantity": "cost", "object": %s, "per": %s, "cost": { "day": %s, "month": %s } }
                """.formatted(object, per, amount, amount), "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + capId, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s, "attachedTo": "%s" }
                """.formatted(policy, costObject, MANAGER, hostId), "authorization", "admin"), 200);
    }

    /**
     * A cap that pins its subject, of one cost object when {@code costObject} is set and of every call otherwise.
     */
    private void standaloneCap(String path, String costObject, String object, String per, String amount) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + path, null, """
                { "kind": "cap", "quantity": "cost", "object": %s, "per": %s, "cost": { "day": %s, "month": %s },
                  "subject": %s%s }
                """.formatted(object, per, amount, amount, EVERYONE, costObject == null ? "" : ", \"costObject\": \"" + costObject + "\""),
                "authorization", "admin"), 200);
    }

    private boolean hasRow(String path) {
        return dial.getProxy().getResourceService().hasResource(row(path));
    }

    private static ResourceDescriptor row(String path) {
        return ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path);
    }

    /**
     * The day amount of a counter row, zero while there is no row.
     */
    private BigDecimal spent(String path) {
        String json = dial.getProxy().getResourceService().getResource(row(path));
        return json == null ? BigDecimal.ZERO : ProxyUtil.convertToObject(json, BudgetCounter.class).getDay().getCount();
    }

    private void awaitSpent(String path, String amount) {
        awaitCondition(() -> spent(path).compareTo(new BigDecimal(amount)) >= 0);
    }

    private static void assertCapExhausted(Response response) {
        assertEquals(429, response.status(), response.body());
        assertEquals("cap_exhausted", errorCode(response));
        assertNotNull(response.headers().get("retry-after"));
        assertFalse(response.body().contains("projA"), "the message must not name the cap: " + response.body());
    }

    private static void assertBudgetExhausted(Response response) {
        assertEquals(429, response.status(), response.body());
        assertEquals("budget_exhausted", errorCode(response));
    }
}
