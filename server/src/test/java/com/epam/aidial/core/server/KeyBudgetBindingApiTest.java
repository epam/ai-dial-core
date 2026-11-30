package com.epam.aidial.core.server;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.server.limiter.CostRateLimit;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A key's budget binding on its write paths (spec: key-budget-binding). The mode is {@code off} unless a test sets
 * it; the file key {@code imf-file-secret} is bound to {@code IMF/apps}, and {@code proxyKey1} is unbound.
 */
class KeyBudgetBindingApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/key-budget-binding.json";
    private static final String APPS_POLICY = """
            { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": ["subject"],
              "cost": { "day": 10, "month": 10 } }
            """;

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void testKeyWrittenWithBinding() {
        policy("IMF/apps", APPS_POLICY);

        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}"), 200);

        JsonNode read = ProxyUtil.MAPPER.readTree(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, null,
                "authorization", "admin").body());
        assertEquals("IMF/apps", read.get("budget").get("policy").asText());
        assertEquals("IMF", read.get("budget").get("costObject").asText());
        assertEquals("IMF/apps", instance("IMF", "IMF/key:imf-app").orElseThrow().policyPath());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMalformedBindingIsRefused() {
        verify(putKey("imf-app", "\"IMF/apps\""), 400);
        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"a/b\"}"), 400);
        verify(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, null, "authorization", "admin"), 404);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBindingNamesBindablePolicy() {
        Response missing = putKey("imf-app", "{\"policy\": \"IMF/nope\", \"costObject\": \"IMF\"}");
        verify(missing, 422);
        assertTrue(missing.body().contains("IMF/nope"), missing.body());

        policy("IMF/users", APPS_POLICY.replace("\"per\"", "\"subject\": [{\"source\": \"sub\", \"function\": \"TRUE\"}], \"per\""));
        verify(putKey("imf-app", "{\"policy\": \"IMF/users\", \"costObject\": \"IMF\"}"), 422);

        policy("EDU/apps", APPS_POLICY);
        verify(putKey("imf-app", "{\"policy\": \"EDU/apps\", \"costObject\": \"IMF\"}"), 422);

        policy("apps", APPS_POLICY);
        verify(putKey("imf-app", "{\"policy\": \"apps\", \"costObject\": \"IMF\"}"), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRebindAndDelete() {
        policy("IMF/apps", APPS_POLICY);
        policy("IMF/apps-gold", APPS_POLICY.replace("\"day\": 10", "\"day\": 20"));
        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}"), 200);

        verify(putKey("imf-app", "{\"policy\": \"IMF/apps-gold\", \"costObject\": \"IMF\"}"), 200);
        assertEquals("IMF/apps-gold", instance("IMF", "IMF/key:imf-app").orElseThrow().policyPath());
        verify(send(HttpMethod.GET, "/v1/policy_assignments/platform/IMF/key:imf-app", null, null, "authorization", "admin"), 404);

        verify(send(HttpMethod.DELETE, "/v1/keys/platform/imf-app", null, null, "authorization", "admin"), 204);
        assertTrue(instance("IMF", "IMF/key:imf-app").isEmpty());
        verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", "imf-secret"), 401);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFileKeyBinding() {
        assertTrue(instance("IMF", "IMF/key:imf-file").isEmpty());

        policy("IMF/apps", APPS_POLICY);

        assertEquals("IMF/apps", instance("IMF", "IMF/key:imf-file").orElseThrow().policyPath());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetRequiredByMode() {
        verify(putKey("plain-app", null), 200);
        verify(putKey("dormant-app", "{\"policy\": \"IMF/nope\", \"costObject\": \"IMF\"}"), 422);

        verify(send(HttpMethod.PUT, "/v1/settings/platform/global", null, "{\"spendingLimits\": {\"mode\": \"shadow\"}}",
                "authorization", "admin"), 200);

        Response unbound = putKey("new-app", null);
        verify(unbound, 400);
        assertTrue(unbound.body().contains("budget is required"), unbound.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSwitchingToEnforceWithUnboundKeyIsRefused() {
        Response response = send(HttpMethod.PUT, "/v1/settings/platform/global", null, "{\"spendingLimits\": {\"mode\": \"enforce\"}}",
                "authorization", "admin");

        verify(response, 409);
        assertTrue(response.body().contains("a file key of project test"), response.body());
        assertEquals("off", dial.getProxy().getConfigStore().get().getSpendingLimits().getMode().toValue());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPolicyDeleteKeepsTheBoundKey() {
        policy("IMF/apps", APPS_POLICY);
        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}"), 200);

        verify(send(HttpMethod.DELETE, "/v1/policies/platform/IMF/apps", null, null, "authorization", "admin"), 204);

        verify(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, null, "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", "imf-secret"), 200);
        assertTrue(instance("IMF", "IMF/key:imf-app").isEmpty());
    }

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void testManifestBindsKeyToPolicyOfTheSameBatch() {
        String body = """
                { "manifests": [
                  { "kind": "Key", "name": "keys/platform/imf-app",
                    "spec": { "key": "imf-secret", "project": "IMF", "role": "apps",
                              "budget": { "policy": "IMF/apps", "costObject": "IMF" } } },
                  { "kind": "Policy", "name": "policies/platform/IMF/apps", "spec": %s }
                ] }
                """.formatted(APPS_POLICY);

        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");

        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals("policies/platform/IMF/apps", results.get(0).get("entityId").asText(), response.body());
        assertEquals("APPLIED", results.get(1).get("status").asText(), response.body());
        assertEquals("IMF/apps", instance("IMF", "IMF/key:imf-app").orElseThrow().policyPath());
    }

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void testCounterCopyKeepsThisPeriodsSpendOnce() {
        policy("IMF/apps", APPS_POLICY);
        roleSpend("Keys/IMF/", "m/costs", "5");

        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}", "copyCounters=true"), 200);
        assertEquals(0, new BigDecimal("5").compareTo(rowAmount("IMF/budgets/key:imf-app/key:imf-app/m/costs", "day")));
        assertEquals(0, new BigDecimal("5").compareTo(rowAmount("IMF/budgets/key:imf-app/key:imf-app/m/costs", "month")));

        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}", "copyCounters=true"), 200);
        assertEquals(0, new BigDecimal("5").compareTo(rowAmount("IMF/budgets/key:imf-app/key:imf-app/m/costs", "month")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCounterCopyRefusedForBudgetKeptPerObject() {
        policy("IMF/tiers", APPS_POLICY.replace("[\"subject\"]", "[\"object\"]"));

        verify(putKey("imf-app", "{\"policy\": \"IMF/tiers\", \"costObject\": \"IMF\"}", "copyCounters=true"), 400);
        verify(putKey("imf-app", null, "copyCounters=true"), 400);
        verify(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, null, "authorization", "admin"), 404);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWithoutTheFlagRowsStartFromZero() {
        policy("IMF/apps", APPS_POLICY);
        roleSpend("Keys/IMF/", "m/costs", "5");

        verify(putKey("imf-app", "{\"policy\": \"IMF/apps\", \"costObject\": \"IMF\"}"), 200);

        assertEquals(null, dial.getProxy().getResourceService().getResource(row("IMF/budgets/key:imf-app/key:imf-app/m/costs")));
    }

    private void roleSpend(String bucket, String path, String dollars) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromEntityPath(ResourceTypes.LIMIT, bucket, bucket, path);
        dial.getProxy().getResourceService().computeResource(descriptor, json -> {
            CostRateLimit limit = new CostRateLimit();
            limit.add(System.currentTimeMillis(), new RateLimitSchedule(), new BigDecimal(dollars));
            return ProxyUtil.convertToString(limit);
        });
    }

    @SneakyThrows
    private BigDecimal rowAmount(String path, String window) {
        String json = dial.getProxy().getResourceService().getResource(row(path));
        return new BigDecimal(ProxyUtil.MAPPER.readTree(json).get(window).get("count").asText());
    }

    private static ResourceDescriptor row(String path) {
        return ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path);
    }

    private Response putKey(String name, String budget) {
        return putKey(name, budget, null);
    }

    private Response putKey(String name, String budget, String query) {
        String binding = budget == null ? "" : ", \"budget\": " + budget;
        return send(HttpMethod.PUT, "/v1/keys/platform/" + name, query, """
                {"key": "%s", "project": "IMF", "role": "apps"%s}
                """.formatted(name.replace("-app", "") + "-secret", binding), "authorization", "admin");
    }

    private void policy(String path, String body) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + path, null, body, "authorization", "admin"), 200);
    }


    private Optional<BudgetInstance> instance(String costObject, String id) {
        return dial.getProxy().getConfigStore().get().getCostObjectIndex().getInstances(costObject).stream()
                .filter(instance -> instance.id().equals(id))
                .findFirst();
    }
}
