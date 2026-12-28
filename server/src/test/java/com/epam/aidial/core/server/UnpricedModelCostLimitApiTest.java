package com.epam.aidial.core.server;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.server.limiter.CostRateLimit;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import io.vertx.core.http.HttpMethod;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The role cost limit and unpriced models (spec: app-to-model-accounting, "Unpriced model"). Key {@code proxyKey1} of project
 * {@code spent} has spent its role's whole month cost limit in every test.
 */
class UnpricedModelCostLimitApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/unpriced-model-cost-limit.json";
    private static final String KEY = "proxyKey1";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}";

    @Test
    @DialConfigLocation(CONFIG)
    void testModelWithoutPricingOverTheCostLimit() {
        spendMonth();
        AtomicInteger upstreamCalls = new AtomicInteger();
        try (TestWebServer server = upstreams(upstreamCalls)) {
            verify(chat("free"), 200);
            assertEquals(1, upstreamCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPricedModelOverTheCostLimit() {
        spendMonth();
        AtomicInteger upstreamCalls = new AtomicInteger();
        try (TestWebServer server = upstreams(upstreamCalls)) {
            verify(chat("gpt-4"), 429);
            assertEquals(0, upstreamCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testZeroRates() {
        spendMonth();
        try (TestWebServer server = upstreams(null)) {
            verify(chat("zero"), 200);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDecisionTreeWithPricedBranch() {
        spendMonth();
        try (TestWebServer server = upstreams(null)) {
            verify(chat("tiered"), 429);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testUnitCoreDoesNotPrice() {
        spendMonth();
        try (TestWebServer server = upstreams(null)) {
            verify(chat("img"), 200);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTokenLimitStillApplies() {
        spendMonth();
        try (TestWebServer server = upstreams(null)) {
            // the answer reports 20 tokens against a 10 tokens/minute limit
            verify(chat("free"), 200);
            awaitCondition(() -> chat("free").status() == 429);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApplicationCallingAnUnpricedModel() {
        spendMonth();
        AtomicReference<Response> callback = new AtomicReference<>();
        try (TestWebServer server = upstreams(null)) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> relay(callback, request.getHeader("api-key")));

            verify(chat("app"), 200);

            assertEquals(200, callback.get().status(), callback.get().body());
        }
    }

    private Response chat(String deployment) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", KEY);
    }

    /**
     * The application's call to {@code free} with its per-request key.
     */
    private MockResponse relay(AtomicReference<Response> callback, String apiKey) {
        Response answer = send(HttpMethod.POST, "/openai/deployments/free/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", "api-key", apiKey);
        callback.set(answer);
        return TestWebServer.createResponse(answer.status(), answer.body(), "Content-Type", "application/json");
    }

    private static TestWebServer upstreams(AtomicInteger calls) {
        TestWebServer server = new TestWebServer(4848, null);
        for (String model : List.of("free", "zero", "tiered", "img", "gpt-4")) {
            server.map(HttpMethod.POST, "/openai/deployments/" + model + "/chat/completions", request -> {
                if (calls != null) {
                    calls.incrementAndGet();
                }
                return TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json");
            });
        }
        return server;
    }

    private void spendMonth() {
        String bucket = "Keys/spent/";
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromEntityPath(ResourceTypes.LIMIT, bucket, bucket, "costs");
        dial.getProxy().getResourceService().computeResource(descriptor, json -> {
            CostRateLimit limit = new CostRateLimit();
            limit.add(System.currentTimeMillis(), new RateLimitSchedule(), new BigDecimal("100"));
            return ProxyUtil.convertToString(limit);
        });
    }
}
