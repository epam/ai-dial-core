package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.FeaturesData;
import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.Test;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class MessagesApiTest extends ResourceBaseTest {

    private static final String MESSAGES_PATH = "/anthropic/v1/messages";
    private static final String COUNT_TOKENS_PATH = "/anthropic/v1/messages/count_tokens";

    // input_tokens=10 (excludes cache), cache_read=2, output_tokens=8, no total_tokens.
    // DIAL accounting: prompt = 10 + 2 = 12, total = 20 (OpenAI semantics: cached tokens are part of prompt).
    private static final String NON_STREAM_RESPONSE = "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\","
            + "\"model\":\"claude-sonnet\",\"content\":[{\"type\":\"text\",\"text\":\"Who’s there?\"}],"
            + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":10,\"output_tokens\":8,\"cache_read_input_tokens\":2}}";

    private static String requestBody(String model, boolean stream) {
        return "{\"model\":\"" + model + "\",\"max_tokens\":100,\"stream\":" + stream
                + ",\"messages\":[{\"role\":\"user\",\"content\":\"Knock, knock\"}]}";
    }

    @Test
    public void testNonStreamingRoundTripAndUsage() throws IOException, InterruptedException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-ns", false),
                    "api-key", "proxyKey1", "anthropic-version", "2023-06-01");

            assertEquals(200, response.status());
            assertEquals(NON_STREAM_RESPONSE, response.body());
            // exact ingress path is forwarded (base_url + request.uri())
            assertEquals(MESSAGES_PATH, captured.get().getPath());
            // Anthropic-specific headers pass through to the adapter
            assertEquals("2023-06-01", captured.get().getHeader("anthropic-version"));

            Thread.sleep(1000); // wait for core to save usage
            assertUsed("claude-ns", 20);
        }
    }

    @Test
    public void testStreamingAccumulatesUsageFromBothEvents() throws IOException, InterruptedException {
        String sse = readFixture("anthropic-messages-sse.txt");
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                MockResponse response = new MockResponse();
                response.setResponseCode(200);
                response.setHeader("Content-Type", "text/event-stream");
                response.setChunkedBody(sse, 200);
                return response;
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-stream", true), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            // events are re-serialized by the SSE listener chain, so assert content rather than exact bytes
            String body = response.body();
            assertTrue(body.contains("message_start"), body);
            assertTrue(body.contains("message_stop"), body);
            assertTrue(body.contains("Who"), body);

            Thread.sleep(1000);
            // input_tokens (10) + cache_read (3) from message_start + output_tokens (8, message_delta);
            // the prompt half must not be lost to the usage split across events.
            assertUsed("claude-stream", 21);
        }
    }

    @Test
    public void testCountTokensDoesNotChargeLimits() throws IOException, InterruptedException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, COUNT_TOKENS_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"input_tokens\":5}", "Content-Type", "application/json");
            });

            Response response = post(client, COUNT_TOKENS_PATH, requestBody("claude-count", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            assertEquals("{\"input_tokens\":5}", response.body());
            assertEquals(COUNT_TOKENS_PATH, captured.get().getPath());

            Thread.sleep(1000);
            assertUsed("claude-count", 0); // count_tokens must not charge
        }
    }

    @Test
    public void testAutoCachingPinsSecondTurnToSameUpstream() throws IOException, InterruptedException {
        AtomicReference<String> firstUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondUpstreamKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                String upstreamKey = request.getHeader("X-UPSTREAM-KEY");
                if (firstUpstreamKey.get() == null) {
                    firstUpstreamKey.set(upstreamKey);
                } else {
                    secondUpstreamKey.set(upstreamKey);
                }
                long expireAt = Instant.now().plusSeconds(600).getEpochSecond();
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE,
                        "Content-Type", "application/json",
                        "X-DIAL-CACHE-BREAKPOINT-PATH", "prefix.body.messages[0].content[0]",
                        "X-DIAL-CACHE-EXPIRE-AT", String.valueOf(expireAt));
            });

            String firstTurn = "{\"model\":\"claude-cache\",\"max_tokens\":100,\"stream\":false,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response first = post(client, MESSAGES_PATH, firstTurn, "api-key", "proxyKey1");
            assertEquals(200, first.status());
            awaitPin();

            String secondTurn = "{\"model\":\"claude-cache\",\"max_tokens\":100,\"stream\":false,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"Hello\"},{\"role\":\"assistant\",\"content\":\"Hi there\"}]}";
            Response second = post(client, MESSAGES_PATH, secondTurn, "api-key", "proxyKey1");
            assertEquals(200, second.status());

            assertNotNull(firstUpstreamKey.get());
            assertEquals(firstUpstreamKey.get(), secondUpstreamKey.get());
        }
    }

    @Test
    public void testStringMessagePinnedAfterItsTextBlock() throws IOException, InterruptedException {
        String firstTurn = "{\"model\":\"claude-cache-tiers\",\"max_tokens\":100,\"stream\":false,\"messages\":["
                + "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"Hello\",\"cache_control\":{\"type\":\"ephemeral\"}}]}]}";
        String secondTurn = "{\"model\":\"claude-cache-tiers\",\"max_tokens\":100,\"stream\":false,\"messages\":["
                + "{\"role\":\"user\",\"content\":\"Hello\"},"
                + "{\"role\":\"assistant\",\"content\":\"Hi there\"},"
                + "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"Next\",\"cache_control\":{\"type\":\"ephemeral\"}}]}]}";

        assertEquals("keyB", sendPinnedThenUnpinned(firstTurn, secondTurn, "prefix.body.messages[0].content[0]"));
    }

    @Test
    public void testStringSystemPinnedAfterItsTextBlock() throws IOException, InterruptedException {
        String firstTurn = "{\"model\":\"claude-cache-tiers\",\"max_tokens\":100,\"stream\":false,"
                + "\"system\":[{\"type\":\"text\",\"text\":\"Be brief\",\"cache_control\":{\"type\":\"ephemeral\"}}],"
                + "\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}]}";
        String secondTurn = "{\"model\":\"claude-cache-tiers\",\"max_tokens\":100,\"stream\":false,\"system\":\"Be brief\","
                + "\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"},{\"role\":\"assistant\",\"content\":\"Hello\"},"
                + "{\"role\":\"user\",\"content\":\"More\"}]}";

        assertEquals("keyB", sendPinnedThenUnpinned(firstTurn, secondTurn, "prefix.body.system[0]"));
    }

    /**
     * Sends the first turn forced to {@code up-b} (tier 1), which pins {@code breakpointPath} to it, then the second turn
     * without {@code X-UPSTREAM-ID}, and returns the {@code X-UPSTREAM-KEY} of the second origin request. Without a pin
     * the balancer picks {@code up-a} (tier 0, {@code keyA}).
     */
    private String sendPinnedThenUnpinned(String firstTurn, String secondTurn, String breakpointPath)
            throws IOException, InterruptedException {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                long expireAt = Instant.now().plusSeconds(600).getEpochSecond();
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE,
                        "Content-Type", "application/json",
                        "X-DIAL-CACHE-BREAKPOINT-PATH", breakpointPath,
                        "X-DIAL-CACHE-EXPIRE-AT", String.valueOf(expireAt));
            });

            Response first = post(client, MESSAGES_PATH, firstTurn, "api-key", "proxyKey1", "X-UPSTREAM-ID", "up-b");
            assertEquals(200, first.status());
            assertEquals("keyB", upstreamKey.get());
            awaitPin();

            Response second = post(client, MESSAGES_PATH, secondTurn, "api-key", "proxyKey1");
            assertEquals(200, second.status());
            return upstreamKey.get();
        }
    }

    /** Waits for the pin the first turn writes asynchronously; Redis starts empty for each test, so any pin key is it. */
    @SneakyThrows
    private void awaitPin() {
        Field field = AiDial.class.getDeclaredField("redis");
        field.setAccessible(true);
        RKeys keys = ((RedissonClient) field.get(dial)).getKeys();
        long deadline = System.currentTimeMillis() + 10_000;
        while (!keys.getKeysByPattern("upstream_cache:*").iterator().hasNext()) {
            assertTrue(System.currentTimeMillis() < deadline, "no pin written in 10 s");
            Thread.sleep(20);
        }
    }

    @Test
    public void testXapiKeyAuthenticatesAndIsNotLeaked() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            // Only x-api-key carries the DIAL key (no api-key, no Authorization) — mirrors Claude Code.
            Response response = post(client, MESSAGES_PATH, requestBody("claude-xapikey", false), "x-api-key", "proxyKey1");

            assertEquals(200, response.status());
            RecordedRequest upstream = captured.get();
            // client's x-api-key (the DIAL key) is stripped upstream ...
            assertNull(upstream.getHeader("x-api-key"));
            // ... while the per-request DIAL Api-Key is injected for the adapter.
            assertNotNull(upstream.getHeader("Api-Key"));
        }
    }

    @Test
    public void testBadXapiKeyRejected() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            Response response = post(client, MESSAGES_PATH, requestBody("claude-xapikey", false), "x-api-key", "bad-key");
            assertEquals(401, response.status());
        }
    }

    @Test
    public void testXapiKeyAcceptedOnAnyEndpointWhenOnlyCredential() throws IOException {
        try (CloseableHttpClient client = newClient()) {
            // The x-api-key fallback is global (consulted when neither api-key nor Authorization is
            // present), so it authenticates non-Anthropic endpoints too: 404 (unknown model), not 401.
            Response response = post(client, "/openai/v1/responses",
                    "{\"model\":\"no-such-model\",\"input\":\"hi\"}", "x-api-key", "proxyKey1");
            assertEquals(404, response.status());
        }
    }

    @Test
    public void testRateLimitReturns429() throws IOException, InterruptedException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH,
                    request -> TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json"));

            // claude-limited allows 10 tokens/minute; the first request passes and charges 20.
            Response first = post(client, MESSAGES_PATH, requestBody("claude-limited", false), "api-key", "proxyKey1");
            assertEquals(200, first.status());

            Thread.sleep(1000); // wait for core to save usage
            Response second = post(client, MESSAGES_PATH, requestBody("claude-limited", false), "api-key", "proxyKey1");
            assertEquals(429, second.status());
            // the daily window has the longest wait, so it decides: a calendar window asks the client not to retry
            assertEquals("false", second.headers().get("x-should-retry"));
            JsonNode error = ProxyUtil.MAPPER.readTree(second.body()).get("error");
            assertEquals("rate_limit_error", error.get("type").asText());
            assertTrue(error.get("message").asText().contains("daily token limit for claude-limited"), second.body());
        }
    }

    @Test
    public void testExplicitUpstreamSendsKeyAndEndpointHeader() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-upstream", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            // the upstream endpoint is propagated to the adapter (as for chat completions / responses)
            assertEquals("http://messages-upstream/v1/messages", captured.get().getHeader("X-UPSTREAM-ENDPOINT"));
            assertEquals("modelKey", captured.get().getHeader("X-UPSTREAM-KEY"));
        }
    }

    @Test
    public void testUpstreamBaseUrlFormsTheEndpointHeaderFromTheApiPath() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-upstream-interfaces", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            // the upstream declares anthropicMessages with no endpoint, so baseUrl + the API's own path serves it
            assertEquals("http://messages-upstream/inference/v1/messages", captured.get().getHeader("X-UPSTREAM-ENDPOINT"));
            assertEquals("modelKey", captured.get().getHeader("X-UPSTREAM-KEY"));
        }
    }

    @Test
    public void testUpstreamInterfaceEndpointOverridesTheBaseUrl() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH,
                    requestBody("claude-upstream-interface-endpoint", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            assertEquals("http://messages-upstream/something-else/v1/messages", captured.get().getHeader("X-UPSTREAM-ENDPOINT"));
        }
    }

    @Test
    public void testUpstreamInterfaceOverridesKeyAndExtraDataHeaders() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH,
                    requestBody("claude-upstream-overrides", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            // the interface's own key wins over the upstream's shared one ...
            assertEquals("anthropic-only-key", captured.get().getHeader("X-UPSTREAM-KEY"));
            // ... while extraData, which the interface does not override, is still inherited and
            // merged with the interface's own secretExtraData
            assertEquals("{\"region\":\"us-east-3\"}", captured.get().getHeader("X-UPSTREAM-EXTRA-DATA"));
        }
    }

    @Test
    public void testDeploymentIdHeaderCarriesRequestedModel() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            // a client-supplied value must not survive: the header is set by the core, not forwarded
            Response response = post(client, MESSAGES_PATH, requestBody("claude-ns", false),
                    "api-key", "proxyKey1", "X-DIAL-DEPLOYMENT-ID", "spoofed");

            assertEquals(200, response.status());
            assertEquals("claude-ns", captured.get().getHeader("X-DIAL-DEPLOYMENT-ID"));
        }
    }

    @Test
    public void testDeploymentIdHeaderKeepsRequestedModelWhenOverrideNameApplied() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-override", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            RecordedRequest upstream = captured.get();
            // the header keeps the DIAL deployment id ...
            assertEquals("claude-override", upstream.getHeader("X-DIAL-DEPLOYMENT-ID"));
            // ... while the body model is rewritten to the provider-side name
            assertTrue(upstream.getBody().readUtf8().contains("\"model\":\"claude-sonnet-4-5-20250929\""));
            assertEquals("claude-sonnet-4-5-20250929", upstream.getHeader("X-DIAL-OVERRIDE-NAME"));
        }
    }

    @Test
    public void testCountTokensSendsDeploymentIdHeader() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, COUNT_TOKENS_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"input_tokens\":5}", "Content-Type", "application/json");
            });

            Response response = post(client, COUNT_TOKENS_PATH, requestBody("claude-count", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            assertEquals("claude-count", captured.get().getHeader("X-DIAL-DEPLOYMENT-ID"));
        }
    }

    @Test
    public void testDeploymentFeaturesHeaderSentToAdapter() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, "/to-chat-completions" + MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            // a client-supplied value must not survive: the header is set by the core, not forwarded
            Response response = post(client, MESSAGES_PATH, requestBody("claude-to-chat-completions", false),
                    "api-key", "proxyKey1", "X-DIAL-DEPLOYMENT-FEATURES", "spoofed");

            assertEquals(200, response.status());
            FeaturesData features = ProxyUtil.convertToObject(
                    captured.get().getHeader("X-DIAL-DEPLOYMENT-FEATURES"), FeaturesData.class);
            assertNotNull(features);
            assertFalse(features.isMaxTokensSupported());
            assertFalse(features.isCustomTemperatureSupported());
            assertTrue(features.isTools());
        }
    }

    @Test
    public void testDeploymentFeaturesHeaderSentToPassThroughAdapter() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("claude-ns", false), "api-key", "proxyKey1");

            assertEquals(200, response.status());
            assertNotNull(captured.get().getHeader("X-DIAL-DEPLOYMENT-FEATURES"));
        }
    }

    @Test
    public void testInterfaceDefaultHeadersOverrideDeploymentLevelOnes() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            Response response = post(client, MESSAGES_PATH, requestBody("default-headers-model", false),
                    "api-key", "proxyKey1");

            assertEquals(200, response.status());
            RecordedRequest upstream = captured.get();
            // inherited from the deployment level ...
            assertEquals("cache-priority", upstream.getHeader("x-dial-cache-policy"));
            // ... overridden by the anthropicMessages overlay ...
            assertEquals("foo-bar-2", upstream.getHeader("x-dial-custom-header"));
            // ... and added by it
            assertEquals("some-value", upstream.getHeader("x-dial-custom-header-2"));
        }
    }

    @Test
    public void testDefaultHeadersCannotOverrideTheHeadersCoreSetsItself() throws IOException {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, NON_STREAM_RESPONSE, "Content-Type", "application/json");
            });

            // claude-header-spoof declares a defaultHeader for every header the core sets on the way out
            Response response = post(client, MESSAGES_PATH, requestBody("claude-header-spoof", false),
                    "api-key", "proxyKey1");

            assertEquals(200, response.status());
            RecordedRequest upstream = captured.get();
            // the defaults were in force for this request ...
            assertEquals("applied", upstream.getHeader("x-dial-custom-header"));
            // ... and none of them displaced a header the core owns
            assertEquals("http://messages-upstream/v1/messages", upstream.getHeader("X-UPSTREAM-ENDPOINT"));
            assertEquals("modelKey", upstream.getHeader("X-UPSTREAM-KEY"));
            assertEquals("{\"a\":1}", upstream.getHeader("X-UPSTREAM-EXTRA-DATA"));
            assertEquals("claude-header-spoof", upstream.getHeader("X-DIAL-DEPLOYMENT-ID"));
            assertEquals("claude-sonnet-4-5-20250929", upstream.getHeader("X-DIAL-OVERRIDE-NAME"));
            assertNotNull(ProxyUtil.convertToObject(upstream.getHeader("X-DIAL-DEPLOYMENT-FEATURES"), FeaturesData.class));
            // the per-request key is the only Api-Key upstream sees, and it is not the spoofed one
            assertEquals(1, upstream.getHeaders().values("Api-Key").size());
            assertNotEquals("spoofed-api-key", upstream.getHeader("Api-Key"));
            // single-valued throughout: a default never lands next to the core's value
            assertEquals(1, upstream.getHeaders().values("X-UPSTREAM-KEY").size());
            assertEquals(1, upstream.getHeaders().values("X-DIAL-OVERRIDE-NAME").size());
        }
    }

    @Test
    public void testUnsupportedInterfaceReturns503() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            Response response = post(client, MESSAGES_PATH, requestBody("claude-no-iface", false), "api-key", "proxyKey1");
            assertEquals(503, response.status());
        }
    }

    private static String searchAnswer(String suffix) {
        return "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet\",\"content\":["
                + "{\"type\":\"server_tool_use\",\"id\":\"srv_" + suffix + "\",\"name\":\"web_search\",\"input\":{\"query\":\"q\"}},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_" + suffix + "\",\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"title\":\"t\",\"encrypted_content\":\"cipher-" + suffix + "\"}]},"
                + "{\"type\":\"text\",\"text\":\"answer\",\"citations\":["
                + "{\"type\":\"web_search_result_location\",\"url\":\"u\",\"cited_text\":\"c\",\"encrypted_index\":\"idx-" + suffix + "\"}]}],"
                + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":10,\"output_tokens\":8}}";
    }

    /** The answer of the origin to a request, by the upstream key: {@code keyA} gives suffix {@code a}, {@code keyB} {@code b}. */
    private static MockResponse searchOrigin(RecordedRequest request) {
        String key = request.getHeader("X-UPSTREAM-KEY");
        return TestWebServer.createResponse(200, searchAnswer(key.substring(3).toLowerCase()), "Content-Type", "application/json");
    }

    /** A request whose assistant messages echo the content of the given answers, as a client does on a later turn. */
    @SneakyThrows
    private static String echoRequest(String model, String... answers) {
        ObjectNode body = ProxyUtil.MAPPER.createObjectNode();
        body.put("model", model).put("max_tokens", 100).put("stream", false);
        ArrayNode messages = body.putArray("messages");
        for (String answer : answers) {
            messages.addObject().put("role", "user").put("content", "Search");
            messages.addObject().put("role", "assistant").set("content", ProxyUtil.MAPPER.readTree(answer).get("content"));
        }
        messages.addObject().put("role", "user").put("content", "Next");
        return body.toString();
    }

    /** The answer of {@code model} to a first turn forced to the upstream. */
    private String firstTurn(CloseableHttpClient client, String model, String upstreamId) throws IOException {
        Response response = post(client, MESSAGES_PATH, requestBody(model, false), "api-key", "proxyKey1", "X-UPSTREAM-ID", upstreamId);
        assertEquals(200, response.status());
        return response.body();
    }

    @SneakyThrows
    private static JsonNode originBody(RecordedRequest request) {
        return ProxyUtil.MAPPER.readTree(request.getBody().snapshot().utf8());
    }

    private static void assertStamped(String value, String original) {
        assertTrue(value.startsWith("dialenc:") && value.endsWith(";" + original), value);
    }

    @Test
    public void testWebSearchJsonStamped() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, searchAnswer("1"),
                    "Content-Type", "application/json"));

            JsonNode content = ProxyUtil.MAPPER.readTree(post(client, MESSAGES_PATH, requestBody("claude-web-search", false),
                    "api-key", "proxyKey1").body()).get("content");

            assertStamped(content.at("/1/content/0/encrypted_content").asText(), "cipher-1");
            assertStamped(content.at("/2/citations/0/encrypted_index").asText(), "idx-1");
            assertEquals("u", content.at("/1/content/0/url").asText());
        }
    }

    @Test
    public void testWebSearchStreamStamped() throws IOException {
        String sse = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\","
                + "\"role\":\"assistant\",\"model\":\"claude-sonnet\",\"content\":[],\"usage\":{\"input_tokens\":10,\"output_tokens\":1}}}\n\n"
                + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_1\",\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"encrypted_content\":\"cipher-1\"}]}}\n\n"
                + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"citations_delta\","
                + "\"citation\":{\"type\":\"web_search_result_location\",\"url\":\"u\",\"encrypted_index\":\"idx-1\"}}}\n\n"
                + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                MockResponse response = new MockResponse();
                response.setResponseCode(200);
                response.setHeader("Content-Type", "text/event-stream");
                response.setChunkedBody(sse, 200);
                return response;
            });

            String body = post(client, MESSAGES_PATH, requestBody("claude-web-search", true), "api-key", "proxyKey1").body();

            assertTrue(body.contains("\"encrypted_content\":\"dialenc:") && body.contains(";cipher-1\""), body);
            assertTrue(body.contains("\"encrypted_index\":\"dialenc:") && body.contains(";idx-1\""), body);
            assertTrue(body.contains("\"url\":\"u\""), body);
        }
    }

    @Test
    public void testWebSearchNotStampedWithoutField() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> TestWebServer.createResponse(200, searchAnswer("1"),
                    "Content-Type", "application/json"));

            String body = post(client, MESSAGES_PATH, requestBody("claude-web-search-single", false), "api-key", "proxyKey1").body();

            assertTrue(body.contains("\"encrypted_content\":\"cipher-1\"") && body.contains("\"encrypted_index\":\"idx-1\""), body);
        }
    }

    @Test
    public void testWebSearchSecondTurnPinned() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            String answer = firstTurn(client, "claude-web-search", "up-b");

            Response second = post(client, MESSAGES_PATH, echoRequest("claude-web-search", answer), "api-key", "proxyKey1");

            assertEquals(200, second.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode origin = originBody(last.get());
            assertEquals("cipher-b", origin.at("/messages/1/content/1/content/0/encrypted_content").asText());
            assertEquals("idx-b", origin.at("/messages/1/content/2/citations/0/encrypted_index").asText());
        }
    }

    @Test
    public void testWebSearchCountTokensRestored() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            server.map(HttpMethod.POST, COUNT_TOKENS_PATH, request -> {
                last.set(request);
                return TestWebServer.createResponse(200, "{\"input_tokens\":5}", "Content-Type", "application/json");
            });
            String answer = firstTurn(client, "claude-web-search", "up-b");

            Response count = post(client, COUNT_TOKENS_PATH, echoRequest("claude-web-search", answer), "api-key", "proxyKey1");

            assertEquals(200, count.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            assertEquals("cipher-b", originBody(last.get()).at("/messages/1/content/1/content/0/encrypted_content").asText());
        }
    }

    @Test
    public void testWebSearchHeaderWins() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            String answer = firstTurn(client, "claude-web-search", "up-b");

            Response second = post(client, MESSAGES_PATH, echoRequest("claude-web-search", answer),
                    "api-key", "proxyKey1", "X-UPSTREAM-ID", "up-a");

            assertEquals(200, second.status());
            assertEquals("keyA", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode content = originBody(last.get()).at("/messages/1/content");
            assertEquals(1, content.size());
            assertEquals("text", content.get(0).get("type").asText());
            assertFalse(content.get(0).has("citations"));
        }
    }

    @Test
    public void testWebSearchMovesFromCoolingUpstream() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        AtomicBoolean cooling = new AtomicBoolean();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                last.set(request);
                return cooling.get() && "keyA".equals(request.getHeader("X-UPSTREAM-KEY"))
                        ? TestWebServer.createResponse(429, "{}", "Retry-After", "60") : searchOrigin(request);
            });
            String answer = firstTurn(client, "claude-web-search", "up-a");
            cooling.set(true);
            assertEquals(200, post(client, MESSAGES_PATH, requestBody("claude-web-search", false), "api-key", "proxyKey1").status());

            Response second = post(client, MESSAGES_PATH, echoRequest("claude-web-search", answer), "api-key", "proxyKey1");

            assertEquals(200, second.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            assertEquals(1, originBody(last.get()).at("/messages/1/content").size());
        }
    }

    @Test
    public void testWebSearchMessageLeftEmptyIsDropped() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            JsonNode answer = ProxyUtil.MAPPER.readTree(firstTurn(client, "claude-web-search", "up-a"));
            // an assistant turn that stopped right after the search: the search call and its result, no text
            ObjectNode body = (ObjectNode) ProxyUtil.MAPPER.readTree(requestBody("claude-web-search", false));
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "user").put("content", "Search");
            ArrayNode searchOnly = messages.addObject().put("role", "assistant").putArray("content");
            searchOnly.add(answer.at("/content/0"));
            searchOnly.add(answer.at("/content/1"));
            messages.addObject().put("role", "user").put("content", "Next");

            Response second = post(client, MESSAGES_PATH, body.toString(), "api-key", "proxyKey1", "X-UPSTREAM-ID", "up-b");

            assertEquals(200, second.status());
            JsonNode forwarded = originBody(last.get()).get("messages");
            assertEquals(2, forwarded.size());
            assertEquals("user", forwarded.get(0).path("role").asText());
            assertEquals("user", forwarded.get(1).path("role").asText());
        }
    }

    @Test
    public void testWebSearchStampNamesTheUpstreamThatAnsweredAfterRetry() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> "keyA".equals(request.getHeader("X-UPSTREAM-KEY"))
                    ? TestWebServer.createResponse(503, "{}") : searchOrigin(request));

            Response first = post(client, MESSAGES_PATH, requestBody("claude-web-search", false), "api-key", "proxyKey1");

            assertEquals(200, first.status());
            String stamped = ProxyUtil.MAPPER.readTree(first.body()).at("/content/1/content/0/encrypted_content").asText();
            JsonNode payload = ProxyUtil.MAPPER.readTree(Base64.getUrlDecoder().decode(stamped.substring("dialenc:".length(), stamped.indexOf(';'))));
            assertEquals("up-b", payload.path("u").asText());
        }
    }

    @Test
    public void testWebSearchFromAnotherDeploymentDropped() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            String answer = firstTurn(client, "claude-web-search", "up-a");

            Response second = post(client, MESSAGES_PATH, echoRequest("claude-web-search-single", answer), "api-key", "proxyKey1");

            assertEquals(200, second.status());
            assertEquals("keyC", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode content = originBody(last.get()).at("/messages/1/content");
            assertEquals(1, content.size());
            assertFalse(content.get(0).has("citations"));
        }
    }

    @Test
    public void testWebSearchLastUpstreamWins() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));
            String fromA = firstTurn(client, "claude-web-search", "up-a");
            String fromB = firstTurn(client, "claude-web-search", "up-b");

            Response third = post(client, MESSAGES_PATH, echoRequest("claude-web-search", fromA, fromB), "api-key", "proxyKey1");

            assertEquals(200, third.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode messages = originBody(last.get()).get("messages");
            assertEquals(1, messages.at("/1/content").size());
            assertEquals("cipher-b", messages.at("/3/content/1/content/0/encrypted_content").asText());
        }
    }

    @Test
    public void testWebSearchUnstampedForwarded() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, searchOriginAndRecord(last));

            Response response = post(client, MESSAGES_PATH, echoRequest("claude-web-search", searchAnswer("raw")),
                    "api-key", "proxyKey1");

            assertEquals(200, response.status());
            assertEquals("keyA", last.get().getHeader("X-UPSTREAM-KEY"));
            assertEquals("cipher-raw", originBody(last.get()).at("/messages/1/content/1/content/0/encrypted_content").asText());
        }
    }

    @Test
    public void testWebSearchPinnedFailureThenMove() throws IOException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        AtomicBoolean down = new AtomicBoolean();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                last.set(request);
                return down.get() && "keyA".equals(request.getHeader("X-UPSTREAM-KEY"))
                        ? TestWebServer.createResponse(503, "{}") : searchOrigin(request);
            });
            String answer = firstTurn(client, "claude-web-search", "up-a");
            down.set(true);

            Response failed = post(client, MESSAGES_PATH, echoRequest("claude-web-search", answer), "api-key", "proxyKey1");
            assertEquals(502, failed.status());
            assertTrue(failed.body().contains("No route"), failed.body());

            Response moved = post(client, MESSAGES_PATH, echoRequest("claude-web-search", answer), "api-key", "proxyKey1");
            assertEquals(200, moved.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            assertEquals(1, originBody(last.get()).at("/messages/1/content").size());
        }
    }

    @Test
    public void testWebSearchStampWinsOverCacheEntry() throws IOException, InterruptedException {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = newClient()) {
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                last.set(request);
                MockResponse response = searchOrigin(request);
                if ("keyA".equals(request.getHeader("X-UPSTREAM-KEY"))) {
                    response.setHeader("X-DIAL-CACHE-BREAKPOINT-PATH", "prefix.body.messages[0].content[0]");
                    response.setHeader("X-DIAL-CACHE-EXPIRE-AT", String.valueOf(Instant.now().plusSeconds(600).getEpochSecond()));
                }
                return response;
            });
            String answer = firstTurn(client, "claude-cache-tiers", "up-b");
            String pinned = "{\"model\":\"claude-cache-tiers\",\"max_tokens\":100,\"stream\":false,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"Search\"}]}";
            assertEquals(200, post(client, MESSAGES_PATH, pinned, "api-key", "proxyKey1", "X-UPSTREAM-ID", "up-a").status());
            awaitPin();

            Response second = post(client, MESSAGES_PATH, echoRequest("claude-cache-tiers", answer), "api-key", "proxyKey1");

            assertEquals(200, second.status());
            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
        }
    }

    private static TestWebServer.Handler searchOriginAndRecord(AtomicReference<RecordedRequest> last) {
        return request -> {
            last.set(request);
            return searchOrigin(request);
        };
    }

    private void assertUsed(String deployment, long expected) {
        Response response = send(HttpMethod.GET, "/v1/deployments/" + deployment + "/limits", null, null);
        verify(response, 200);
        LimitStats stats = ProxyUtil.convertToObject(response.body(), LimitStats.class);
        assertNotNull(stats);
        assertEquals(expected, stats.getDayTokenStats().getUsed());
        assertEquals(expected, stats.getMinuteTokenStats().getUsed());
    }

    private Response post(CloseableHttpClient client, String path, String body, String... headers) throws IOException {
        String uri = "http://127.0.0.1:" + serverPort + path;
        HttpUriRequestBase request = new HttpUriRequestBase(HttpMethod.POST.name(), URI.create(uri));
        request.setHeader("content-type", "application/json");
        for (int i = 0; i < headers.length; i += 2) {
            request.setHeader(headers[i], headers[i + 1]);
        }
        request.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
        return client.execute(request, ResourceBaseTest::toResponse);
    }

    private static CloseableHttpClient newClient() {
        return HttpClientBuilder.create().disableAutomaticRetries().build();
    }

    private static String readFixture(String name) throws IOException {
        try (InputStream stream = MessagesApiTest.class.getClassLoader().getResourceAsStream(name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
