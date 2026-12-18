package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A decision API call of a key bound to a budget (decision-apis "Limits checked before the call"): the refusals are the plain DIAL
 * answers, and the origin is not called; a budget that covers the call pays it.
 */
class DecisionsBudgetApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/decisions-budget.json";
    private static final String PATH = "/openai/v1/decisions";
    private static final String BODY = "{\"model\":\"d-base\",\"input\":\"hi\"}";
    private static final String ANSWER = "{\"usage\":{\"input_tokens\":10,\"output_tokens\":10,\"total_tokens\":20}}";

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void withdrawnBudgetRefusesBeforeTheOrigin() {
        AtomicInteger originCalls = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, request -> {
                originCalls.incrementAndGet();
                return TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json");
            });

            // the key is bound to IMF/key:imf-app, which no policy covers
            Response response = send(HttpMethod.POST, PATH, null, BODY, "Content-Type", "application/json", "api-key", "imf-secret");

            assertEquals(403, response.status(), response.body());
            assertEquals("no_budget", ProxyUtil.MAPPER.readTree(response.body()).get("error").get("code").asText());
            assertEquals(0, originCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void coveringBudgetPaysTheCall() {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/IMF/apps", null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": [], "cost": { "day": 10 } }
                """, "authorization", "admin"), 200);
        AtomicInteger originCalls = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, request -> {
                originCalls.incrementAndGet();
                return TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json");
            });

            Response response = send(HttpMethod.POST, PATH, null, BODY, "Content-Type", "application/json", "api-key", "imf-secret");

            assertEquals(200, response.status(), response.body());
            assertEquals(1, originCalls.get());
            // the call is charged: a cost row is written under the budget bound to the key
            ResourceDescriptor row = ResourceDescriptorFactory.fromDecoded(ResourceTypes.LIMIT, ResourceDescriptor.PLATFORM_BUCKET,
                    ResourceDescriptor.PLATFORM_LOCATION, "IMF/budgets/key:imf-app/_/d-base/costs");
            awaitCondition(() -> dial.getProxy().getResourceService().hasResource(row));
            assertTrue(dial.getProxy().getResourceService().hasResource(row));
        }
    }
}
