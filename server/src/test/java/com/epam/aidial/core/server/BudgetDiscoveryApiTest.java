package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.limiter.budget.BudgetCounterStore;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /v1/user/budgets} (spec: budget-discovery).
 */
class BudgetDiscoveryApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/user-budgets.json";
    private static final String KEY_CONFIG = "dial-config/api-key-budgets.json";
    private static final String PATH = "/v1/user/budgets";
    private static final String MANAGER = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Manager"] } ]""";
    private static final String DIRECTOR = """
            [ { "source": "title", "function": "EQUAL", "targets": ["Director"] } ]""";
    private static final String EVERYONE = """
            [ { "source": "sub", "function": "TRUE" } ]""";

    @Test
    @DialConfigLocation(CONFIG)
    void testProjectDefaultAndTicketAreListedWithTheDefaultMarked() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        policy("ticket", 20, "\"*\"", "[\"subject\"]");
        assign("projB/t-17", "ticket", MANAGER, "");
        assign("projA/eng-alice", "project", MANAGER, "");
        verify(send(HttpMethod.PUT, "/v1/user/budgets/default", null, "{\"budget\": \"projA/eng-alice\"}", "authorization", "user"), 200);

        JsonNode answer = budgets("user");

        assertEquals(List.of("projA/eng-alice", "projB/t-17"), field(answer.get("budgets"), "budget"));
        assertTrue(answer.get("budgets").get(0).get("default").asBoolean());
        assertFalse(answer.get("budgets").get(1).get("default").asBoolean());
        assertEquals("projA/eng-alice", answer.get("defaultBudget").asText());
        JsonNode first = answer.get("budgets").get(0);
        assertEquals("projA", first.get("costObject").asText());
        assertEquals("[\"subject\"]", first.get("per").toString());
        assertEquals(10, first.get("windows").get("day").get("total").asInt());
        assertEquals(0, first.get("windows").get("day").get("used").asInt());
        assertTrue(first.get("windows").get("month").has("resetsAt"));
        assertTrue(answer.get("autoBudgetSelection").asBoolean());
        assertFalse(answer.get("budgetMandatory").asBoolean());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testEntryNamesItsPolicyAndPriority() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        policy("ticket", 20, "\"*\"", "[\"subject\"]");
        assign("projA/eng-alice", "project", MANAGER, "");
        assign("projA/t-1", "ticket", MANAGER, "");

        JsonNode list = budgets("user").get("budgets");

        assertEquals(List.of("projA/eng-alice", "projA/t-1"), field(list, "budget"));
        assertEquals("project", list.get(0).get("policy").asText());
        assertEquals(10, list.get(0).get("priority").asInt());
        assertEquals("ticket", list.get(1).get("policy").asText());
        assertEquals(20, list.get(1).get("priority").asInt());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRepointedAssignmentKeepsItsBudgetAndSpend() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        policy("team", 20, "\"*\"", "[\"subject\"]");
        assign("projA/a", "project", MANAGER, "");
        assign("projA/b", "project", MANAGER, "");
        charge("projA", "projA/b", "user", null, "4");
        assign("projA/b", "team", MANAGER, "");

        JsonNode list = budgets("user").get("budgets");

        assertEquals(List.of("projA/a", "projA/b"), field(list, "budget"));
        assertEquals(List.of("project", "team"), field(list, "policy"));
        assertEquals(0, new BigDecimal("4").compareTo(list.get(1).get("windows").get("day").get("used").decimalValue()));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCostObjectIsTheCallersChargedOne() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        assign("projB/m1", "project", MANAGER, "");

        JsonNode answer = budgets("user@projA");

        assertEquals("projA", answer.get("costObject").asText());
        assertEquals(List.of("projA/m1", "projB/m1"), field(answer.get("budgets"), "budget"));
    }

    @Test
    @DialConfigLocation("dial-config/user-budgets-default.json")
    void testCostObjectFallsBackToTheDefault() {
        assertEquals("PERSONAL", budgets("user").get("costObject").asText());
    }

    @Test
    @DialConfigLocation("dial-config/budget-caps-off.json")
    void testNoCostObjectWhenSpendingLimitsOff() {
        assertFalse(budgets("user@projA").has("costObject"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoCostObjectForAnApiKey() {
        Response response = send(HttpMethod.GET, PATH, null, null, "api-key", "proxyKey1");
        verify(response, 200);

        assertFalse(readJson(response).has("costObject"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testExpiredAndForeignBudgetsAreNotListed() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/live", "project", MANAGER, "");
        assign("projA/expired", "project", MANAGER, ", \"expiresAt\": \"" + soon() + "\"");
        assign("projA/foreign", "project", DIRECTOR, "");
        awaitExpiry();

        assertEquals(List.of("projA/live"), field(budgets("user").get("budgets"), "budget"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoBudgetsGivesAnEmptyList() {
        JsonNode answer = budgets("user");

        assertTrue(answer.get("budgets").isEmpty());
        assertTrue(answer.get("defaultBudget").isNull());
    }

    @Test
    @DialConfigLocation("dial-config/budget-caps-off.json")
    void testSpendingLimitsOffGivesAnEmptyList() {
        assertTrue(budgets("user").get("budgets").isEmpty());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWindowsAreTheCallersSlice() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        charge("projA", "projA/m1", "user", null, "4");
        charge("projA", "projA/m1", "someone-else", null, "9");

        JsonNode windows = budgets("user").get("budgets").get(0).get("windows");

        assertEquals(0, new BigDecimal("4").compareTo(windows.get("day").get("used").decimalValue()));
        assertEquals(10, windows.get("day").get("total").asInt());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPerObjectBudgetHasSlices() {
        policy("tiers", 10, "[\"alpha\", \"beta\"]", "[\"object\"]");
        assign("projA/m1", "tiers", MANAGER, "");
        charge("projA", "projA/m1", "user", "alpha", "3");

        JsonNode budget = budgets("user").get("budgets").get(0);

        assertFalse(budget.has("windows"));
        assertEquals(List.of("alpha", "beta"), field(budget.get("slices"), "slice"));
        assertEquals(0, new BigDecimal("3").compareTo(budget.get("slices").get(0).get("windows").get("day").get("used").decimalValue()));
        assertEquals(0, budget.get("slices").get(1).get("windows").get("day").get("used").asInt());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPackagesAreNamedNeverExpanded() {
        verify(send(HttpMethod.PUT, "/v1/packages/platform/engineering", null, "{ \"deployments\": [\"weak\", \"strong\"] }",
                "authorization", "admin"), 200);
        policy("packaged", 10, "[\"gpt-6-luna\", \"@engineering\"]", "[\"subject\"]");
        assign("projA/m1", "packaged", MANAGER, "");

        JsonNode answer = budgets("user");

        assertEquals("[\"@engineering\",\"gpt-6-luna\"]", answer.get("budgets").get(0).get("packages").toString());
        assertFalse(answer.toString().contains("weak"));
        assertFalse(answer.toString().contains("strong"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDisplayNameFollowsTheAssignmentThenThePolicyThenTheBudget() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/plain", "project", MANAGER, "");
        assign("projA/named", "project", MANAGER, ", \"displayName\": \"Alice's budget\"");
        verify(send(HttpMethod.PUT, "/v1/policies/platform/titled", null, """
                { "priority": 20, "displayName": "Titled", "kind": "budget", "quantity": "cost", "object": "*",
                  "per": ["subject"], "cost": { "day": 1, "month": 1 } }
                """, "authorization", "admin"), 200);
        assign("projA/titled", "titled", MANAGER, "");

        JsonNode list = budgets("user").get("budgets");

        assertEquals(List.of("projA/named", "projA/plain", "projA/titled"), field(list, "budget"));
        assertEquals(List.of("Alice's budget", "projA/plain", "Titled"), field(list, "displayName"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAttachedAndStandaloneCapsAreListedWithTheirWindows() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        policy("opus-cap", null, "[\"opus\"]", "[\"subject\"]", "cap", "");
        assign("projA/opus-cap", "opus-cap", MANAGER, ", \"attachedTo\": \"projA/m1\"");
        verify(send(HttpMethod.PUT, "/v1/policies/platform/projA/ceiling", null, """
                { "kind": "cap", "quantity": "cost", "object": "*", "per": [], "cost": { "day": 100, "month": 100 },
                  "subject": %s, "costObject": "projA" }
                """.formatted(EVERYONE), "authorization", "admin"), 200);
        charge("projA", "projA/m1", "user", null, "1");

        JsonNode caps = budgets("user").get("budgets").get(0).get("caps");

        assertEquals(List.of("projA/ceiling", "projA/opus-cap"), field(caps, "cap"));
        assertFalse(caps.get(0).get("attached").asBoolean());
        assertEquals(100, caps.get(0).get("windows").get("day").get("total").asInt());
        assertTrue(caps.get(1).get("attached").asBoolean());
        assertEquals("[\"opus\"]", caps.get(1).get("packages").toString());
        assertEquals(10, caps.get(1).get("windows").get("day").get("total").asInt());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCapOfAnotherSubjectIsNotListed() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        verify(send(HttpMethod.PUT, "/v1/policies/platform/projA/directors", null, """
                { "kind": "cap", "quantity": "cost", "object": "*", "per": [], "cost": { "day": 100 },
                  "subject": %s, "costObject": "projA" }
                """.formatted(DIRECTOR), "authorization", "admin"), 200);

        assertTrue(budgets("user").get("budgets").get(0).get("caps").isEmpty());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWithdrawnDefaultMarksNothing() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        verify(send(HttpMethod.PUT, "/v1/user/budgets/default", null, "{\"budget\": \"projA/m1\"}", "authorization", "user"), 200);
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/projA/m1", null, """
                { "policy": "project", "costObject": "projA", "subject": %s, "expiresAt": "%s" }
                """.formatted(MANAGER, soon()), "authorization", "admin"), 200);
        awaitExpiry();

        JsonNode answer = budgets("user");

        assertTrue(answer.get("budgets").isEmpty());
        assertTrue(answer.get("defaultBudget").isNull());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPerRequestKeyReadsRootCallerBudgetsWithoutDefault() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        verify(send(HttpMethod.PUT, "/v1/user/budgets/default", null, "{\"budget\": \"projA/m1\"}", "authorization", "user@projA"), 200);
        ApiKeyData perRequestKey = new ApiKeyData();
        perRequestKey.setExtractedClaims(createClaims("user", "projA"));
        perRequestKey.setSourceDeployment("testapp");
        perRequestKey.setTraceId("trace-id");
        apiKeyStore.assignPerRequestApiKey(perRequestKey);

        Response response = send(HttpMethod.GET, PATH, null, null, "api-key", perRequestKey.getPerRequestKey());
        verify(response, 200);
        JsonNode answer = readJson(response);

        assertEquals(List.of("projA/m1"), field(answer.get("budgets"), "budget"));
        assertFalse(answer.get("budgets").get(0).get("default").asBoolean());
        assertTrue(answer.get("defaultBudget").isNull());
    }

    @Test
    @DialConfigLocation(KEY_CONFIG)
    void testKeyBoundToBudgetSeesItWithItsOwnWindows() {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/IMF/apps", null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": ["subject"], "cost": { "day": 10 } }
                """, "authorization", "admin"), 200);

        Response response = send(HttpMethod.GET, PATH, null, null, "api-key", "imf-secret");
        verify(response, 200);
        JsonNode list = readJson(response).get("budgets");

        assertEquals(List.of("IMF/key:imf-app"), field(list, "budget"));
        assertEquals(10, list.get(0).get("windows").get("day").get("total").asInt());
        assertFalse(list.get(0).get("default").asBoolean());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testKeyWithoutBindingGetsAnEmptyList() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");

        Response response = send(HttpMethod.GET, PATH, null, null, "api-key", "proxyKey1");
        verify(response, 200);

        assertTrue(readJson(response).get("budgets").isEmpty());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testInvalidCredentialsGet401() {
        verify(send(HttpMethod.GET, PATH, null, null, "api-key", "wrong"), 401);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testUnreadableCounterGivesNoPartialList() {
        policy("project", 10, "\"*\"", "[\"subject\"]");
        assign("projA/m1", "project", MANAGER, "");
        var proxy = dial.getProxy();
        var config = proxy.getConfigStore().get();
        var instance = config.getCostObjectIndex().getInstances("projA").get(0);
        charge("projA", "projA/m1", "user", null, "1");
        var resourceService = proxy.getResourceService();
        var descriptor = ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "projA/budgets/m1/user/budget-model/costs");
        assertTrue(resourceService.hasResource(descriptor), instance.id());
        resourceService.putResource(descriptor, "not json", EtagHeader.ANY);

        verify(send(HttpMethod.GET, PATH, null, null, "authorization", "user"), 500);
    }

    /**
     * An expiry the write accepts, as it is in the future, and that has passed by the time {@link #awaitExpiry} returns.
     */
    private static String soon() {
        return Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    @SneakyThrows
    private static void awaitExpiry() {
        Thread.sleep(3100);
    }

    private void policy(String name, int priority, String object, String per) {
        policy(name, priority, object, per, "budget", ", \"cost\": { \"day\": 10, \"month\": 100 }");
    }

    private void policy(String name, Integer priority, String object, String per, String kind, String cost) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + name, null, """
                { %s "kind": "%s", "quantity": "cost", "object": %s, "per": %s%s }
                """.formatted(priority == null ? "" : "\"priority\": " + priority + ",", kind, object, per,
                cost.isEmpty() ? ", \"cost\": { \"day\": 10, \"month\": 100 }" : cost), "authorization", "admin"), 200);
    }

    private void assign(String path, String policy, String subject, String extra) {
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + path, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s %s }
                """.formatted(policy, path.substring(0, path.indexOf('/')), subject, extra), "authorization", "admin"), 200);
    }

    /**
     * Charges the instance as the caller, through the counter store, as a call's cost pass does.
     */
    @SneakyThrows
    private void charge(String costObject, String instanceId, String userId, String object, String amount) {
        var proxy = dial.getProxy();
        var config = proxy.getConfigStore().get();
        var instance = config.getCostObjectIndex().getInstances(costObject).stream()
                .filter(candidate -> candidate.id().equals(instanceId)).findFirst().orElseThrow();
        new BudgetCounterStore(proxy.getTaskExecutor(), proxy.getResourceService())
                .charge(costObject, instance, userId, object, "budget-model", new BigDecimal(amount),
                        System.currentTimeMillis(), config.getRateLimitSchedule())
                .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private JsonNode budgets(String authorization) {
        Response response = send(HttpMethod.GET, PATH, null, null, "authorization", authorization);
        verify(response, 200);
        return readJson(response);
    }

    private static List<String> field(JsonNode array, String name) {
        List<String> values = new ArrayList<>();
        array.forEach(item -> values.add(item.get(name).asText()));
        return values;
    }

    @SneakyThrows
    private static JsonNode readJson(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body());
    }
}
