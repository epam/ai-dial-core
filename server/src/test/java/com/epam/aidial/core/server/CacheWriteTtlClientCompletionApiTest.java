package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.token.TokenUsage;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CacheWriteTtlClientCompletionApiTest extends ResourceBaseTest {

    private static final String PATH = "/openai/v1/responses";

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("backgroundJob", new JsonObject().put("initialPollIntervalMs", 300000)
                .put("schedulerTickIntervalMs", 200));
    }

    @Test
    @DialConfigLocation("dial-config/cache-write-ttl.json")
    void testClientCompletion() {
        AtomicInteger originGets = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            if ("POST".equals(request.getMethod())) {
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"queued\",\"output\":[]}",
                        "Content-Type", "application/json");
            }
            originGets.incrementAndGet();
            return TestWebServer.createResponse(200, """
                    {"id":"resp_1","object":"response","status":"completed","output":[],"usage":{
                    "input_tokens":7000,"output_tokens":0,"total_tokens":7000,"input_tokens_details":{
                    "cache_write_tokens":7000,"cache_write_tokens_details":{"ttl_30m_tokens":3000,"ttl_12h_tokens":4000}}}}
                    """, "Content-Type", "application/json");
        })) {
            Response created = send(HttpMethod.POST, PATH, null,
                    "{\"model\":\"ttl-model\",\"input\":\"hi\",\"store\":true,\"background\":true}",
                    "api-key", "proxyKey1", "content-type", "application/json");
            verify(created, 200);
            String responseId = new JsonObject(created.body()).getString("id");
            verify(send(HttpMethod.GET, PATH + "/" + responseId, null, null, "api-key", "proxyKey1"), 200);
            awaitCondition(() -> rows().size() == 1);
            TokenUsage usage = rows().get(0).getTokenUsage();
            assertEquals(Map.of("12h", 4000L, "30m", 3000L), usage.getCacheWriteTokensByTtl());
            assertEquals(Long.valueOf(7000), usage.getCacheWriteTokensForAnalytics());
            assertEquals(0, new BigDecimal("13750").compareTo(usage.getCost()));
            assertFalse(dial.getProxy().getBackgroundJobService().isJobActive(responseId));
            assertEquals(1, originGets.get());

            Response spent = send(HttpMethod.GET, "/v1/deployments/ttl-model/usage", null, null, "api-key", "proxyKey1");
            verify(spent, 200);
            Object used = new JsonObject(spent.body()).getJsonObject("dayCostStats").getValue("used");
            assertEquals(0, new BigDecimal("13750").compareTo(new BigDecimal(used.toString())));
        }
    }

    private List<AnalyticsLogContext> rows() {
        return List.copyOf(analyticsRows).stream().filter(row -> "ttl-model".equals(row.getDeploymentName())).toList();
    }
}
