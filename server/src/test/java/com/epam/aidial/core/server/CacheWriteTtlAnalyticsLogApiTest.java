package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.token.TokenUsage;
import io.vertx.core.http.HttpMethod;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;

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
