package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.data.ResponseMapping;
import com.epam.aidial.core.server.encryption.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import okhttp3.mockwebserver.MockResponse;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertLinesMatch;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ResponsesApiTest extends ResourceBaseTest {

    @Test
    public void testResponsesApi() throws IOException, InterruptedException {
        String responseBody = getResponseBody();
        try (TestWebServer server = new TestWebServer(4848)) {
            try (CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
                TestWebServer.Handler handler = request -> {
                    MockResponse response = new MockResponse();
                    response.setResponseCode(200);
                    response.setChunkedBody(responseBody, 200);
                    return response;
                };
                server.map(HttpMethod.POST, "/openai/v1/responses", handler);
                HttpUriRequest httpUriRequest = createHttpUriRequest();
                String result = client.execute(
                        httpUriRequest,
                        response -> new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8));
                assertLinesMatch(responseBody.lines(), result.lines());
                // wait for core to save usage
                Thread.sleep(1000);

                Response response = send(HttpMethod.GET, "/v1/deployments/gpt-3-turbo/limits", null, null);

                verify(response, 200);
                LimitStats limitStats = ProxyUtil.convertToObject(response.body(), LimitStats.class);
                assertNotNull(limitStats);
                assertEquals(18, limitStats.getMinuteTokenStats().getUsed());
                assertEquals(18, limitStats.getDayTokenStats().getUsed());
                assertEquals(18, limitStats.getWeekTokenStats().getUsed());
                assertEquals(18, limitStats.getMonthTokenStats().getUsed());
            }
        }
    }

    @Test
    public void testResponsesApiUnversionedPath() throws IOException, InterruptedException {
        String responseBody = getResponseBody();
        try (TestWebServer server = new TestWebServer(4848)) {
            try (CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
                TestWebServer.Handler handler = request -> {
                    MockResponse response = new MockResponse();
                    response.setResponseCode(200);
                    response.setChunkedBody(responseBody, 200);
                    return response;
                };
                server.map(HttpMethod.POST, "/openai/v1/responses", handler);
                HttpUriRequest httpUriRequest = createHttpUriRequest("/openai/responses");
                String result = client.execute(
                        httpUriRequest,
                        response -> new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8));
                assertLinesMatch(responseBody.lines(), result.lines());
            }
        }
    }

    @Test
    public void testAutoCachingPinsSecondTurnToSameUpstream() throws IOException, InterruptedException {
        AtomicReference<String> firstUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondUpstreamKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                String upstreamKey = request.getHeader("X-UPSTREAM-KEY");
                if (firstUpstreamKey.get() == null) {
                    firstUpstreamKey.set(upstreamKey);
                } else {
                    secondUpstreamKey.set(upstreamKey);
                }
                long expireAt = Instant.now().plusSeconds(600).getEpochSecond();
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json",
                        "X-DIAL-CACHE-BREAKPOINT-PATH", "prefix.body.input[0]",
                        "X-DIAL-CACHE-EXPIRE-AT", String.valueOf(expireAt));
            });

            String firstTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response first = post(client, firstTurn);
            assertEquals(200, first.status());
            Thread.sleep(1000); // wait for the async Redis update after the first turn

            String secondTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"},{\"role\":\"assistant\",\"content\":\"Hi there\"}]}";
            Response second = post(client, secondTurn);
            assertEquals(200, second.status());

            assertNotNull(firstUpstreamKey.get());
            assertEquals(firstUpstreamKey.get(), secondUpstreamKey.get());
        }
    }

    @Test
    public void testEncryptedContentAffinityPinsSecondTurnToSameUpstream() throws IOException {
        AtomicReference<String> firstUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondRequestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                String upstreamKey = request.getHeader("X-UPSTREAM-KEY");
                if (firstUpstreamKey.get() == null) {
                    firstUpstreamKey.set(upstreamKey);
                } else {
                    secondUpstreamKey.set(upstreamKey);
                    secondRequestBody.set(request.getBody().readUtf8());
                }
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":["
                                + "{\"type\":\"reasoning\",\"id\":\"rs_1\",\"encrypted_content\":\"cipher-xyz\"}],"
                                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            String firstTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response first = post(client, firstTurn);
            assertEquals(200, first.status());

            JsonNode firstResponse = ProxyUtil.MAPPER.readTree(first.body());
            JsonNode reasoningItem = firstResponse.path("output").get(0);
            String wrappedId = reasoningItem.path("id").asText();
            String wrappedContent = reasoningItem.path("encrypted_content").asText();
            assertTrue(wrappedId.startsWith("dialenc_"), "id should be wrapped: " + wrappedId);
            assertTrue(wrappedContent.startsWith("dialenc:"), "encrypted_content should be wrapped: " + wrappedContent);

            String secondTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"},"
                    + "{\"type\":\"reasoning\",\"id\":\"" + wrappedId + "\",\"encrypted_content\":\"" + wrappedContent + "\"},"
                    + "{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response second = post(client, secondTurn);
            assertEquals(200, second.status());

            assertNotNull(firstUpstreamKey.get());
            assertNotNull(secondUpstreamKey.get());
            assertEquals(firstUpstreamKey.get(), secondUpstreamKey.get());

            // the item forwarded upstream must be unwrapped back to its provider-native shape
            JsonNode forwarded = ProxyUtil.MAPPER.readTree(secondRequestBody.get());
            JsonNode forwardedReasoning = forwarded.path("input").get(1);
            assertEquals("rs_1", forwardedReasoning.path("id").asText());
            assertEquals("cipher-xyz", forwardedReasoning.path("encrypted_content").asText());
        }
    }

    @Test
    public void testEncryptedContentPassThroughForNoConfiguredUpstreamDeployment() throws IOException {
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> TestWebServer.createResponse(200,
                    "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":["
                            + "{\"type\":\"reasoning\",\"id\":\"rs_1\",\"encrypted_content\":\"cipher-xyz\"}],"
                            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                    "Content-Type", "application/json"));

            String requestBody = "{\"model\":\"model-iface-only\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response response = post(client, requestBody);
            assertEquals(200, response.status());

            JsonNode result = ProxyUtil.MAPPER.readTree(response.body());
            JsonNode reasoningItem = result.path("output").get(0);
            assertEquals("rs_1", reasoningItem.path("id").asText());
            assertEquals("cipher-xyz", reasoningItem.path("encrypted_content").asText());
        }
    }

    @Test
    public void testEncryptedContentAffinityWrapsAndUnwrapsForSingleUpstreamDeployment() throws IOException {
        AtomicReference<String> secondRequestBody = new AtomicReference<>();
        AtomicInteger requestCount = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                if (requestCount.getAndIncrement() == 1) {
                    secondRequestBody.set(request.getBody().readUtf8());
                }
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":["
                                + "{\"type\":\"reasoning\",\"id\":\"rs_1\",\"encrypted_content\":\"cipher-xyz\"}],"
                                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            String firstTurn = "{\"model\":\"gpt-3-turbo\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response first = post(client, firstTurn);
            assertEquals(200, first.status());

            JsonNode firstResponse = ProxyUtil.MAPPER.readTree(first.body());
            JsonNode reasoningItem = firstResponse.path("output").get(0);
            String wrappedId = reasoningItem.path("id").asText();
            String wrappedContent = reasoningItem.path("encrypted_content").asText();
            assertTrue(wrappedId.startsWith("dialenc_"), "id should be wrapped even with a single upstream: " + wrappedId);
            assertTrue(wrappedContent.startsWith("dialenc:"),
                    "encrypted_content should be wrapped even with a single upstream: " + wrappedContent);

            String secondTurn = "{\"model\":\"gpt-3-turbo\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"},"
                    + "{\"type\":\"reasoning\",\"id\":\"" + wrappedId + "\",\"encrypted_content\":\"" + wrappedContent + "\"},"
                    + "{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response second = post(client, secondTurn);
            assertEquals(200, second.status());

            // the item forwarded upstream must be unwrapped back to its provider-native shape
            JsonNode forwarded = ProxyUtil.MAPPER.readTree(secondRequestBody.get());
            JsonNode forwardedReasoning = forwarded.path("input").get(1);
            assertEquals("rs_1", forwardedReasoning.path("id").asText());
            assertEquals("cipher-xyz", forwardedReasoning.path("encrypted_content").asText());
        }
    }

    @Test
    public void testReasoningFromAnotherUpstreamDropped() throws IOException {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                requestBody.set(request.getBody().readUtf8());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            ObjectNode itemA = ProxyUtil.MAPPER.createObjectNode();
            itemA.put("type", "reasoning");
            itemA.put("id", "rs_1");
            itemA.put("encrypted_content", "cipher-1");
            EncryptedContentAffinityUtil.wrapOutputItem(itemA, "up-a", "responses-cache");

            ObjectNode itemB = ProxyUtil.MAPPER.createObjectNode();
            itemB.put("type", "reasoning");
            itemB.put("id", "rs_2");
            itemB.put("encrypted_content", "cipher-2");
            EncryptedContentAffinityUtil.wrapOutputItem(itemB, "up-b", "responses-cache");

            String body = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[" + itemA + "," + itemB + ",{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response response = post(client, body);
            assertEquals(200, response.status());

            // routed to the upstream of the first reasoning item; the item from the other upstream is dropped
            assertEquals("keyA", upstreamKey.get());
            JsonNode forwardedInput = ProxyUtil.MAPPER.readTree(requestBody.get()).path("input");
            assertEquals(2, forwardedInput.size());
            assertEquals("rs_1", forwardedInput.get(0).path("id").asText());
            assertEquals("cipher-1", forwardedInput.get(0).path("encrypted_content").asText());
            assertEquals("Continue", forwardedInput.get(1).path("content").asText());
        }
    }

    @Test
    public void testReasoningFromUnavailableUpstreamDropped() throws IOException {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                requestBody.set(request.getBody().readUtf8());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            ObjectNode removed = ProxyUtil.MAPPER.createObjectNode();
            removed.put("type", "reasoning");
            removed.put("id", "rs_old");
            removed.put("encrypted_content", "cipher-old");
            EncryptedContentAffinityUtil.wrapOutputItem(removed, "up-nonexistent", "responses-cache");

            ObjectNode kept = ProxyUtil.MAPPER.createObjectNode();
            kept.put("type", "reasoning");
            kept.put("id", "rs_1");
            kept.put("encrypted_content", "cipher-1");
            EncryptedContentAffinityUtil.wrapOutputItem(kept, "up-a", "responses-cache");

            String body = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[" + removed + "," + kept + ",{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response response = post(client, body);
            assertEquals(200, response.status());

            // the item of the removed upstream is dropped, the configured upstream still wins
            assertEquals("keyA", upstreamKey.get());
            JsonNode forwardedInput = ProxyUtil.MAPPER.readTree(requestBody.get()).path("input");
            assertEquals(2, forwardedInput.size());
            assertEquals("rs_1", forwardedInput.get(0).path("id").asText());
            assertEquals("Continue", forwardedInput.get(1).path("content").asText());
        }
    }

    @Test
    public void testReasoningFromRemovedUpstreamOnlyIsDroppedAndRequestIsNotPinned() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                requestBody.set(request.getBody().readUtf8());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            ObjectNode item = ProxyUtil.MAPPER.createObjectNode();
            item.put("type", "reasoning");
            item.put("id", "rs_1");
            item.put("encrypted_content", "cipher-1");
            EncryptedContentAffinityUtil.wrapOutputItem(item, "up-nonexistent", "responses-cache");

            String body = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[" + item + ",{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response response = post(client, body);
            assertEquals(200, response.status());

            JsonNode forwardedInput = ProxyUtil.MAPPER.readTree(requestBody.get()).path("input");
            assertEquals(1, forwardedInput.size());
            assertEquals("Continue", forwardedInput.get(0).path("content").asText());
        }
    }

    @Test
    public void testAgentMessageAndCompactionAffinityPinsSecondTurnToSameUpstream() throws IOException {
        AtomicReference<String> firstUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondUpstreamKey = new AtomicReference<>();
        AtomicReference<String> secondRequestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                String upstreamKey = request.getHeader("X-UPSTREAM-KEY");
                if (firstUpstreamKey.get() == null) {
                    firstUpstreamKey.set(upstreamKey);
                } else {
                    secondUpstreamKey.set(upstreamKey);
                    secondRequestBody.set(request.getBody().readUtf8());
                }
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":["
                                + "{\"type\":\"compaction\",\"id\":\"cmp_1\",\"encrypted_content\":\"cipher-cmp\"},"
                                + "{\"type\":\"agent_message\",\"id\":\"am_1\",\"author\":\"a\",\"recipient\":\"b\",\"content\":["
                                + "{\"type\":\"output_text\",\"text\":\"hi\"},{\"type\":\"encrypted_content\",\"encrypted_content\":\"cipher-am\"}]}],"
                                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            String firstTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}";
            Response first = post(client, firstTurn);
            assertEquals(200, first.status());

            JsonNode output = ProxyUtil.MAPPER.readTree(first.body()).path("output");
            JsonNode compaction = output.get(0);
            JsonNode agentMessage = output.get(1);
            assertEquals("cmp_1", compaction.path("id").asText());
            assertTrue(compaction.path("encrypted_content").asText().startsWith("dialenc:"));
            assertEquals("am_1", agentMessage.path("id").asText());
            assertEquals("hi", agentMessage.path("content").get(0).path("text").asText());
            assertTrue(agentMessage.path("content").get(1).path("encrypted_content").asText().startsWith("dialenc:"));

            String secondTurn = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,"
                    + "\"input\":[" + compaction + "," + agentMessage + ",{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response second = post(client, secondTurn);
            assertEquals(200, second.status());

            assertNotNull(firstUpstreamKey.get());
            assertEquals(firstUpstreamKey.get(), secondUpstreamKey.get());

            JsonNode forwardedInput = ProxyUtil.MAPPER.readTree(secondRequestBody.get()).path("input");
            assertEquals(3, forwardedInput.size());
            assertEquals("cipher-cmp", forwardedInput.get(0).path("encrypted_content").asText());
            assertEquals("cipher-am", forwardedInput.get(1).path("content").get(1).path("encrypted_content").asText());
        }
    }

    @Test
    public void testStreamedEncryptedContentIsStamped() throws IOException {
        String sse = """
                event: response.output_item.done
                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"compaction","id":"cmp_1","encrypted_content":"cipher-cmp"}}

                event: response.content_part.done
                data: {"type":"response.content_part.done","item_id":"am_1","output_index":1,"content_index":0,\
                "part":{"type":"encrypted_content","encrypted_content":"cipher-part"}}

                event: response.future_event.done
                data: {"type":"response.future_event.done","item_id":"am_1","encrypted_content":"cipher-top"}

                event: response.completed
                data: {"type":"response.completed","response":{"id":"resp_1","object":"response","status":"completed","output":[\
                {"type":"compaction","id":"cmp_1","encrypted_content":"cipher-cmp"}],"usage":{"input_tokens":1,"output_tokens":1,"total_tokens":2}}}

                """;
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> TestWebServer.createResponse(200, sse,
                    "Content-Type", "text/event-stream"));

            Response response = post(client, "{\"model\":\"responses-cache\",\"stream\":true,\"store\":false,"
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Hello\"}]}");
            assertEquals(200, response.status());

            JsonNode itemDone = null;
            JsonNode partDone = null;
            JsonNode futureEvent = null;
            JsonNode completed = null;
            for (String line : response.body().split("\n")) {
                if (!line.startsWith("data: {")) {
                    continue;
                }
                JsonNode event = ProxyUtil.MAPPER.readTree(line.substring("data: ".length()));
                switch (event.path("type").asText()) {
                    case "response.output_item.done" -> itemDone = event;
                    case "response.content_part.done" -> partDone = event;
                    case "response.future_event.done" -> futureEvent = event;
                    case "response.completed" -> completed = event;
                    default -> { }
                }
            }
            assertNotNull(itemDone);
            assertNotNull(partDone);
            assertNotNull(futureEvent);
            assertNotNull(completed);
            assertEquals("cmp_1", itemDone.path("item").path("id").asText());
            assertTrue(itemDone.path("item").path("encrypted_content").asText().startsWith("dialenc:"));
            assertEquals("am_1", partDone.path("item_id").asText());
            assertTrue(partDone.path("part").path("encrypted_content").asText().startsWith("dialenc:"));
            assertEquals("am_1", futureEvent.path("item_id").asText());
            assertTrue(futureEvent.path("encrypted_content").asText().startsWith("dialenc:"));
            assertTrue(completed.path("response").path("output").get(0).path("encrypted_content").asText().startsWith("dialenc:"));
        }
    }

    @Test
    public void testItemsOfOtherTypesFromAnotherUpstreamDropped() throws IOException {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                requestBody.set(request.getBody().readUtf8());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            ObjectNode compaction = ProxyUtil.MAPPER.createObjectNode();
            compaction.put("type", "compaction");
            compaction.put("id", "cmp_1");
            compaction.put("encrypted_content", "cipher-cmp");
            EncryptedContentAffinityUtil.wrapOutputItem(compaction, "up-b", "responses-cache");

            ObjectNode agentMessage = ProxyUtil.MAPPER.createObjectNode();
            agentMessage.put("type", "agent_message");
            agentMessage.put("id", "am_1");
            agentMessage.putArray("content").addObject().put("type", "encrypted_content").put("encrypted_content", "cipher-am");
            EncryptedContentAffinityUtil.wrapOutputItem(agentMessage, "up-a", "responses-cache");

            ObjectNode reasoning = ProxyUtil.MAPPER.createObjectNode();
            reasoning.put("type", "reasoning");
            reasoning.put("id", "rs_1");
            reasoning.put("encrypted_content", "cipher-rs");
            EncryptedContentAffinityUtil.wrapOutputItem(reasoning, "up-b", "responses-cache");

            String body = "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,\"input\":["
                    + compaction + "," + agentMessage + "," + reasoning + ",{\"role\":\"user\",\"content\":\"Continue\"}]}";
            Response response = post(client, body);
            assertEquals(200, response.status());

            assertEquals("keyB", upstreamKey.get());
            JsonNode forwardedInput = ProxyUtil.MAPPER.readTree(requestBody.get()).path("input");
            assertEquals(3, forwardedInput.size());
            assertEquals("cipher-cmp", forwardedInput.get(0).path("encrypted_content").asText());
            assertEquals("rs_1", forwardedInput.get(1).path("id").asText());
            assertEquals("cipher-rs", forwardedInput.get(1).path("encrypted_content").asText());
            assertEquals("Continue", forwardedInput.get(2).path("content").asText());
        }
    }

    private static final String SPAWN_AGENT_TOOLS = "\"tools\":[{\"type\":\"function\",\"name\":\"spawn_agent\",\"parameters\":{\"type\":\"object\","
            + "\"properties\":{\"message\":{\"type\":\"string\",\"encrypted\":true},\"task_name\":{\"type\":\"string\"}}}}]";

    @Test
    public void testEncryptedFunctionArgumentsRouteChildAndParentToIssuer() throws IOException {
        List<String> upstreamKeys = new CopyOnWriteArrayList<>();
        List<String> requestBodies = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                upstreamKeys.add(request.getHeader("X-UPSTREAM-KEY"));
                requestBodies.add(request.getBody().readUtf8());
                return TestWebServer.createResponse(200,
                        "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[{\"type\":\"function_call\",\"id\":\"fc_1\","
                                + "\"call_id\":\"call_1\",\"name\":\"spawn_agent\",\"arguments\":\"{\\\"message\\\":\\\"CIPHER\\\",\\\"task_name\\\":\\\"child\\\"}\"}],"
                                + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                        "Content-Type", "application/json");
            });

            Response first = post(client, "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false," + SPAWN_AGENT_TOOLS + ","
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Spawn a child\"}]}");
            assertEquals(200, first.status());
            JsonNode call = ProxyUtil.MAPPER.readTree(first.body()).path("output").get(0);
            JsonNode arguments = ProxyUtil.MAPPER.readTree(call.path("arguments").asText());
            String stampedMessage = arguments.path("message").asText();
            assertTrue(stampedMessage.startsWith("dialenc:") && stampedMessage.endsWith(";CIPHER"), stampedMessage);
            assertEquals("child", arguments.path("task_name").asText());

            // the child agent: Codex copies the message into an agent_message
            ObjectNode agentMessage = ProxyUtil.MAPPER.createObjectNode();
            agentMessage.put("type", "agent_message");
            agentMessage.put("author", "parent");
            agentMessage.put("recipient", "child");
            agentMessage.putArray("content").addObject().put("type", "encrypted_content").put("encrypted_content", stampedMessage);
            Response child = post(client, "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false,\"input\":[" + agentMessage + "]}");
            assertEquals(200, child.status());

            // the parent's next turn echoes its function call
            ObjectNode output = ProxyUtil.MAPPER.createObjectNode();
            output.put("type", "function_call_output");
            output.put("call_id", "call_1");
            output.put("output", "spawned");
            Response parent = post(client, "{\"model\":\"responses-cache\",\"stream\":false,\"store\":false," + SPAWN_AGENT_TOOLS + ","
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Spawn a child\"}," + call + "," + output + "]}");
            assertEquals(200, parent.status());

            assertEquals(3, upstreamKeys.size());
            assertEquals(upstreamKeys.get(0), upstreamKeys.get(1));
            assertEquals(upstreamKeys.get(0), upstreamKeys.get(2));
            JsonNode childInput = ProxyUtil.MAPPER.readTree(requestBodies.get(1)).path("input");
            assertEquals("CIPHER", childInput.get(0).path("content").get(0).path("encrypted_content").asText());
            JsonNode parentInput = ProxyUtil.MAPPER.readTree(requestBodies.get(2)).path("input");
            assertEquals(3, parentInput.size());
            assertEquals("{\"message\":\"CIPHER\",\"task_name\":\"child\"}", parentInput.get(1).path("arguments").asText());
        }
    }

    @Test
    public void testStoredResponseStampedByTheToolsKeptInItsMapping() throws IOException {
        String call = "{\"type\":\"function_call\",\"id\":\"fc_1\",\"call_id\":\"call_1\",\"name\":\"spawn_agent\","
                + "\"arguments\":\"{\\\"message\\\":\\\"CIPHER\\\"}\"}";
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> TestWebServer.createResponse(200,
                    "{\"id\":\"resp_stored\",\"object\":\"response\",\"output\":[" + call + "],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}",
                    "Content-Type", "application/json"));
            // the stored response read back does not echo the tools
            server.map(HttpMethod.GET, "/openai/v1/responses/resp_stored", request -> TestWebServer.createResponse(200,
                    "{\"id\":\"resp_stored\",\"object\":\"response\",\"status\":\"completed\",\"output\":[" + call + "]}",
                    "Content-Type", "application/json"));

            Response created = post(client, "{\"model\":\"responses-cache\",\"stream\":false,\"store\":true," + SPAWN_AGENT_TOOLS + ","
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Spawn a child\"}]}");
            assertEquals(200, created.status());
            String dialId = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();

            ResponseMapping mapping = dial.getProxy().getResponseMappingService().getMapping(dialId);
            assertEquals("[{\"name\":\"spawn_agent\",\"parameters\":[\"message\"]}]",
                    ProxyUtil.MAPPER.writeValueAsString(mapping.getEncryptedToolParameters()));

            Response read = send(HttpMethod.GET, "/openai/v1/responses/" + dialId, null, null);
            assertEquals(200, read.status());
            JsonNode arguments = ProxyUtil.MAPPER.readTree(ProxyUtil.MAPPER.readTree(read.body()).path("output").get(0).path("arguments").asText());
            String message = arguments.path("message").asText();
            assertTrue(message.startsWith("dialenc:") && message.endsWith(";CIPHER"), message);
        }
    }

    @Test
    public void testStreamedEncryptedArgumentDeltasMatchDone() throws IOException {
        String arguments = "{\\\"task_name\\\":\\\"child\\\",\\\"message\\\":\\\"CIPHER\\\"}";
        String sse = """
                event: response.created
                data: {"type":"response.created","response":{"id":"resp_1","object":"response","status":"in_progress","output":[]}}

                event: response.output_item.added
                data: {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","id":"fc_1","call_id":"call_1",\
                "name":"spawn_agent","arguments":""}}

                event: response.function_call_arguments.delta
                data: {"type":"response.function_call_arguments.delta","item_id":"fc_1","output_index":0,"delta":"{\\"task_name\\":\\"child\\",\\"mess"}

                event: response.function_call_arguments.delta
                data: {"type":"response.function_call_arguments.delta","item_id":"fc_1","output_index":0,"delta":"age\\":\\""}

                event: response.function_call_arguments.delta
                data: {"type":"response.function_call_arguments.delta","item_id":"fc_1","output_index":0,"delta":"CIPHER\\"}"}

                event: response.function_call_arguments.done
                data: {"type":"response.function_call_arguments.done","item_id":"fc_1","output_index":0,"arguments":"%1$s"}

                event: response.output_item.done
                data: {"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"fc_1","call_id":"call_1",\
                "name":"spawn_agent","arguments":"%1$s"}}

                event: response.completed
                data: {"type":"response.completed","response":{"id":"resp_1","object":"response","status":"completed","output":[\
                {"type":"function_call","id":"fc_1","call_id":"call_1","name":"spawn_agent","arguments":"%1$s"}],\
                "usage":{"input_tokens":1,"output_tokens":1,"total_tokens":2}}}

                """.formatted(arguments);
        try (TestWebServer server = new TestWebServer(4848); CloseableHttpClient client = HttpClientBuilder.create().disableAutomaticRetries().build()) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> TestWebServer.createResponse(200, sse,
                    "Content-Type", "text/event-stream"));

            Response response = post(client, "{\"model\":\"responses-cache\",\"stream\":true,\"store\":false," + SPAWN_AGENT_TOOLS + ","
                    + "\"input\":[{\"role\":\"user\",\"content\":\"Spawn a child\"}]}");
            assertEquals(200, response.status());

            StringBuilder deltas = new StringBuilder();
            int deltaCount = 0;
            String added = null;
            String done = null;
            String itemDone = null;
            String completed = null;
            for (String line : response.body().split("\n")) {
                if (!line.startsWith("data: {")) {
                    continue;
                }
                JsonNode event = ProxyUtil.MAPPER.readTree(line.substring("data: ".length()));
                switch (event.path("type").asText()) {
                    case "response.output_item.added" -> added = event.path("item").path("arguments").asText();
                    case "response.function_call_arguments.delta" -> {
                        deltas.append(event.path("delta").asText());
                        deltaCount++;
                    }
                    case "response.function_call_arguments.done" -> done = event.path("arguments").asText();
                    case "response.output_item.done" -> itemDone = event.path("item").path("arguments").asText();
                    case "response.completed" -> completed = event.path("response").path("output").get(0).path("arguments").asText();
                    default -> { }
                }
            }
            assertEquals("", added);
            String stampedMessage = ProxyUtil.MAPPER.readTree(done).path("message").asText();
            assertTrue(stampedMessage.startsWith("dialenc:") && stampedMessage.endsWith(";CIPHER"), stampedMessage);
            // the deltas of a call to a marked tool are held back and sent as one, just before done
            assertEquals(1, deltaCount);
            assertEquals(done, deltas.toString());
            assertEquals(done, itemDone);
            assertEquals(done, completed);
        }
    }

    private Response post(CloseableHttpClient client, String body) throws IOException {
        String uri = "http://127.0.0.1:" + serverPort + "/openai/v1/responses";
        HttpUriRequestBase request = new HttpUriRequestBase(HttpMethod.POST.name(), URI.create(uri));
        request.setHeader("Authorization", "Bearer proxyKey1");
        request.setHeader("content-type", "application/json");
        request.setEntity(new StringEntity(body, StandardCharsets.UTF_8));
        return client.execute(request, ResourceBaseTest::toResponse);
    }

    private HttpUriRequest createHttpUriRequest() {
        return createHttpUriRequest("/openai/v1/responses");
    }

    private HttpUriRequest createHttpUriRequest(String path) {
        String uri = "http://127.0.0.1:" + serverPort + path;
        String requestBody = """
                {
                   "model": "gpt-3-turbo",
                   "stream": true,
                   "input": "Knock, knock"
                 }
                """;
        HttpUriRequest httpUriRequest = new HttpUriRequestBase(HttpMethod.POST.name(), URI.create(uri));
        httpUriRequest.setHeader("Authorization", "Bearer proxyKey1");
        httpUriRequest.setHeader("content-type", "application/json");
        httpUriRequest.setEntity(new StringEntity(requestBody));
        return httpUriRequest;
    }

    private static String getResponseBody() throws IOException {
        try (InputStream stream = ResponsesApiTest.class.getClassLoader().getResourceAsStream("responses-sse.txt")) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
