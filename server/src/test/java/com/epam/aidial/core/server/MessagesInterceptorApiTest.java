package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.util.ProxyUtil;
import io.vertx.core.http.HttpMethod;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesInterceptorApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/messages-interceptors.json";
    private static final String MESSAGES_PATH = "/anthropic/v1/messages";
    private static final String COUNT_TOKENS_PATH = "/anthropic/v1/messages/count_tokens";
    private static final String MESSAGE = "{\"id\":\"msg_01\",\"type\":\"message\",\"role\":\"assistant\","
            + "\"model\":\"claude\",\"content\":[{\"type\":\"text\",\"text\":\"Who's there?\"}],"
            + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":10,\"output_tokens\":8}}";

    private static String requestBody(String model, boolean stream) {
        return "{\"model\":\"" + model + "\",\"max_tokens\":100,\"stream\":" + stream
                + ",\"messages\":[{\"role\":\"user\",\"content\":\"Knock, knock\"}]}";
    }

    private Response postMessages(String body) {
        return send(HttpMethod.POST, MESSAGES_PATH, null, body, "Content-Type", "application/json", "anthropic-version", "2023-06-01");
    }

    /**
     * An interceptor at {@code /<name>/anthropic/v1/messages} that records what it receives, calls Core back with the
     * key Core sent it and the body it received, and marks the answer it relays.
     */
    private void mapInterceptor(TestWebServer server, String name, List<RecordedRequest> received) {
        server.map(HttpMethod.POST, "/" + name + MESSAGES_PATH, request -> {
            received.add(request);
            Response next = send(HttpMethod.POST, MESSAGES_PATH, null, request.getBody().readUtf8(),
                    "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
            String body = next.body().replace("\"stop_reason\"", "\"via_" + name + "\":true,\"stop_reason\"");
            String contentType = next.headers().entrySet().stream()
                    .filter(header -> header.getKey().equalsIgnoreCase("content-type"))
                    .map(Map.Entry::getValue)
                    .findFirst().orElse("application/json");
            return TestWebServer.createResponse(next.status(), body, "Content-Type", contentType);
        });
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorReceivesTheAnthropicRequest() throws InterruptedException {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", received);
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            String body = requestBody("claude-guarded", false);
            Response response = postMessages(body);

            assertEquals(200, response.status(), response.body());
            assertTrue(response.body().contains("\"via_i1\":true"), response.body());
            assertEquals(1, origin.get());

            RecordedRequest request = received.getFirst();
            assertEquals("claude-guarded", request.getHeader("x-dial-deployment-id"));
            assertNotNull(request.getHeader("api-key"));
            assertNotEquals("proxyKey1", request.getHeader("api-key"));
            assertEquals("2023-06-01", request.getHeader("anthropic-version"));

            Thread.sleep(1000); // wait for core to save usage
            assertUsed("claude-guarded", 18);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void receivedBodyIsTheClientsBody() throws IOException {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        List<String> bodies = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/i1" + MESSAGES_PATH, request -> {
                received.add(request);
                bodies.add(request.getBody().readUtf8());
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            String body = requestBody("claude-guarded", false);
            Response response = postMessages(body);

            assertEquals(200, response.status(), response.body());
            assertEquals(1, received.size());
            assertEquals(ProxyUtil.MAPPER.readTree(body), ProxyUtil.MAPPER.readTree(bodies.getFirst()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void chatOnlyInterceptorIsSkipped() {
        AtomicInteger chatOnly = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat-only", request -> {
                chatOnly.incrementAndGet();
                return TestWebServer.createResponse(500, "");
            });
            server.map(HttpMethod.POST, MESSAGES_PATH, 200, MESSAGE, "Content-Type", "application/json");

            Response response = postMessages(requestBody("claude-chat-intercepted", false));

            assertEquals(200, response.status(), response.body());
            assertEquals(MESSAGE, response.body());
            assertEquals(0, chatOnly.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void chainSkipsTheChatOnlyInterceptor() {
        List<RecordedRequest> first = new CopyOnWriteArrayList<>();
        List<RecordedRequest> second = new CopyOnWriteArrayList<>();
        AtomicInteger chatOnly = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", first);
            mapInterceptor(server, "i2", second);
            server.map(HttpMethod.POST, "/chat-only", request -> {
                chatOnly.incrementAndGet();
                return TestWebServer.createResponse(500, "");
            });
            server.map(HttpMethod.POST, MESSAGES_PATH, 200, MESSAGE, "Content-Type", "application/json");

            Response response = postMessages(requestBody("claude-chain", false));

            assertEquals(200, response.status(), response.body());
            // i2 marked the deployment's answer first, then i1 marked i2's answer
            assertTrue(response.body().contains("\"via_i2\":true,\"via_i1\":true,\"stop_reason\""), response.body());
            assertEquals(1, first.size());
            assertEquals(1, second.size());
            assertEquals(0, chatOnly.get());
            assertEquals("claude-chain", second.getFirst().getHeader("x-dial-deployment-id"));
            assertNotEquals(first.getFirst().getHeader("api-key"), second.getFirst().getHeader("api-key"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorCallsAnotherDeploymentThenGoesOnAlongTheChain() {
        AtomicInteger other = new AtomicInteger();
        AtomicInteger origin = new AtomicInteger();
        List<Integer> otherStatus = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            // as a safety check does: ask a classifier deployment with the key Core sent, then send the request on
            server.map(HttpMethod.POST, "/i1" + MESSAGES_PATH, request -> {
                String body = request.getBody().readUtf8();
                String key = request.getHeader("api-key");
                Response classified = send(HttpMethod.POST, MESSAGES_PATH, null, body.replace("claude-guarded", "claude-other"),
                        "api-key", key, "Content-Type", "application/json");
                otherStatus.add(classified.status());
                Response next = send(HttpMethod.POST, MESSAGES_PATH, null, body, "api-key", key, "Content-Type", "application/json");
                return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/other" + MESSAGES_PATH, request -> {
                other.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            Response response = postMessages(requestBody("claude-guarded", false));

            assertEquals(200, response.status(), response.body());
            assertEquals(List.of(200), otherStatus);
            assertEquals(1, other.get());
            assertEquals(1, origin.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void streamedAnswerPassesThroughTheInterceptor() throws IOException {
        String sse = readFixture("anthropic-messages-sse.txt");
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", received);
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                MockResponse response = new MockResponse();
                response.setResponseCode(200);
                response.setHeader("Content-Type", "text/event-stream");
                response.setChunkedBody(sse, 200);
                return response;
            });

            Response response = postMessages(requestBody("claude-guarded", true));

            assertEquals(200, response.status(), response.body());
            assertTrue(response.body().contains("message_stop"), response.body());
            assertTrue(response.body().contains("\"via_i1\":true"), response.body());
            assertEquals(1, received.size());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void countTokensIsNotIntercepted() {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", received);
            server.map(HttpMethod.POST, COUNT_TOKENS_PATH, 200, "{\"input_tokens\":5}", "Content-Type", "application/json");

            Response response = send(HttpMethod.POST, COUNT_TOKENS_PATH, null, requestBody("claude-guarded", false),
                    "Content-Type", "application/json");

            assertEquals(200, response.status(), response.body());
            assertEquals("{\"input_tokens\":5}", response.body());
            assertEquals(0, received.size());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void chatCompletionSkipsAnAnthropicOnlyInterceptor() {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", received);
            server.map(HttpMethod.POST, "/openai/deployments/gpt-guarded/chat/completions", request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, "{}", "Content-Type", "application/json");
            });

            Response response = send(HttpMethod.POST, "/openai/deployments/gpt-guarded/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "Content-Type", "application/json");

            assertEquals(200, response.status(), response.body());
            assertEquals(0, received.size());
            assertEquals(1, origin.get());
        }
    }

    private void assertUsed(String deployment, long expected) {
        Response response = send(HttpMethod.GET, "/v1/deployments/" + deployment + "/limits", null, null);
        verify(response, 200);
        LimitStats stats = ProxyUtil.convertToObject(response.body(), LimitStats.class);
        assertNotNull(stats);
        assertEquals(expected, stats.getDayTokenStats().getUsed());
    }

    private static String readFixture(String name) throws IOException {
        try (InputStream stream = MessagesInterceptorApiTest.class.getClassLoader().getResourceAsStream(name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
