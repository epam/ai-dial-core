package com.epam.aidial.core.server;

import com.epam.aidial.core.server.limiter.budget.BudgetCheck;
import com.epam.aidial.core.server.limiter.budget.BudgetPayer;
import com.epam.aidial.core.server.limiter.budget.CostObject;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * API keys paid by budgets (specs: budget-subjects, budget-resolution, budget-counters, spending-refusals,
 * analytics-log). The file key {@code imf-secret}, id {@code keys/platform/imf-app} of project {@code platform-team}
 * and role {@code apps}, is bound to {@code IMF/apps}, which each test writes. Each call costs $0.50.
 */
class ApiKeyBudgetApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/api-key-budgets.json";
    private static final String IMF_KEY = "imf-secret";
    private static final String BOUND = "IMF/key:imf-app";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}";
    private static final String MESSAGES_BODY = "{\"model\":\"m\",\"max_tokens\":10,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    // --- budget-subjects and budget-resolution: the bound budget pays -----------------------------------------------

    @Test
    @DialConfigLocation(CONFIG)
    void testProjectApiPackagePaysWithoutHeader() {
        policy("IMF/apps", "\"*\"", "[]", "10");
        try (TestWebServer server = upstreams()) {
            Response response = chat("m", IMF_KEY);

            assertEquals(200, response.status(), response.body());
            BudgetPayer payer = payerOf("m");
            assertEquals(BOUND, payer.instance().id());
            assertEquals("IMF", payer.costObject());
            AnalyticsLogContext row = modelRow("m");
            assertEquals("IMF", row.getCostObject());
            assertEquals(CostObject.Source.KEY, row.getCostObjectSource());
            assertEquals("IMF/apps", row.getBudgetCheck().payer().instance().policyPath());
            awaitCondition(() -> hasRow("IMF/budgets/key:imf-app/_/m/costs"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSubjectShapeRowOfBoundKey() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);

            awaitCondition(() -> hasRow("IMF/budgets/key:imf-app/key:imf-app/m/costs"));
            // one row for the call, and no other under the budget's folder
            assertEquals(List.of("IMF/budgets/key:imf-app/key:imf-app/m/costs"), rowsUnder("IMF/budgets/"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationCalledByTheKeyIsPaidByItsBinding() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        AtomicReference<Response> callback = new AtomicReference<>();
        try (TestWebServer server = upstreams()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions",
                    request -> relay(callback, "m", request.getHeader("api-key")));

            verify(chat("app", IMF_KEY), 200);

            assertEquals(200, callback.get().status(), callback.get().body());
            assertEquals(BOUND, payerOf("m").instance().id());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testJwtCallerCannotIndicateTheKeysBudget() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertRefused(send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                    "content-type", "application/json", "authorization", "user@IMF", "X-DIAL-BUDGET", BOUND), 403, "no_budget");
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBoundBudgetNotCoveringIsRefusedEvenWhenAnotherWouldPay() {
        policy("IMF/apps", "[\"m2\"]", "[\"subject\"]", "10");
        roleBudget("IMF", "apps", "\"*\"");
        AtomicInteger upstreamCalls = new AtomicInteger();
        try (TestWebServer server = upstreams(upstreamCalls)) {
            Response response = chat("m", IMF_KEY);

            assertRefused(response, 403, "budget_not_applicable");
            assertEquals("Budget IMF/key:imf-app does not cover m", errorMessage(response));
            assertEquals(0, upstreamCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBoundBudgetUsedUp() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "0.5");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);
            awaitCondition(() -> hasRow("IMF/budgets/key:imf-app/key:imf-app/m/costs"));

            Response response = chat("m", IMF_KEY);

            assertRefused(response, 429, "budget_exhausted");
            assertNotNull(response.headers().get("retry-after"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testReboundMidSession() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        policy("IMF/apps-m2", "[\"m2\"]", "[\"subject\"]", "10");
        putRebindKey("IMF/apps");
        List<Response> callbacks = new ArrayList<>();
        try (TestWebServer server = upstreams()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                String key = request.getHeader("api-key");
                callbacks.add(send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                        "content-type", "application/json", "api-key", key));
                putRebindKey("IMF/apps-m2");
                callbacks.add(send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                        "content-type", "application/json", "api-key", key));
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });

            verify(chat("app", "rebind-secret"), 200);

            assertEquals(200, callbacks.get(0).status(), callbacks.get(0).body());
            assertRefused(callbacks.get(1), 403, "budget_not_applicable");
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWithdrawnBudgetRefusesAndKeepsTheKey() {
        try (TestWebServer server = upstreams()) {
            Response response = chat("m", IMF_KEY);

            assertRefused(response, 403, "no_budget");
            assertEquals("Budget IMF/key:imf-app bound to this key is withdrawn", errorMessage(response));
            verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", IMF_KEY), 200);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testModeOffChargesNothing() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        setMode("off");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);

            AnalyticsLogContext row = modelRow("m");
            assertEquals(null, row.getBudgetCheck());
            assertFalse(hasRow("IMF/budgets/key:imf-app/key:imf-app/m/costs"));
        }
    }

    // --- the budget headers on a key's call ------------------------------------------------------------------------

    @Test
    @DialConfigLocation(CONFIG)
    void testHeaderNamingAnotherBudget() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        AtomicInteger upstreamCalls = new AtomicInteger();
        try (TestWebServer server = upstreams(upstreamCalls)) {
            assertRefused(chat("m", IMF_KEY, "X-DIAL-BUDGET", "IMF/TKT-1"), 400, "budget_mismatch");
            assertEquals(0, upstreamCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testHeaderNamingTheBoundBudget() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY, "X-DIAL-BUDGET", BOUND), 200);
            assertEquals(BOUND, payerOf("m").instance().id());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMalformedHeaderFromBoundKeyInOff() {
        setMode("off");
        try (TestWebServer server = upstreams()) {
            assertRefused(chat("m", IMF_KEY, "X-DIAL-BUDGET", "x"), 400, "budget_mismatch");
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBudgetMismatchMessageOnMessages() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            Response response = send(HttpMethod.POST, "/anthropic/v1/messages", null, MESSAGES_BODY, "content-type", "application/json",
                    "api-key", IMF_KEY, "anthropic-version", "2023-06-01", "X-DIAL-BUDGET", "IMF/TKT-1");

            assertRefused(response, 400, "budget_mismatch");
            assertEquals("This key is paid by its budget IMF/key:imf-app; do not send X-DIAL-BUDGET or send that budget",
                    errorMessage(response));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCostObjectHeaderFromBoundKeyIsIgnored() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY, "X-DIAL-COST-OBJECT", "EDU"), 200);
            assertEquals("IMF", payerOf("m").costObject());
        }
    }

    // --- unbound keys in shadow --------------------------------------------------------------------------------------

    @Test
    @DialConfigLocation(CONFIG)
    void testRoleRuleReachesUsersAndKeysInShadow() {
        String secret = unboundKeyInShadow("user");
        roleBudget("EDU", "user", "\"*\"");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", secret), 200);
            BudgetPayer keyPayer = payerOf("m");
            assertEquals("EDU/roles-user", keyPayer.instance().id());
            assertEquals("key:edu-app", keyPayer.userId());

            analyticsRows.clear();
            verify(send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                    "content-type", "application/json", "authorization", "user@EDU"), 200);
            BudgetPayer userPayer = payerOf("m");
            assertEquals("EDU/roles-user", userPayer.instance().id());
            assertEquals("user", userPayer.userId());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testClaimRuleDoesNotReachUnboundKeyInShadow() {
        String secret = unboundKeyInShadow("user");
        claimBudget("EDU");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", secret), 200);

            // the would-be refusal, which shadow meters and logs with the key id
            assertEquals(BudgetCheck.Outcome.NO_BUDGET, modelRow("m").getBudgetCheck().outcome());
            assertTrue(rowsUnder("EDU/budgets/").isEmpty());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMalformedHeaderFromUnboundKeyIsIgnored() {
        String secret = unboundKeyInShadow("user");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", secret, "X-DIAL-BUDGET", "x"), 200);
        }
    }

    // --- the role cost limit ------------------------------------------------------------------------------------------

    @Test
    @DialConfigLocation(CONFIG)
    void testRoleCostLimitStillAppliesToKeysInShadow() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "100");
        setMode("shadow");
        roleSpend("Keys/platform-team/", "10");
        try (TestWebServer server = upstreams()) {
            assertEquals(429, chat("m", IMF_KEY).status());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRoleCostLimitIsOffForBoundKeysInEnforce() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "100");
        roleSpend("Keys/platform-team/", "10");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);
        }
    }

    // --- budget-resolution: spent money does not refuse an unpriced model --------------------------------------------

    @Test
    @DialConfigLocation(CONFIG)
    void testUnpricedModelIsPaidByTheUsedUpBinding() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "0.5");
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);
            awaitCondition(() -> hasRow("IMF/budgets/key:imf-app/key:imf-app/m/costs"));
            // the priced model with the same budget: see testBoundBudgetUsedUp
            assertRefused(chat("m", IMF_KEY), 429, "budget_exhausted");

            verify(chat("free", IMF_KEY), 200);

            assertEquals(BOUND, payerOf("free").instance().id());
            assertEquals("IMF", modelRow("free").getCostObject());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBoundBudgetNotCoveringTheUnpricedModel() {
        policy("IMF/apps", "[\"m\"]", "[\"subject\"]", "10");
        try (TestWebServer server = upstreams()) {
            assertRefused(chat("free", IMF_KEY), 403, "budget_not_applicable");
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testShadowLogsNoWouldBeRejectionForTheUnpricedModel() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "0.5");
        setMode("shadow");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try (TestWebServer server = upstreams()) {
            verify(chat("m", IMF_KEY), 200);
            awaitCondition(() -> hasRow("IMF/budgets/key:imf-app/key:imf-app/m/costs"));
            // the test settings turn metrics off, so the global registry records nothing without a registry of its own
            Metrics.addRegistry(registry);

            verify(chat("free", IMF_KEY), 200);

            assertEquals(0, registry.counter("dial_budget_rejections_total", "reason", "budget_exhausted", "mode", "shadow").count());
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRoleCostLimitSkipsTheUnpricedModelInShadow() {
        policy("IMF/apps", "\"*\"", "[\"subject\"]", "100");
        setMode("shadow");
        roleSpend("Keys/platform-team/", "100");
        try (TestWebServer server = upstreams()) {
            assertEquals(429, chat("m", IMF_KEY).status());
            verify(chat("free", IMF_KEY), 200);
        }
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private Response chat(String deployment, String apiKey, String... headers) {
        List<String> all = new ArrayList<>(List.of("content-type", "application/json", "api-key", apiKey));
        all.addAll(List.of(headers));
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY, all.toArray(String[]::new));
    }

    private MockResponse relay(AtomicReference<Response> callback, String model, String apiKey) {
        Response answer = send(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", apiKey);
        callback.set(answer);
        return TestWebServer.createResponse(answer.status(), answer.body(), "Content-Type", "application/json");
    }

    private TestWebServer upstreams() {
        return upstreams(null);
    }

    private TestWebServer upstreams(AtomicInteger calls) {
        TestWebServer server = new TestWebServer(4848, null);
        for (String model : List.of("m", "m2", "free")) {
            server.map(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", request -> {
                if (calls != null) {
                    calls.incrementAndGet();
                }
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });
        }
        return server;
    }

    private void policy(String path, String object, String per, String day) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + path, null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": %s, "per": %s, "cost": { "day": %s } }
                """.formatted(object, per, day), "authorization", "admin"), 200);
    }

    /**
     * The policy {@code roles-<role>} assigned in the cost object to everyone holding the role, users and keys.
     */
    private void roleBudget(String costObject, String role, String object) {
        policy("roles-" + role, object, "[\"subject\"]", "10");
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + costObject + "/roles-" + role, null, """
                { "policy": "roles-%s", "costObject": "%s",
                  "subject": [ { "source": "roles", "function": "CONTAIN", "targets": ["%s"] } ] }
                """.formatted(role, costObject, role), "authorization", "admin"), 200);
    }

    private void claimBudget(String costObject) {
        policy("everyone", "\"*\"", "[\"subject\"]", "10");
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + costObject + "/everyone", null, """
                { "policy": "everyone", "costObject": "%s", "subject": [ { "source": "sub", "function": "TRUE" } ] }
                """.formatted(costObject), "authorization", "admin"), 200);
    }

    private void setMode(String mode) {
        verify(send(HttpMethod.PUT, "/v1/settings/platform/global", null, "{\"spendingLimits\": {\"mode\": \"" + mode + "\"}}",
                "authorization", "admin"), 200);
    }

    /**
     * Writes the unbound key {@code keys/platform/edu-app} of project {@code EDU} with the role, while the mode is off,
     * then turns {@code shadow} on.
     */
    private String unboundKeyInShadow(String role) {
        setMode("off");
        verify(send(HttpMethod.PUT, "/v1/keys/platform/edu-app", null, """
                {"key": "edu-secret", "project": "EDU", "roles": ["%s"]}
                """.formatted(role), "authorization", "admin"), 200);
        setMode("shadow");
        return "edu-secret";
    }

    private void putRebindKey(String policy) {
        verify(send(HttpMethod.PUT, "/v1/keys/platform/rebind-app", null, """
                {"key": "rebind-secret", "project": "platform-team", "roles": ["apps"],
                 "budget": {"policy": "%s", "costObject": "IMF"}}
                """.formatted(policy), "authorization", "admin"), 200);
    }

    private void roleSpend(String bucket, String dollars) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromEntityPath(ResourceTypes.LIMIT, bucket, bucket, "costs");
        dial.getProxy().getResourceService().computeResource(descriptor, json -> {
            com.epam.aidial.core.server.limiter.CostRateLimit limit = json == null
                    ? new com.epam.aidial.core.server.limiter.CostRateLimit()
                    : ProxyUtil.convertToObject(json, com.epam.aidial.core.server.limiter.CostRateLimit.class);
            limit.add(System.currentTimeMillis(), new com.epam.aidial.core.config.RateLimitSchedule(), new java.math.BigDecimal(dollars));
            return ProxyUtil.convertToString(limit);
        });
    }

    private boolean hasRow(String path) {
        ResourceDescriptor row = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, path);
        return dial.getProxy().getResourceService().hasResource(row);
    }

    private List<String> rowsUnder(String folder) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, folder);
        return dial.getProxy().getResourceService().listResources(descriptor, page -> { }).stream()
                .map(item -> item.getKey().getDescriptor().getAbsoluteFilePath()
                        .substring(item.getKey().getDescriptor().getAbsoluteFilePath().indexOf(folder)))
                .sorted()
                .toList();
    }

    private BudgetPayer payerOf(String model) {
        awaitCondition(() -> modelRowOrNull(model) != null && modelRowOrNull(model).getBudgetCheck() != null
                && modelRowOrNull(model).getBudgetCheck().payer() != null);
        return modelRowOrNull(model).getBudgetCheck().payer();
    }

    private AnalyticsLogContext modelRow(String model) {
        awaitCondition(() -> modelRowOrNull(model) != null);
        return modelRowOrNull(model);
    }

    private AnalyticsLogContext modelRowOrNull(String model) {
        List<AnalyticsLogContext> rows = List.copyOf(analyticsRows);
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (model.equals(rows.get(i).getDeploymentName())) {
                return rows.get(i);
            }
        }
        return null;
    }

    @SneakyThrows
    private static String errorMessage(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body()).get("error").get("message").asText();
    }

    @SneakyThrows
    private static void assertRefused(Response response, int status, String code) {
        assertEquals(status, response.status(), response.body());
        assertEquals(code, ProxyUtil.MAPPER.readTree(response.body()).get("error").get("code").asText(), response.body());
    }
}
