package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.util.UrlUtil;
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
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void chatKeyWithRemainingInterceptorsCallsMessagesWithoutInterceptors() {
        assertChatKeyUsesMessagesChain("dual-empty-chain", false);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void chatKeyWithRemainingInterceptorsStartsTheMessagesChain() {
        assertChatKeyUsesMessagesChain("dual-guarded-chain", false);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void lastChatInterceptorKeyStartsTheMessagesChain() {
        assertChatKeyUsesMessagesChain("dual-guarded-chain", true);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void lastChatInterceptorKeyCallsMessagesWithoutInterceptors() {
        assertChatKeyUsesMessagesChain("dual-empty-chain", true);
    }

    private void assertChatKeyUsesMessagesChain(String deployment, boolean fromLastInterceptor) {
        List<RecordedRequest> first = new CopyOnWriteArrayList<>();
        List<RecordedRequest> second = new CopyOnWriteArrayList<>();
        AtomicInteger chatSecond = new AtomicInteger();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            TestWebServer.Handler callMessages = request -> {
                Response next = send(HttpMethod.POST, MESSAGES_PATH, null, requestBody(deployment, false),
                        "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(next.status(), "{}", "Content-Type", "application/json");
            };
            server.map(HttpMethod.POST, "/chat-only", request -> {
                if (!fromLastInterceptor) {
                    return callMessages.map(request);
                }
                Response next = send(HttpMethod.POST, "/openai/deployments/interceptor/chat/completions", null,
                        request.getBody().readUtf8(), "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/chat-second", request -> {
                chatSecond.incrementAndGet();
                return callMessages.map(request);
            });
            mapInterceptor(server, "i1", first);
            mapInterceptor(server, "i2", second);
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            Response response = send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null,
                    requestBody(deployment, false), "Content-Type", "application/json");

            assertEquals(200, response.status(), response.body());
            assertEquals(fromLastInterceptor ? 1 : 0, chatSecond.get());
            int expectedMessagesInterceptors = deployment.equals("dual-guarded-chain") ? 1 : 0;
            assertEquals(expectedMessagesInterceptors, first.size());
            assertEquals(expectedMessagesInterceptors, second.size());
            assertEquals(1, origin.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void messagesSkipsTranslatedAndUnservedInterceptors() {
        AtomicInteger translator = new AtomicInteger();
        AtomicInteger origin = new AtomicInteger();
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/translator" + MESSAGES_PATH, request -> {
                translator.incrementAndGet();
                return TestWebServer.createResponse(500, "An interceptor must not call a translator");
            });
            mapInterceptor(server, "shared-base", received);
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            Response response = postMessages(requestBody("claude-unusable-guards", false));

            assertEquals(200, response.status(), response.body());
            assertEquals(0, translator.get());
            assertEquals(1, received.size());
            assertEquals(1, origin.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void escapedApplicationNameContinuesTheChain() throws IOException {
        assertEscapedApplicationChain(false);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void routerSelectedEscapedApplicationNameContinuesTheChain() throws IOException {
        assertEscapedApplicationChain(true);
    }

    private void assertEscapedApplicationChain(boolean throughRouter) throws IOException {
        String applicationName = "applications/public/guarded app";
        String application = """
                {
                  "interfaces": {"anthropicMessages": {"base_url": "http://localhost:4848/app"}},
                  "interceptors": ["i1", "i2"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/" + UrlUtil.encodePath(applicationName), null, application,
                "authorization", "admin"), 200);

        List<String> targets = new CopyOnWriteArrayList<>();
        AtomicInteger origin = new AtomicInteger();
        AtomicInteger decisions = new AtomicInteger();
        String verdict = "{\"candidates\":[" + ProxyUtil.MAPPER.writeValueAsString(applicationName) + "]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            for (String name : List.of("i1", "i2")) {
                server.map(HttpMethod.POST, "/" + name + MESSAGES_PATH, request -> {
                    targets.add(request.getHeader("x-dial-deployment-id"));
                    // Bound a broken callback loop so the regression fails without hanging the test.
                    if (targets.size() > 2) {
                        return TestWebServer.createResponse(500, "Interceptor chain restarted");
                    }
                    Response next = send(HttpMethod.POST, MESSAGES_PATH, null, request.getBody().readUtf8(),
                            "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.POST, "/app" + MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/router/decide", request -> {
                decisions.incrementAndGet();
                return TestWebServer.createResponse(200, verdict, "Content-Type", "application/json");
            });

            Response response = postMessages(requestBody(throughRouter ? "claude-router" : applicationName, false));

            assertEquals(200, response.status(), response.body());
            assertEquals(List.of(applicationName, applicationName), targets);
            assertEquals(1, origin.get());
            assertEquals(throughRouter ? 1 : 0, decisions.get());
        }
    }

    // the global g ran in front of the router, so the candidate's chain is i2 alone; i2's call back must not start the candidate's whole chain
    @Test
    @DialConfigLocation("dial-config/messages-global-interceptors.json")
    void routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun() {
        List<String> calls = new CopyOnWriteArrayList<>();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            for (String name : List.of("g", "i2")) {
                server.map(HttpMethod.POST, "/" + name + MESSAGES_PATH, request -> {
                    calls.add(name);
                    if (calls.size() > 4) {
                        return TestWebServer.createResponse(500, "Interceptor chain restarted");
                    }
                    Response next = send(HttpMethod.POST, MESSAGES_PATH, null, request.getBody().readUtf8(),
                            "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.POST, "/router/decide", 200, "{\"candidates\":[\"claude-two-guards\"]}", "Content-Type", "application/json");
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            Response response = postMessages(requestBody("claude-router", false));

            assertEquals(200, response.status(), response.body());
            assertEquals(List.of("g", "i2"), calls);
            assertEquals(1, origin.get());
        }
    }

    // router-deployment "Chosen deployment served as if called directly": a router's candidate skips the caller's whole
    // chain, which here leaves none; that was a 500
    @Test
    @DialConfigLocation(CONFIG)
    void interceptorCallsRouterThatPicksTheChainsDeployment() {
        List<RecordedRequest> second = new CopyOnWriteArrayList<>();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/i1" + MESSAGES_PATH, request -> {
                Response routed = send(HttpMethod.POST, MESSAGES_PATH, null, requestBody("claude-router", false),
                        "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(routed.status(), routed.body(), "Content-Type", "application/json");
            });
            mapInterceptor(server, "i2", second);
            server.map(HttpMethod.POST, "/router/decide", 200, "{\"candidates\":[\"claude-chain\"]}", "Content-Type", "application/json");
            server.map(HttpMethod.POST, MESSAGES_PATH, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, MESSAGE, "Content-Type", "application/json");
            });

            Response response = postMessages(requestBody("claude-chain", false));

            assertEquals(200, response.status(), response.body());
            assertEquals(List.of(), second);
            assertEquals(1, origin.get());
        }
    }

    // the same on /openai/deployments, where the empty list sent the call back to the chain's deployment again and again
    @Test
    @DialConfigLocation(CONFIG)
    void chatInterceptorCallsRouterThatPicksTheChainsDeployment() {
        String path = "/openai/deployments/dual-empty-chain/chat/completions";
        String answer = "{\"id\":\"c1\",\"object\":\"chat.completion\",\"model\":\"dual-empty-chain\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}";
        AtomicInteger chatSecond = new AtomicInteger();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat-only", request -> {
                Response routed = send(HttpMethod.POST, "/openai/deployments/claude-router/chat/completions", null,
                        request.getBody().readUtf8(), "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(routed.status(), routed.body(), "Content-Type", "application/json");
            });
            server.map(HttpMethod.POST, "/chat-second", request -> {
                chatSecond.incrementAndGet();
                return TestWebServer.createResponse(500, "");
            });
            server.map(HttpMethod.POST, "/router/decide", 200, "{\"candidates\":[\"dual-empty-chain\"]}", "Content-Type", "application/json");
            server.map(HttpMethod.POST, path, request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, answer, "Content-Type", "application/json");
            });

            Response response = send(HttpMethod.POST, path, null, "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "Content-Type", "application/json");

            assertEquals(200, response.status(), response.body());
            assertEquals(0, chatSecond.get());
            assertEquals(1, origin.get());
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

    @Test
    @DialConfigLocation(CONFIG)
    void chatCompletionFailsAtAnInterceptorWhoseTranslatorIsNotRegistered() {
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/deployments/gpt-missing-translator-guarded/chat/completions", request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, "{}", "Content-Type", "application/json");
            });

            Response response = send(HttpMethod.POST, "/openai/deployments/gpt-missing-translator-guarded/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "Content-Type", "application/json");

            // the guard declares chat completions, so it is not bypassed
            assertEquals(503, response.status(), response.body());
            assertEquals(0, origin.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void responsesRequestSkipsInterceptorsWithoutResponsesInterface() {
        AtomicInteger guard = new AtomicInteger();
        AtomicInteger origin = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            for (String path : List.of("/dual-guard", "/chat-only")) {
                server.map(HttpMethod.POST, path, request -> {
                    guard.incrementAndGet();
                    return TestWebServer.createResponse(200, "{}", "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                origin.incrementAndGet();
                return TestWebServer.createResponse(200, "{}", "Content-Type", "application/json");
            });

            // neither guard has a Responses endpoint, whether or not it also declares Anthropic Messages
            for (String model : List.of("gpt-responses", "gpt-responses-chat-guard")) {
                Response response = send(HttpMethod.POST, "/openai/v1/responses", null,
                        "{\"model\":\"" + model + "\",\"input\":\"hi\"}", "Content-Type", "application/json");
                assertEquals(200, response.status(), model + ": " + response.body());
            }
            assertEquals(2, origin.get());
            assertEquals(0, guard.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorDoesNotReceiveTheClientsBearerToken() {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i1", received);
            server.map(HttpMethod.POST, MESSAGES_PATH, 200, MESSAGE, "Content-Type", "application/json");

            Response response = postMessagesWithBearerKey(requestBody("claude-guarded", false));

            assertEquals(200, response.status(), response.body());
            assertNull(received.getFirst().getHeader("authorization"));
            assertNotNull(received.getFirst().getHeader("api-key"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorWithForwardAuthTokenReceivesTheClientsBearerToken() {
        List<RecordedRequest> received = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptor(server, "i-forward", received);
            server.map(HttpMethod.POST, MESSAGES_PATH, 200, MESSAGE, "Content-Type", "application/json");

            Response response = postMessagesWithBearerKey(requestBody("claude-forwarded", false));

            assertEquals(200, response.status(), response.body());
            assertEquals("Bearer proxyKey1", received.getFirst().getHeader("authorization"));
        }
    }

    // as Claude Code sends a DIAL API key from ANTHROPIC_AUTH_TOKEN; the test validator answers it as an API key
    private Response postMessagesWithBearerKey(String body) {
        return send(HttpMethod.POST, MESSAGES_PATH, null, body, "Authorization", "Bearer proxyKey1",
                "Content-Type", "application/json", "anthropic-version", "2023-06-01");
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
