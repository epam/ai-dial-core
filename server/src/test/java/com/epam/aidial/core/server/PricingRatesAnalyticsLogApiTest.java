package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.service.BackgroundJobService;
import com.epam.aidial.core.server.token.AppliedRates;
import com.epam.aidial.core.server.token.TokenUsage;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The rates per token in the analytics row (spec: app-to-model-accounting, "Rates in the analytics row", "Which rates the
 * row carries" and "No rates without Core's price per token"). Model {@code m} prices prompt and completion tokens by a
 * {@code promptTokens > 200000} tree, {@code c} prices cache writes by TTL, {@code m3} has no pricing, {@code m4}'s
 * cache-read tree leaves a branch out and {@code pc} prices characters.
 */
class PricingRatesAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/pricing-rates.json";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String MESSAGES_PATH = "/anthropic/v1/messages";
    private static final AppliedRates LOW_TIER = new AppliedRates(new BigDecimal("0.000003"), new BigDecimal("0.000015"),
            new BigDecimal("0.0000003"), null, Map.of());

    @Test
    @DialConfigLocation(CONFIG)
    void aboveThreshold() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":250000,\"completion_tokens\":1000,\"total_tokens\":251000}"))) {
            verify(chat("m"), 200);

            TokenUsage usage = awaitRow("m").getTokenUsage();
            assertEquals(0, new BigDecimal("1.5225").compareTo(usage.getCost()));
            assertEquals(new AppliedRates(new BigDecimal("0.000006"), new BigDecimal("0.0000225"), new BigDecimal("0.0000003"), null, Map.of()),
                    usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void belowThreshold() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":1000,\"completion_tokens\":100,\"total_tokens\":1100}"))) {
            verify(chat("m"), 200);

            TokenUsage usage = awaitRow("m").getTokenUsage();
            assertEquals(0, new BigDecimal("0.0045").compareTo(usage.getCost()));
            assertEquals(LOW_TIER, usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void cacheRatesDefaultToPrompt() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":100,\"completion_tokens\":10,\"total_tokens\":110,"
                + "\"prompt_tokens_details\":{\"cached_tokens\":40,\"cache_write_tokens\":20}}"))) {
            verify(chat("m2"), 200);

            TokenUsage usage = awaitRow("m2").getTokenUsage();
            BigDecimal promptRate = new BigDecimal("0.000001");
            assertEquals(0, new BigDecimal("0.00012").compareTo(usage.getCost()));
            assertEquals(new AppliedRates(promptRate, new BigDecimal("0.000002"), promptRate, promptRate, Map.of()), usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void cacheWritesPerTtl() {
        try (TestWebServer server = upstream(messagesAnswer("\"cache_creation_input_tokens\":500,"
                + "\"cache_creation\":{\"ephemeral_5m_input_tokens\":200,\"ephemeral_1h_input_tokens\":300}"))) {
            verify(messages("c"), 200);

            AppliedRates rates = awaitRow("c").getTokenUsage().getRates();
            assertEquals(new AppliedRates(new BigDecimal("0.000003"), new BigDecimal("0.000015"), new BigDecimal("0.0000003"), null,
                    Map.of("1h", new BigDecimal("0.000006"), "5m", new BigDecimal("0.00000375"))), rates);
            // "Which rates the row carries", scenario "Every cache write in a TTL bucket"
            assertNull(rates.cacheWrite());
            assertEquals(List.of("1h", "5m"), List.copyOf(rates.cacheWriteByTtl().keySet()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void cacheWritesNoBucketCovers() {
        try (TestWebServer server = upstream(messagesAnswer("\"cache_creation_input_tokens\":400,"
                + "\"cache_creation\":{\"ephemeral_1h_input_tokens\":300}"))) {
            verify(messages("c"), 200);

            AppliedRates rates = awaitRow("c").getTokenUsage().getRates();
            assertEquals(Map.of("1h", new BigDecimal("0.000006")), rates.cacheWriteByTtl());
            assertEquals(new BigDecimal("0.00000375"), rates.cacheWrite());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void cacheReadTreeWithoutTheBranchTaken() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":1000,\"completion_tokens\":100,\"total_tokens\":1100}"))) {
            verify(chat("m4"), 200);

            BigDecimal promptRate = new BigDecimal("0.000003");
            assertEquals(new AppliedRates(promptRate, null, promptRate, null, Map.of()), awaitRow("m4").getTokenUsage().getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamReportsCostAndRates() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15,"
                + "\"cost\":0.5,\"rates\":{\"prompt\":9}}"))) {
            verify(chat("m3"), 200);

            TokenUsage usage = awaitRow("m3").getTokenUsage();
            assertEquals(new BigDecimal("0.5"), usage.getCost());
            assertNull(usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void zeroCost() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":0,\"completion_tokens\":0,\"total_tokens\":0}"))) {
            verify(chat("m2"), 200);

            TokenUsage usage = awaitRow("m2").getTokenUsage();
            assertNull(usage.getCost());
            assertNull(usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void modelWithoutPricing() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}"))) {
            verify(chat("m3"), 200);

            TokenUsage usage = awaitRow("m3").getTokenUsage();
            assertNull(usage.getCost());
            assertNull(usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void modelPricedPerCharacter() {
        try (TestWebServer server = upstream(chatAnswer("{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}"))) {
            verify(chat("pc"), 200);

            TokenUsage usage = awaitRow("pc").getTokenUsage();
            assertNotNull(usage.getCost());
            assertNull(usage.getRates());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationRowAndClientStatistics() throws Exception {
        String answer = chatAnswer("{\"prompt_tokens\":1000,\"completion_tokens\":100,\"total_tokens\":1100}");
        try (TestWebServer server = new TestWebServer(4848, request -> {
            if (request.getPath().contains("/deployments/app/")) {
                Response callback = send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                        "api-key", request.getHeader("api-key"), "content-type", "application/json");
                return TestWebServer.createResponse(callback.status(), callback.body(), "content-type", "application/json");
            }
            return TestWebServer.createResponse(200, answer, "content-type", "application/json");
        })) {
            Response response = chat("app");
            verify(response, 200);

            assertEquals(LOW_TIER, awaitRow("m").getTokenUsage().getRates());
            TokenUsage appUsage = awaitRow("app").getTokenUsage();
            assertEquals(0, new BigDecimal("0.0045").compareTo(appUsage.getAggCost()));
            assertNull(appUsage.getRates());
            JsonNode entry = ProxyUtil.MAPPER.readTree(response.body()).path("statistics").path("usage_per_model").get(0);
            assertEquals("m", entry.get("model").asText());
            assertFalse(entry.has("rates"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void backgroundJob() throws Exception {
        // a background job's row is written by the job service, which holds its own reference to the log store
        Field jobLogStore = BackgroundJobService.class.getDeclaredField("logStore");
        jobLogStore.setAccessible(true);
        jobLogStore.set(dial.getProxy().getBackgroundJobService(), (LogStore) analyticsRows::add);
        String queued = "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"queued\",\"output\":[]}";
        String completed = "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"completed\",\"output\":[],"
                + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":100,\"total_tokens\":1100}}";
        try (TestWebServer server = new TestWebServer(4848, request ->
                TestWebServer.createResponse(200, "GET".equals(request.getMethod()) ? completed : queued, "content-type", "application/json"))) {
            verify(send(HttpMethod.POST, "/openai/v1/responses", null, "{\"model\":\"m\",\"background\":true,\"input\":\"hi\"}",
                    "content-type", "application/json"), 200);

            // the job's row is written when the poll, through Core, finds the origin's answer terminal
            assertEquals(LOW_TIER, awaitRow("m").getTokenUsage().getRates());
        }
    }

    @Override
    protected JsonObject additionalSettingsOverrides() {
        // a background job is polled soon enough for a test to see its row
        return new JsonObject().put("backgroundJob", new JsonObject().put("initialPollIntervalMs", 300).put("schedulerTickIntervalMs", 200));
    }

    private static TestWebServer upstream(String answer) {
        return new TestWebServer(4848, request -> TestWebServer.createResponse(200, answer, "content-type", "application/json"));
    }

    private static String chatAnswer(String usage) {
        return "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"hello\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":" + usage + "}";
    }

    private static String messagesAnswer(String cacheWrites) {
        return "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"c\","
                + "\"content\":[{\"type\":\"text\",\"text\":\"hi\"}],\"stop_reason\":\"end_turn\","
                + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5," + cacheWrites + "}}";
    }

    private Response chat(String deployment) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "api-key", "proxyKey1", "content-type", "application/json");
    }

    private Response messages(String model) {
        return send(HttpMethod.POST, MESSAGES_PATH, null,
                "{\"model\":\"" + model + "\",\"max_tokens\":100,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                "content-type", "application/json", "api-key", "proxyKey1", "anthropic-version", "2023-06-01");
    }

    private AnalyticsLogContext awaitRow(String deployment) {
        awaitCondition(() -> findRow(deployment) != null);
        return findRow(deployment);
    }

    private AnalyticsLogContext findRow(String deployment) {
        return List.copyOf(analyticsRows).stream()
                .filter(row -> deployment.equals(row.getDeploymentName()))
                .findFirst()
                .orElse(null);
    }
}
