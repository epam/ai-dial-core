package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the OpenAI-native {@code POST /openai/v1/chat/completions} endpoint: same behavior as
 * {@code /openai/deployments/{id}/chat/completions}, but the deployment is resolved from the
 * request body's {@code model} field instead of the URL path.
 */
public class ChatCompletionApiTest extends ResourceBaseTest {

    @Test
    public void testChatCompletions_Success() {
        String answer = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-35-turbo\","
                + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request ->
                    TestWebServer.createResponse(200, answer, "Content-Type", "application/json"));

            Response response = send(HttpMethod.POST, "/openai/v1/chat/completions", null,
                    "{\"model\":\"gpt-3-turbo\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "content-type", "application/json");

            verify(response, 200);
            assertTrue(response.body().contains("\"content\":\"hi\""));
            assertEquals(1, awaitAnalyticsRows(1).size());
        }
    }

    @Test
    public void testChatCompletions_MissingModel_BadRequest() {
        Response response = send(HttpMethod.POST, "/openai/v1/chat/completions", null,
                "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                "content-type", "application/json");

        verify(response, 400);
    }

    @Test
    public void testChatCompletions_UnknownModel_NotFound() {
        Response response = send(HttpMethod.POST, "/openai/v1/chat/completions", null,
                "{\"model\":\"no-such-model\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                "content-type", "application/json");

        verify(response, 404);
    }

    private static final String CHAT_PATH = "/openai/deployments/claude-web-search/chat/completions";
    private static final String SINGLE_PATH = "/openai/deployments/claude-web-search-single/chat/completions";
    private static final String FIRST_TURN = "{\"messages\":[{\"role\":\"user\",\"content\":\"Search\"}]}";

    private static String searchState(String suffix) {
        return "{\"claude_message_content\":[{\"type\":\"thinking\",\"thinking\":\"x\",\"signature\":\"sig\"},"
                + "{\"type\":\"server_tool_use\",\"id\":\"srv_" + suffix + "\",\"name\":\"web_search\",\"input\":{\"query\":\"q\"}},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srv_" + suffix + "\",\"content\":["
                + "{\"type\":\"web_search_result\",\"url\":\"u\",\"encrypted_content\":\"cipher-" + suffix + "\"}]},"
                + "{\"type\":\"text\",\"text\":\"answer\",\"citations\":["
                + "{\"type\":\"web_search_result_location\",\"url\":\"u\",\"encrypted_index\":\"idx-" + suffix + "\"}]}]}";
    }

    private static String chatAnswer(String suffix) {
        return "{\"id\":\"c1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"claude\",\"choices\":[{\"index\":0,"
                + "\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"answer\","
                + "\"custom_content\":{\"state\":" + searchState(suffix) + "}}}]}";
    }

    /** The chat answer of the origin, by the upstream key: {@code keyA} gives suffix {@code a}, {@code keyB} {@code b}. */
    private static TestWebServer.Handler chatOrigin(AtomicReference<RecordedRequest> last) {
        return request -> {
            last.set(request);
            String key = request.getHeader("X-UPSTREAM-KEY");
            return TestWebServer.createResponse(200, chatAnswer(key.substring(3).toLowerCase()), "Content-Type", "application/json");
        };
    }

    @SneakyThrows
    private static String echoChat(String model, String answer) {
        ObjectNode body = ProxyUtil.MAPPER.createObjectNode();
        body.put("model", model);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "user").put("content", "Search");
        ObjectNode assistant = messages.addObject();
        assistant.put("role", "assistant").put("content", "answer");
        assistant.set("custom_content", ProxyUtil.MAPPER.readTree(answer).at("/choices/0/message/custom_content"));
        messages.addObject().put("role", "user").put("content", "Next");
        return body.toString();
    }

    private Response chat(String path, String body, String... headers) {
        String[] all = new String[headers.length + 2];
        all[0] = "content-type";
        all[1] = "application/json";
        System.arraycopy(headers, 0, all, 2, headers.length);
        return send(HttpMethod.POST, path, null, body, all);
    }

    @SneakyThrows
    private static JsonNode originState(RecordedRequest request) {
        return ProxyUtil.MAPPER.readTree(request.getBody().snapshot().utf8())
                .at("/messages/1/custom_content/state/claude_message_content");
    }

    private static void assertStamped(String value, String original) {
        assertTrue(value.startsWith("dialenc:") && value.endsWith(";" + original), value);
    }

    @Test
    public void testWebSearchStateStampedInJson() throws Exception {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, CHAT_PATH, chatOrigin(new AtomicReference<>()));

            Response response = chat(CHAT_PATH, FIRST_TURN);

            verify(response, 200);
            JsonNode state = ProxyUtil.MAPPER.readTree(response.body())
                    .at("/choices/0/message/custom_content/state/claude_message_content");
            assertStamped(state.at("/2/content/0/encrypted_content").asText(), "cipher-a");
            assertStamped(state.at("/3/citations/0/encrypted_index").asText(), "idx-a");
            assertEquals("sig", state.at("/0/signature").asText());
        }
    }

    @Test
    public void testWebSearchStateStamped() {
        String chunk = "{\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\","
                + "\"content\":\"\",\"custom_content\":{\"state\":" + searchState("a") + "}}}]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, CHAT_PATH, request -> {
                MockResponse response = new MockResponse();
                response.setResponseCode(200);
                response.setHeader("Content-Type", "text/event-stream");
                response.setChunkedBody("data: " + chunk + "\n\ndata: [DONE]\n\n", 200);
                return response;
            });

            String body = chat(CHAT_PATH, "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"Search\"}]}").body();

            assertTrue(body.contains("\"encrypted_content\":\"dialenc:") && body.contains(";cipher-a\""), body);
            assertTrue(body.contains("\"encrypted_index\":\"dialenc:") && body.contains(";idx-a\""), body);
        }
    }

    @Test
    public void testWebSearchStateSecondTurnPinned() {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, CHAT_PATH, chatOrigin(last));
            String answer = chat(CHAT_PATH, FIRST_TURN, "X-UPSTREAM-ID", "up-b").body();

            verify(chat(CHAT_PATH, echoChat("claude-web-search", answer)), 200);

            assertEquals("keyB", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode state = originState(last.get());
            assertEquals("cipher-b", state.at("/2/content/0/encrypted_content").asText());
            assertEquals("idx-b", state.at("/3/citations/0/encrypted_index").asText());
        }
    }

    @Test
    public void testWebSearchStateBlocksDropped() {
        AtomicReference<RecordedRequest> last = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, CHAT_PATH, chatOrigin(last));
            server.map(HttpMethod.POST, SINGLE_PATH, chatOrigin(last));
            String answer = chat(CHAT_PATH, FIRST_TURN, "X-UPSTREAM-ID", "up-a").body();

            verify(chat(SINGLE_PATH, echoChat("claude-web-search-single", answer)), 200);

            assertEquals("keyC", last.get().getHeader("X-UPSTREAM-KEY"));
            JsonNode state = originState(last.get());
            assertEquals(2, state.size());
            assertEquals("thinking", state.at("/0/type").asText());
            assertEquals("text", state.at("/1/type").asText());
            assertFalse(state.at("/1").has("citations"));
        }
    }
}
