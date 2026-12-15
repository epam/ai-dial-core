package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code per} shapes of a budget: pools and object slices (specs: budget-counters, budget-coverage, user-limits).
 * {@code strong} is an alias of {@code m} through the router {@code r1}, {@code hi-end} of {@code m2}; the package
 * {@code tiers} holds both. Each call costs $0.50.
 */
class BudgetPerShapesApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/budget-chain-coverage.json";
    private static final String ALICE = "path:alice@projA";
    private static final String BOB = "path:bob@projA";
    private static final String MANAGER = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Manager"] } ]""";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @Test
    @DialConfigLocation(CONFIG)
    void testPoolIsSharedByTwoCallers() {
        budget("projA/pool", "\"*\"", "[]", "1");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("m", BOB).status());

            assertBudgetExhausted(chat("m", ALICE));
            assertBudgetExhausted(chat("m", BOB));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPoolRowIsKeptUnderTheSharedKey() {
        budget("projA/pool", "\"*\"", "[]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            assertEquals(200, chat("m", BOB).status());

            awaitCondition(() -> hasRow("projA/budgets/pool/_/m/costs"));
            assertAmount("1", entry("model-policy-projA-pool", ALICE, null).get("day").get("used"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPoolStatsShowTheSamePotToEveryone() {
        budget("projA/pool", "\"*\"", "[]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/pool/_/m/costs"));

            JsonNode bob = entry("model-policy-projA-pool", BOB, null);
            assertAmount("0.5", bob.get("day").get("used"));
            assertFalse(bob.has("per"));
            assertFalse(bob.has("slice"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSubjectShapeKeepsItsPath() {
        budget("projA/own", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("m", ALICE).status());

            awaitCondition(() -> hasRow("projA/budgets/own/alice/m/costs"));
            assertAmount("0", entry("model-policy-projA-own", BOB, null).get("day").get("used"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAmountPerObjectCountsTiersApart() {
        tiers();
        budget("projA/tier", "\"@tiers\"", "[\"object\"]", "1");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            assertEquals(200, chat("strong", BOB).status());
            awaitCondition(() -> hasRow("projA/budgets/tier/_/strong/m/costs"));

            assertBudgetExhausted(chat("strong", ALICE));
            assertEquals(200, chat("hi-end", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/tier/_/hi-end/m2/costs"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSubjectAndObjectKeepsPerUserSlices() {
        tiers();
        budget("projA/slice", "\"@tiers\"", "[\"subject\", \"object\"]", "1");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            assertEquals(200, chat("strong", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/slice/alice/strong/m/costs"));

            assertBudgetExhausted(chat("strong", ALICE));
            assertEquals(200, chat("strong", BOB).status());
            assertEquals(200, chat("hi-end", ALICE).status());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testObjectSlicesAreListedInTheStats() {
        tiers();
        budget("projA/tier", "\"@tiers\"", "[\"object\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/tier/_/strong/m/costs"));

            JsonNode strong = entry("model-policy-projA-tier", BOB, "strong");
            JsonNode hiEnd = entry("model-policy-projA-tier", BOB, "hi-end");
            assertAmount("0.5", strong.get("day").get("used"));
            assertAmount("0", hiEnd.get("day").get("used"));
            assertEquals("[\"object\"]", strong.get("per").toString());
            assertEquals(2, entries("model-policy-projA-tier", BOB).size());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSubjectAndObjectSlicesAreListedPerCaller() {
        tiers();
        budget("projA/slice", "\"@tiers\"", "[\"subject\", \"object\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/slice/alice/strong/m/costs"));

            assertAmount("0.5", entry("model-policy-projA-slice", ALICE, "strong").get("day").get("used"));
            assertAmount("0", entry("model-policy-projA-slice", BOB, "strong").get("day").get("used"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWildcardObjectListsOnlySlicesThatSpent() {
        budget("projA/all", "\"*\"", "[\"object\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(200, chat("strong", ALICE).status());
            awaitCondition(() -> hasRow("projA/budgets/all/_/m/m/costs"));

            List<JsonNode> entries = entries("model-policy-projA-all", ALICE);
            assertEquals(1, entries.size());
            assertEquals("m", entries.get(0).get("slice").asText());
        }
    }

    private Response chat(String deployment, String caller) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "authorization", caller);
    }

    private TestWebServer upstreams() {
        TestWebServer server = new TestWebServer(4848, null);
        for (String model : List.of("m", "m2")) {
            server.map(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", 200, CHAT_ANSWER, "Content-Type", "application/json");
        }
        server.map(HttpMethod.POST, "/decide", 200, "{\"candidates\": [\"claude-opus-vertex\"]}", "Content-Type", "application/json");
        return server;
    }

    private void tiers() {
        verify(send(HttpMethod.PUT, "/v1/packages/platform/tiers", null, "{ \"deployments\": [\"strong\", \"hi-end\"] }",
                "authorization", "admin"), 200);
    }

    private void budget(String instanceId, String object, String per, String amount) {
        String costObject = instanceId.substring(0, instanceId.indexOf('/'));
        String policy = "model-policy-" + instanceId.replace('/', '-');
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + policy, null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": %s, "per": %s,
                  "cost": { "day": %s, "month": %s } }
                """.formatted(object, per, amount, amount), "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + instanceId, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s }
                """.formatted(policy, costObject, MANAGER), "authorization", "admin"), 200);
    }

    private boolean hasRow(String path) {
        ResourceDescriptor row = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path);
        return dial.getProxy().getResourceService().hasResource(row);
    }

    /**
     * The entries of the policy in {@code GET /v1/user/limits} of the caller.
     */
    @SneakyThrows
    private List<JsonNode> entries(String policy, String caller) {
        Response response = send(HttpMethod.GET, "/v1/user/limits", null, null, "authorization", caller);
        assertEquals(200, response.status(), response.body());
        List<JsonNode> entries = new ArrayList<>();
        for (JsonNode budget : ProxyUtil.MAPPER.readTree(response.body()).get("budgets")) {
            if (policy.equals(budget.get("policy").asText())) {
                entries.add(budget);
            }
        }
        return entries;
    }

    private JsonNode entry(String policy, String caller, String slice) {
        return entries(policy, caller).stream()
                .filter(entry -> slice == null ? !entry.has("slice") : slice.equals(entry.get("slice").asText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No entry of policy " + policy + " and slice " + slice));
    }

    @SneakyThrows
    private static void assertBudgetExhausted(Response response) {
        assertEquals(429, response.status(), response.body());
        assertEquals("budget_exhausted", ProxyUtil.MAPPER.readTree(response.body()).get("error").get("code").asText());
        assertTrue(response.body().contains("budget"));
    }

    private static void assertAmount(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), actual.toString());
    }
}
