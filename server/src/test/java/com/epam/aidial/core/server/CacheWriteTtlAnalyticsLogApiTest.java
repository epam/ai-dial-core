package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.token.TokenUsage;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A Messages call's cache writes per TTL in the analytics row (spec: app-to-model-accounting, "Cache writes per TTL in the
 * analytics row"). The models of the default test config have no {@code pricing}.
 */
class CacheWriteTtlAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String MESSAGES_PATH = "/anthropic/v1/messages";
    private static final String RESPONSES_PATH = "/openai/v1/responses";
    private static final String TTL_CONFIG = "dial-config/cache-write-ttl.json";
    private static final String RESPONSES_USAGE = """
            {"input_tokens":7000,"output_tokens":0,"total_tokens":7000,"input_tokens_details":{
            "cache_write_tokens":7000,"cache_write_tokens_details":{"ttl_30m_tokens":3000,"ttl_12h_tokens":4000}}}
            """;
    private static final String TWO_TTLS = "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-ns\","
            + "\"content\":[{\"type\":\"text\",\"text\":\"hi\"}],\"stop_reason\":\"end_turn\","
            + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"cache_creation_input_tokens\":500,"
            + "\"cache_creation\":{\"ephemeral_5m_input_tokens\":200,\"ephemeral_1h_input_tokens\":300}}}";
    private static final String NO_SPLIT = "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-ns\","
            + "\"content\":[{\"type\":\"text\",\"text\":\"hi\"}],\"stop_reason\":\"end_turn\","
            + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"cache_creation_input_tokens\":100}}";
    private static final String STREAM = """
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_01","type":"message","role":"assistant","model":"claude-stream",\
            "content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":10,"cache_creation_input_tokens":200,\
            "cache_read_input_tokens":0,"cache_creation":{"ephemeral_5m_input_tokens":200},"output_tokens":1}}}

            event: content_block_start
            data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"hi"}}

            event: content_block_stop
            data: {"type":"content_block_stop","index":0}

            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":5}}

            event: message_stop
            data: {"type":"message_stop"}

            """;

    @Test
    void testTwoTtlsOnModelWithoutPricing() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, TWO_TTLS, "Content-Type", "application/json"));
            verify(messages("claude-ns", false), 200);

            TokenUsage usage = awaitRow("claude-ns").getTokenUsage();
            assertEquals(500, usage.getPromptTokensDetails().getCacheWriteTokens());
            assertEquals(List.of("1h", "5m"), List.copyOf(usage.getCacheWriteTokensByTtl().keySet()));
            assertEquals(Map.of("1h", 300L, "5m", 200L), usage.getCacheWriteTokensByTtl());
        }
    }

    @Test
    void testStreamedCall() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                MockResponse response = new MockResponse();
                response.setResponseCode(200);
                response.setHeader("Content-Type", "text/event-stream");
                response.setChunkedBody(STREAM, 200);
                return response;
            });
            verify(messages("claude-stream", true), 200);

            assertEquals(Map.of("5m", 200L), awaitRow("claude-stream").getTokenUsage().getCacheWriteTokensByTtl());
        }
    }

    @Test
    void testNoSplitReported() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, NO_SPLIT, "Content-Type", "application/json"));
            verify(messages("claude-ns", false), 200);

            TokenUsage usage = awaitRow("claude-ns").getTokenUsage();
            assertEquals(100, usage.getPromptTokensDetails().getCacheWriteTokens());
            assertNull(usage.getCacheWriteTokensByTtl());
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testResponsesTwoTtlsPriceAndAnalytics() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200,
                    response(RESPONSES_USAGE), "Content-Type", "application/json"));
            verify(postResponses("ttl-model", false), 200);
            assertTwoTtlRow();
            assertSpend("13750");
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testStreamedResponsesTwoTtls() {
        String event = "event: response.completed\ndata: {\"type\":\"response.completed\",\"response\":"
                + response(RESPONSES_USAGE) + "}\n\n";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, event,
                    "Content-Type", "text/event-stream"));
            verify(postResponses("ttl-model", true), 200);
            assertTwoTtlRow();
            assertSpend("13750");
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testTranslatedResponsesUserExample() {
        String body = """
                {"id":"chatcmpl-1","object":"chat.completion","model":"ttl-model","choices":[],
                 "usage":{"prompt_tokens":8000,"completion_tokens":0,"total_tokens":8000},
                 "custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":%s}}}
                """.formatted(RESPONSES_USAGE);
        String path = "/openai/deployments/ttl-model/chat/completions";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, path, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(send(HttpMethod.POST, path, null, "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "api-key", "proxyKey1", "content-type", "application/json"), 200);
            assertTwoTtlRow();
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testTranslatedResponsesUsage() {
        String body = """
                {"id":"chatcmpl-1","object":"chat.completion","model":"ttl-model","choices":[],
                 "usage":{"prompt_tokens":300,"completion_tokens":0,"total_tokens":300,
                   "prompt_tokens_details":{"cache_write_tokens":300}},
                 "custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":{
                   "input_tokens":300,"output_tokens":0,"total_tokens":300,"input_tokens_details":{
                   "cache_write_tokens":300,"cache_write_tokens_details":{"ttl_12h_tokens":200,"ttl_30m_tokens":100}}}}}}
                """;
        String path = "/openai/deployments/ttl-model/chat/completions";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, path, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(send(HttpMethod.POST, path, null, "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "api-key", "proxyKey1", "content-type", "application/json"), 200);
            TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
            assertEquals(Map.of("12h", 200L, "30m", 100L), usage.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("625").compareTo(usage.getCost()));
        }
    }

    @Test
    void testBucketsAboveTotal() {
        String body = TWO_TTLS.replace("cache_creation_input_tokens\":500", "cache_creation_input_tokens\":400")
                .replace("ephemeral_5m_input_tokens\":200", "ephemeral_5m_input_tokens\":300");
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(messages("claude-ns", false), 200);
            assertEquals(Map.of("1h", 300L, "5m", 100L), awaitRow("claude-ns").getTokenUsage().getCacheWriteTokensByTtl());
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testNewAnthropicTtl() {
        String body = """
                {"id":"msg_01","type":"message","role":"assistant","content":[],"stop_reason":"end_turn",
                 "usage":{"input_tokens":0,"output_tokens":0,"cache_creation_input_tokens":300,
                 "cache_creation":{"ephemeral_24h_input_tokens":200,"ephemeral_5m_input_tokens":100}}}
                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(messages("ttl-one-day", false), 200);
            TokenUsage usage = awaitRow("ttl-one-day").getTokenUsage();
            assertEquals(Map.of("24h", 200L, "5m", 100L), usage.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("625").compareTo(usage.getCost()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775808", "18446744073709551617"})
    @DialConfigLocation(TTL_CONFIG)
    void testOversizedBucketIsTrimmedBeforePricing(String count) {
        String usage = """
                {"input_tokens":100,"output_tokens":0,"total_tokens":100,"input_tokens_details":{
                 "cache_write_tokens":100,"cache_write_tokens_details":{"ttl_12h_tokens":%s}}}
                """.formatted(count);
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, response(usage), "Content-Type", "application/json"));
            verify(postResponses("ttl-model", false), 200);
            TokenUsage result = awaitRow("ttl-model").getTokenUsage();
            assertEquals(Map.of("12h", 100L), result.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("250").compareTo(result.getCost()));
            assertSpend("250");
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testChatWithoutSplit() {
        String body = """
                {"id":"chatcmpl-1","object":"chat.completion","choices":[],"usage":{
                 "prompt_tokens":100,"completion_tokens":0,"total_tokens":100,
                 "prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":100}}}
                """;
        String path = "/openai/deployments/ttl-model/chat/completions";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, path, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(send(HttpMethod.POST, path, null, "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "api-key", "proxyKey1", "content-type", "application/json"), 200);
            TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
            assertEquals(100, usage.getPromptTokensDetails().getCacheWriteTokens());
            assertNull(usage.getCacheWriteTokensByTtl());
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testDurationOrderAndTrimming() {
        String usage = """
                {"input_tokens":250,"output_tokens":0,"total_tokens":250,"input_tokens_details":{
                 "cache_write_tokens":250,"cache_write_tokens_details":{"ttl_30m_tokens":100,"ttl_12h_tokens":100,
                 "ttl_2d_tokens":100,"ttl_bad_tokens":100}}}
                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, response(usage), "Content-Type", "application/json"));
            verify(postResponses("ttl-model", false), 200);
            TokenUsage result = awaitRow("ttl-model").getTokenUsage();
            assertEquals(List.of("2d", "12h", "30m"), List.copyOf(result.getCacheWriteTokensByTtl().keySet()));
            assertEquals(Map.of("2d", 100L, "12h", 100L, "30m", 50L), result.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("437.5").compareTo(result.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testRawLabelsAndMalformedDurations() {
        String usage = """
                {"input_tokens":400,"output_tokens":0,"total_tokens":400,"input_tokens_details":{
                 "cache_write_tokens":400,"cache_write_tokens_details":{"ttl_1h_tokens":100,"ttl_60m_tokens":100,
                 "ttl_bad_tokens":100,"ttl_z_tokens":100}}}
                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, response(usage), "Content-Type", "application/json"));
            verify(postResponses("ttl-one-hour", false), 200);
            TokenUsage result = awaitRow("ttl-one-hour").getTokenUsage();
            assertEquals(List.of("1h", "60m", "bad", "z"), List.copyOf(result.getCacheWriteTokensByTtl().keySet()));
            assertEquals(0, new BigDecimal("625").compareTo(result.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testUncoveredWritesAndIgnoredFields() {
        String usage = """
                {"input_tokens":500,"output_tokens":0,"total_tokens":500,"input_tokens_details":{
                 "cache_write_tokens":500,"cache_write_tokens_details":{"ttl_30m_tokens":200,"ttl_1h_tokens":0,
                 "ttl_12h_tokens":"5","unrelated":100}}}
                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, response(usage), "Content-Type", "application/json"));
            verify(postResponses("ttl-model", false), 200);
            TokenUsage result = awaitRow("ttl-model").getTokenUsage();
            assertEquals(Map.of("30m", 200L), result.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("625").compareTo(result.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testTranslatedWritesMissingFromNativeUsage() {
        String body = """
                {"id":"chatcmpl-1","object":"chat.completion","model":"ttl-model","choices":[],
                 "custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":{
                   "input_tokens_details":{"cache_write_tokens":300,"cache_write_tokens_details":{"ttl_12h_tokens":300}}}}},
                 "usage":{"prompt_tokens":300,"completion_tokens":0,"total_tokens":300}}
                """;
        String path = "/openai/deployments/ttl-model/chat/completions";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, path, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(send(HttpMethod.POST, path, null, "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "api-key", "proxyKey1", "content-type", "application/json"), 200);
            TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
            assertNull(usage.getPromptTokensDetails());
            assertEquals(Long.valueOf(300), usage.getCacheWriteTokensForAnalytics());
            assertEquals(Map.of("12h", 300L), usage.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("750").compareTo(usage.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testTranslatedUsageWithoutSplit() {
        String body = """
                {"id":"resp_1","object":"response","status":"completed","output":[],
                 "custom_fields":{"upstream_usage":{"interface":"openaiChatCompletions","usage":{
                 "prompt_tokens":300,"prompt_tokens_details":{"cache_write_tokens":300}}}},
                 "usage":{"input_tokens":300,"output_tokens":0,"total_tokens":300,"input_tokens_details":{
                 "cache_write_tokens":100,"cache_write_tokens_details":{"ttl_12h_tokens":100}}}}
                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, RESPONSES_PATH, request -> TestWebServer.createResponse(200, body, "Content-Type", "application/json"));
            verify(postResponses("ttl-model", false), 200);
            TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
            assertNull(usage.getCacheWriteTokensByTtl());
            assertEquals(Long.valueOf(300), usage.getCacheWriteTokensForAnalytics());
            assertEquals(0, new BigDecimal("375").compareTo(usage.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testStreamedMessagesTranslatedResponses() {
        String upstreamUsage = """
                {"input_tokens":300,"output_tokens":0,"total_tokens":300,"input_tokens_details":{
                 "cache_write_tokens":300,"cache_write_tokens_details":{"ttl_12h_tokens":300}}}
                """;
        String event = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\","
                + "\"type\":\"message\",\"role\":\"assistant\",\"content\":[],\"usage\":{\"input_tokens\":300,\"output_tokens\":0},"
                + "\"custom_fields\":{\"upstream_usage\":{\"interface\":\"openaiResponses\",\"usage\":"
                + upstreamUsage.replace("\n", "") + "},\"metadata\":[\"first\"],\"secret\":\"not-for-logs\"}}}\n\n"
                + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},"
                + "\"usage\":{\"output_tokens\":0},\"custom_fields\":{\"upstream_usage\":{\"interface\":\"openaiResponses\","
                + "\"usage\":{\"output_tokens\":0}},\"metadata\":[\"second\"],\"secret\":1}}\n\n"
                + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, event, "Content-Type", "text/event-stream"));
            verify(messages("ttl-model", true), 200);
            TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
            assertEquals(Map.of("12h", 300L), usage.getCacheWriteTokensByTtl());
            assertEquals(0, new BigDecimal("750").compareTo(usage.getCost()));
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testBackgroundResponsesTwoTtls() {
        try (TestWebServer server = backgroundServer()) {
            verify(createBackground("ttl-model"), 200);
            awaitCondition(() -> modelRows("ttl-model").size() >= 1);
            assertBackgroundRow(modelRows("ttl-model").get(0), true);
            assertSpend("13750");
        }
    }

    @Test
    @DialConfigLocation(TTL_CONFIG)
    void testBackgroundWithoutPricing() {
        String usageBody = """
                {"input_tokens":300,"output_tokens":0,"total_tokens":300,"input_tokens_details":{
                 "cache_write_tokens":300,"cache_write_tokens_details":{"ttl_30m_tokens":300}}}
                """;
        try (TestWebServer server = backgroundServer(usageBody)) {
            verify(createBackground("ttl-free"), 200);
            awaitCondition(() -> !modelRows("ttl-free").isEmpty());
            TokenUsage usage = modelRows("ttl-free").get(0).getTokenUsage();
            assertEquals(Map.of("30m", 300L), usage.getCacheWriteTokensByTtl());
            assertNull(usage.getCost());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DialConfigLocation(TTL_CONFIG)
    void testBackgroundWithoutParsedUsage(boolean absent) {
        String terminal = """
                {"id":"resp_1","object":"response","status":"completed","output":[],"usage":{},
                 "custom_fields":{"upstream_usage":{"interface":"openaiResponses","usage":{
                 "input_tokens":300,"input_tokens_details":{"cache_write_tokens":300,
                 "cache_write_tokens_details":{"ttl_12h_tokens":300}}}}}}
                """;
        if (absent) {
            terminal = terminal.replace("\"usage\":{},", "");
        }
        String terminalResponse = terminal;
        try (TestWebServer server = backgroundServerResponse(terminalResponse)) {
            verify(createBackground("ttl-model"), 200);
            awaitCondition(() -> !modelRows("ttl-model").isEmpty());
            TokenUsage usage = modelRows("ttl-model").get(0).getTokenUsage();
            if (usage != null) {
                assertNull(usage.getCacheWriteTokensByTtl());
                assertNull(usage.getCost());
            }
            assertSpend("0");
        }
    }

    private TestWebServer backgroundServer() {
        return backgroundServer(RESPONSES_USAGE);
    }

    private TestWebServer backgroundServer(String usage) {
        return backgroundServerResponse(response(usage));
    }

    private TestWebServer backgroundServerResponse(String terminal) {
        return new TestWebServer(4848, request -> {
            String body = "POST".equals(request.getMethod())
                    ? "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"queued\",\"output\":[]}"
                    : terminal;
            return TestWebServer.createResponse(200, body, "Content-Type", "application/json");
        });
    }

    private Response createBackground(String model) {
        return send(HttpMethod.POST, RESPONSES_PATH, null,
                "{\"model\":\"" + model + "\",\"input\":\"hi\",\"store\":true,\"background\":true}",
                "api-key", "proxyKey1", "content-type", "application/json");
    }

    private List<AnalyticsLogContext> modelRows(String model) {
        return List.copyOf(analyticsRows).stream().filter(row -> model.equals(row.getDeploymentName())).toList();
    }

    private static void assertBackgroundRow(AnalyticsLogContext row, boolean priced) {
        TokenUsage usage = row.getTokenUsage();
        assertEquals(Map.of("12h", 4000L, "30m", 3000L), usage.getCacheWriteTokensByTtl());
        assertEquals(Long.valueOf(7000), usage.getCacheWriteTokensForAnalytics());
        if (priced) {
            assertEquals(0, new BigDecimal("13750").compareTo(usage.getCost()));
        }
    }

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("backgroundJob", new JsonObject().put("initialPollIntervalMs", 300)
                .put("schedulerTickIntervalMs", 200));
    }

    private Response postResponses(String model, boolean stream) {
        return send(HttpMethod.POST, RESPONSES_PATH, null,
                "{\"model\":\"" + model + "\",\"input\":\"hi\",\"store\":false,\"stream\":" + stream + "}",
                "api-key", "proxyKey1", "content-type", "application/json");
    }

    private static String response(String usage) {
        return "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"completed\",\"output\":[],\"usage\":"
                + usage.replace("\n", "") + "}";
    }

    private void assertTwoTtlRow() {
        TokenUsage usage = awaitRow("ttl-model").getTokenUsage();
        assertEquals(Map.of("12h", 4000L, "30m", 3000L), usage.getCacheWriteTokensByTtl());
        assertEquals(Long.valueOf(7000), usage.getCacheWriteTokensForAnalytics());
        assertEquals(0, new BigDecimal("13750").compareTo(usage.getCost()));
    }

    private void assertSpend(String expected) {
        Response limits = send(HttpMethod.GET, "/v1/deployments/ttl-model/usage", null, null, "api-key", "proxyKey1");
        verify(limits, 200);
        Object used = new JsonObject(limits.body()).getJsonObject("dayCostStats").getValue("used");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(used.toString())));
    }

    private Response messages(String model, boolean stream) {
        return send(HttpMethod.POST, MESSAGES_PATH, null,
                "{\"model\":\"" + model + "\",\"max_tokens\":100,\"stream\":" + stream
                        + ",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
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
