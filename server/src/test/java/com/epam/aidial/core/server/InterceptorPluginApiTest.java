package com.epam.aidial.core.server;

import com.epam.aidial.core.plugin.Caller;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.server.config.TestOriginPluginProvider;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Interceptors served by a plugin: interceptor {@code pi} served by plugin {@code p1} of id {@code test-origin}, in
 * front of model {@code m} behind an HTTP origin on port {@value #ORIGIN_PORT}. The plugin answers by itself, or calls on
 * through its host as {@code X-Test-Call} says. Each test creates its own entries through the Configuration API.
 */
public class InterceptorPluginApiTest extends ResourceBaseTest {

    // deployment-origin "Interceptor plugin request"; plugin-registry "Plugin targets are a hint", scenario "Interceptor
    // naming an entry outside the declared targets": test-origin declares only the target router

    @Test
    @SneakyThrows
    void testChatCompletionHandedToTheInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = send(HttpMethod.POST, "/openai/deployments/m/chat/completions", "api-version=1", CHAT_BODY, JSON);

        verify(response, 200);
        assertTrue(response.body().contains("\"content\":\"ok\""), response.body());
        Request request = onlyRequest();
        assertEquals(HttpMethod.POST, request.method());
        assertEquals("/openai/deployments/pi/chat/completions?api-version=1", request.uri());
        assertTrue(request.body().toString().contains("\"messages\""), request.body().toString());
        assertEquals(ProxyUtil.MAPPER.readTree(request.body().getBytes()), request.bodyTree());
        assertEquals("m", request.headers().get("X-DIAL-DEPLOYMENT-ID"));
        assertNotNull(request.headers().get("API-KEY"));
        assertNotEquals("proxyKey1", request.headers().get("API-KEY"));
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testCallerHandedToTheInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY), 200);

        Caller caller = onlyRequest().caller();
        assertEquals("EPM-RTC-GPT", caller.project());
        assertEquals(List.of("default"), caller.roles());
        assertNull(caller.userId());
    }

    @Test
    void testInterceptorsBaseUrlWithPathAfterThePluginName() {
        plugin("p1");
        verify(adminPut("/v1/interceptors/platform/pi", """
                {"baseUrl": "dial-plugin://p1/v2", "interfaces": {"openaiChatCompletions": {}}}
                """), 200);
        model("m", "[\"pi\"]", "openaiChatCompletions");

        verify(send(HttpMethod.POST, "/openai/deployments/m/chat/completions", "api-version=1", CHAT_BODY, JSON), 200);

        assertEquals("/v2/openai/deployments/pi/chat/completions?api-version=1", onlyRequest().uri());
    }

    // deployment-origin "Interceptor plugin on every route that runs interceptors"

    @Test
    void testEmbeddingsHandedToTheInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        verify(adminPut("/v1/models/platform/e", """
                {"type": "embedding", "endpoint": "%s/openai/deployments/e/embeddings", "interceptors": ["pi"]}
                """.formatted(ORIGIN)), 200);

        verify(chat("/openai/deployments/e/embeddings", "{\"input\":\"hi\"}"), 200);

        assertEquals("/openai/deployments/pi/embeddings", onlyRequest().uri());
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testUnifiedChatEndpointHandedToTheInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        verify(chat("/openai/v1/chat/completions", chatBody("m")), 200);

        assertEquals("/openai/v1/chat/completions", onlyRequest().uri());
    }

    @Test
    void testResponsesCreateHandedToTheInterceptorsPlugin() {
        interceptor("pi", "p1", "openaiResponses");
        model("m", "[\"pi\"]", "openaiResponses");

        verify(chat("/openai/v1/responses", RESPONSES_BODY), 200);

        Request request = onlyRequest();
        assertEquals(HttpMethod.POST, request.method());
        assertEquals("/openai/v1/responses", request.uri());
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testResponsesItemOperationHandedToTheInterceptorsPlugin() {
        interceptor("pi", "p1", "openaiResponses");
        model("m", "[\"pi\"]", "openaiResponses");
        String id = createdThroughThePlugin();

        verify(send(HttpMethod.GET, "/openai/v1/responses/" + id), 200);

        Request item = lastRequest();
        assertEquals(HttpMethod.GET, item.method());
        assertEquals("/openai/v1/responses/" + id, item.uri());
        assertEquals(0, item.body().length());
    }

    @Test
    void testMessagesHandedToTheInterceptorsPlugin() {
        interceptor("pi", "p1", "anthropicMessages");
        model("m", "[\"pi\"]", "anthropicMessages");
        String body = messagesBody("m");

        verify(send(HttpMethod.POST, "/anthropic/v1/messages", null, body,
                "Authorization", "Bearer proxyKey1", "Content-Type", "application/json", "anthropic-version", "2023-06-01"), 200);

        Request request = onlyRequest();
        assertEquals("/anthropic/v1/messages", request.uri());
        assertEquals(readTree(body), readTree(request.body().toString()));
        assertEquals("m", request.headers().get("X-DIAL-DEPLOYMENT-ID"));
        assertNotNull(request.headers().get("API-KEY"));
        assertNotEquals("proxyKey1", request.headers().get("API-KEY"));
        assertNull(request.headers().get("Authorization"));
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testTokenCountingHandedToThePlugin() {
        interceptor("pi", "p1", "anthropicMessages");
        model("m", "[\"pi\"]", "anthropicMessages");
        String body = messagesBody("m");

        verify(chat(COUNT_TOKENS_PATH, body), 200);

        Request request = onlyRequest();
        assertEquals(HttpMethod.POST, request.method());
        assertEquals(COUNT_TOKENS_PATH, request.uri());
        assertEquals(readTree(body), readTree(request.body().toString()));
        assertEquals("m", request.headers().get("X-DIAL-DEPLOYMENT-ID"));
        assertNotNull(request.headers().get("API-KEY"));
        assertNotEquals("proxyKey1", request.headers().get("API-KEY"));
        assertTrue(originRequests.isEmpty());
    }

    // deployment-origin "Interceptor plugin answer"

    @Test
    void testGuardAnswersByItself() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Status", "400");

        assertEquals(400, response.status(), response.body());
        assertTrue(originRequests.isEmpty());
        assertNoRows();
    }

    @Test
    @SneakyThrows
    void testStreamedAnswerFromTheInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", STREAM_BODY);

        verify(response, 200);
        assertTrue(response.body().contains("data: "), response.body());
        assertTrue(response.body().trim().endsWith("data: [DONE]"), response.body());
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testInterceptorsKeyDeletedWhenItsPassEnds() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY), 200);

        assertKeyDeleted(onlyRequest().headers().get("API-KEY"));
    }

    // deployment-origin "Interceptor plugin failure"

    @Test
    void testInterceptorsPluginEntryMissing() {
        verify(adminPut("/v1/interceptors/platform/pi", embeddedChat("missing")), 200);
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY);

        assertBadGateway(response, "Failed to connect to upstream server");
        assertTrue(originRequests.isEmpty());
        assertNoRows();
    }

    @Test
    void testInterceptorsPluginCannotBeCreated() {
        verify(adminPut("/v1/plugins/platform/p2", "{\"pluginId\": \"" + TestOriginPluginProvider.ID + "\", \"settings\": {\"failCreate\": true}}"), 200);
        verify(adminPut("/v1/interceptors/platform/pi", embeddedChat("p2")), 200);
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY);

        assertBadGateway(response, "Failed to connect to upstream server");
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testInterceptorsPluginCallFails() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Fail", "call");

        assertBadGateway(response, "Failed to receive response header from interceptor");
        assertTrue(originRequests.isEmpty());
        assertNoRows();
    }

    @Test
    void testInterceptorsPluginAnswersNull() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Fail", "null");

        assertBadGateway(response, "Failed to receive response header from interceptor");
    }

    // deployment-origin "Client gone from an interceptor plugin"

    @Test
    @SneakyThrows
    void testClientDisconnectsMidStreamFromAnInterceptorsPlugin() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        HttpResponse<InputStream> response = streamed("/openai/deployments/m/chat/completions", "X-Test-Hold", "true");
        try (InputStream body = response.body()) {
            assertEquals(200, response.statusCode());
            assertTrue(body.read(new byte[16]) > 0);
        }

        awaitCondition(() -> TestOriginPluginProvider.CANCELLED.get() == 1);
    }

    // deployment-origin "Client gone from an interceptor plugin", scenario "Interceptor's plugin told the client is
    // gone"; "Interceptor plugin failing after its client left"

    @Test
    @SneakyThrows
    void testInterceptorsKeyDeletedAfterItsClientLeft() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        try (Socket socket = openRequest("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Await-Cancel", "true")) {
            awaitCondition(() -> TestOriginPluginProvider.REQUESTS.size() == 1);
        }
        awaitCondition(() -> TestOriginPluginProvider.TOLD_CANCELLED.get() == 1);

        assertKeyDeleted(onlyRequest().headers().get("API-KEY"));
        assertNoRows();
    }

    // deployment-interfaces-config "Route rules for a plugin interceptor"

    @Test
    void testChatOnlyPluginInterceptorOnTheResponsesApi() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions", "openaiResponses");

        verify(chat("/openai/v1/responses", RESPONSES_BODY), 200);

        assertEquals(List.of("/openai/v1/responses"), originPaths());
        assertTrue(TestOriginPluginProvider.REQUESTS.isEmpty());
    }

    // its PUT is deployment-interfaces-config "Interceptor with an inline translator plugin" too
    @Test
    void testTranslatedAnthropicEntryWithPluginIsSkipped() {
        plugin("p1");
        verify(adminPut("/v1/interceptors/platform/pi", """
                {"interfaces": {"anthropicMessages": {"mode": "translator",
                  "translator": {"out": "openaiChatCompletions", "baseUrl": "dial-plugin://p1"}}}}
                """), 200);
        model("m", "[\"pi\"]", "anthropicMessages");

        verify(chat("/anthropic/v1/messages", messagesBody("m")), 200);

        assertEquals(List.of("/anthropic/v1/messages"), originPaths());
        assertTrue(TestOriginPluginProvider.REQUESTS.isEmpty());
    }

    // deployment-origin "Interceptor plugin's call on deployments-POST"

    @Test
    void testLastInterceptorGoesOn() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", NEXT_HOP);

        verify(response, 200);
        assertTrue(response.body().contains("from-origin"), response.body());
        RecordedRequest origin = onlyOriginRequest();
        assertEquals("/openai/deployments/m/chat/completions", origin.getPath());
        assertTrue(origin.getBody().readUtf8().contains("\"messages\""));
        assertNotNull(origin.getHeader("api-key"));
        assertNotEquals("proxyKey1", origin.getHeader("api-key"));
    }

    @Test
    void testNextInterceptorEachOnce() {
        chatInterceptor("pi1", "p1");
        chatInterceptor("pi2", "p1");
        model("m", "[\"pi1\", \"pi2\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", NEXT_HOP, "X-Test-Call-Again", "true"), 200);

        assertEquals(List.of("/openai/deployments/pi1/chat/completions", "/openai/deployments/pi2/chat/completions"), pluginUris());
        assertEquals(1, originRequests.size());
        // design D4: pi2's pass, reached by pi1's call, has only the call's tree and serializes it for body
        Request second = TestOriginPluginProvider.REQUESTS.get(1);
        assertTrue(second.body().toString().contains("\"messages\""), second.body().toString());
        assertEquals(readTree(second.body().toString()), second.bodyTree());
    }

    @Test
    void testLastInterceptorCallsTheChainsDeploymentByName() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", "/openai/deployments/m/chat/completions");

        verify(response, 200);
        assertTrue(response.body().contains("from-origin"), response.body());
        assertEquals(1, originRequests.size());
    }

    @Test
    void testChainsDeploymentCalledByNameWhileInterceptorsRemain() {
        chatInterceptor("pi1", "p1");
        chatInterceptor("pi2", "p1");
        model("m", "[\"pi1\", \"pi2\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY,
                "X-Test-Call", "/openai/deployments/m/chat/completions", "X-Test-Call-Again", "true");

        assertEquals(400, response.status(), response.body());
        assertTrue(response.body().contains("Call depth limit reached: 32"), response.body());
        List<String> uris = pluginUris();
        assertEquals(32, uris.size(), uris::toString);
        assertTrue(uris.stream().allMatch("/openai/deployments/pi1/chat/completions"::equals), uris::toString);
        assertTrue(originRequests.isEmpty());
    }

    @Test
    void testInterceptorsPluginCallsAnotherDeployment() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");
        verify(adminPut("/v1/models/platform/guard", """
                {"type": "chat", "interfaces": {"openaiChatCompletions": {"base_url": "%s/guard"}}}
                """.formatted(ORIGIN)), 200);

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", "/openai/deployments/guard/chat/completions");

        verify(response, 200);
        assertTrue(response.body().contains("from-origin"), response.body());
        assertEquals(List.of("/guard/openai/deployments/guard/chat/completions"), originPaths());
    }

    @Test
    void testCallToDeploymentBehindTheSameInterceptor() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");
        verify(adminPut("/v1/models/platform/guard", """
                {"type": "chat", "interceptors": ["pi"], "interfaces": {"openaiChatCompletions": {"base_url": "%s/guard"}}}
                """.formatted(ORIGIN)), 200);

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY,
                "X-Test-Call", "/openai/deployments/guard/chat/completions", "X-Test-Call-Again", "true");

        // the second call names the chain's own deployment, guard, with no interceptor left after pi
        verify(response, 200);
        assertTrue(response.body().contains("from-origin"), response.body());
        assertEquals(List.of("/openai/deployments/pi/chat/completions", "/openai/deployments/pi/chat/completions"), pluginUris());
        assertEquals(List.of("/guard/openai/deployments/guard/chat/completions"), originPaths());
    }

    // deployment-origin "Chain continued from an interceptor plugin"

    @Test
    void testChatCompletionsAndResponsesCallsGoOnByPosition() {
        interceptor("pi", "p1", "openaiChatCompletions", "openaiResponses");
        model("m", "[\"pi\"]", "openaiChatCompletions", "openaiResponses");
        verify(adminPut("/v1/models/platform/other", """
                {"type": "chat", "interfaces": {"openaiChatCompletions": {"base_url": "%1$s/other"}, "openaiResponses": {"base_url": "%1$s/other"}}}
                """.formatted(ORIGIN)), 200);

        verify(chat("/openai/v1/chat/completions", chatBody("m"), "X-Test-Call", "/openai/v1/chat/completions", "X-Test-Call-Model", "other"), 200);
        verify(chat("/openai/v1/responses", RESPONSES_BODY, "X-Test-Call", "/openai/v1/responses", "X-Test-Call-Model", "other"), 200);

        List<String> paths = originPaths();
        assertEquals(2, paths.size(), paths::toString);
        assertTrue(paths.stream().noneMatch(path -> path.startsWith("/other")), paths::toString);
        assertTrue(paths.get(1).endsWith("/openai/v1/responses"), paths::toString);
    }

    @Test
    void testMessagesCallGoesOn() {
        interceptor("pi", "p1", "anthropicMessages");
        model("m", "[\"pi\"]", "anthropicMessages");

        Response response = chat("/anthropic/v1/messages", messagesBody("m"), "X-Test-Call", "/anthropic/v1/messages");

        verify(response, 200);
        assertTrue(response.body().contains("from-origin"), response.body());
        assertEquals(List.of("/anthropic/v1/messages"), originPaths());
    }

    @Test
    void testTokenCountingCallGoesOn() {
        interceptor("pi", "p1", "anthropicMessages");
        model("m", "[\"pi\"]", "anthropicMessages");

        Response response = chat(COUNT_TOKENS_PATH, messagesBody("m"), "X-Test-Call", COUNT_TOKENS_PATH);

        verify(response, 200);
        assertEquals(ORIGIN_COUNT, response.body());
        assertEquals(COUNT_TOKENS_PATH, onlyRequest().uri());
        assertEquals(List.of(COUNT_TOKENS_PATH), originPaths());
    }

    @Test
    @SneakyThrows
    void testItemOperationGoesOn() {
        interceptor("pi", "p1", "openaiResponses");
        model("m", "[\"pi\"]", "openaiResponses");
        String id = createdThroughThePlugin();

        Response response = send(HttpMethod.GET, "/openai/v1/responses/" + id, null, "",
                "X-Test-Call", "/openai/v1/responses/" + id, "X-Test-Call-Method", "GET");

        verify(response, 200);
        assertEquals(id, readTree(response.body()).path("id").asText(), response.body());
        RecordedRequest item = originRequests.get(originRequests.size() - 1);
        assertEquals("GET", item.getMethod());
        assertEquals("/openai/v1/responses/" + ORIGIN_RESPONSE_ID, item.getPath());
    }

    @Test
    void testHttpInterceptorBeforePluginInterceptor() {
        httpInterceptor("hi");
        chatInterceptor("pi", "p1");
        model("m", "[\"hi\", \"pi\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", NEXT_HOP), 200);

        // what each hop had seen of the others when it received the request
        assertEquals(List.of("hi after 0 plugin requests", "origin after 1 plugin requests"), hops);
        assertEquals(1, TestOriginPluginProvider.REQUESTS.size());
    }

    @Test
    void testPluginInterceptorBeforeAnHttpInterceptor() {
        httpInterceptor("hi");
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\", \"hi\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", NEXT_HOP), 200);

        assertEquals(List.of("hi after 1 plugin requests", "origin after 1 plugin requests"), hops);
        RecordedRequest hi = originRequests.get(0);
        assertNotNull(hi.getHeader("api-key"));
        assertNotEquals("proxyKey1", hi.getHeader("api-key"));
    }

    @Test
    @SneakyThrows
    void testLimitsAndRowsAsBehindAnHttpInterceptor() {
        chatInterceptor("pi", "p1");
        model(LIMITED_MODEL, "[\"pi\"]", "openaiChatCompletions");

        verify(chat("/openai/deployments/" + LIMITED_MODEL + "/chat/completions", CHAT_BODY, "X-Test-Call", NEXT_HOP), 200);

        Response limits = send(HttpMethod.GET, "/v1/deployments/" + LIMITED_MODEL + "/limits", null, null);
        verify(limits, 200);
        assertEquals(15, readTree(limits.body()).path("minuteTokenStats").path("used").asInt(), limits.body());
        List<AnalyticsLogContext> rows = awaitAnalyticsRows(1);
        Thread.sleep(300);
        assertEquals(1, analyticsRows.size(), () -> analyticsRows.stream().map(AnalyticsLogContext::getDeploymentName).toList().toString());
        assertEquals(LIMITED_MODEL, rows.get(0).getDeploymentName());
        assertEquals(List.of("pi", LIMITED_MODEL), rows.get(0).getExecutionPath());
    }

    // deployment-origin "Calls of an interceptor plugin"

    @Test
    void testBackgroundCreateThroughPluginInterceptor() {
        interceptor("pi", "p1", "openaiResponses");
        model("m", "[\"pi\"]", "openaiResponses");

        Response response = chat("/openai/v1/responses", "{\"model\":\"m\",\"input\":\"hi\",\"background\":true}", "X-Test-Call", "/openai/v1/responses");

        assertBadGateway(response, "Failed to receive response header from interceptor");
        assertTrue(originRequests.isEmpty());
    }

    @Test
    @SneakyThrows
    void testCallAfterTheInterceptorsPassEnded() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");
        verify(chat("/openai/deployments/m/chat/completions", CHAT_BODY), 200);

        TestOriginPluginProvider.Host kept = TestOriginPluginProvider.HOSTS.get(0);
        // the pass ends a moment after its answer: its calls get 401 from then on, 404 for a target that does not exist before
        awaitCondition(() -> callThrough(kept) == 401);
        assertTrue(originRequests.isEmpty());
    }

    @Test
    @SneakyThrows
    void testClientGoneWhileAnInterceptorsCallStreams() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");
        plugin("p2");
        verify(adminPut("/v1/applications/platform/app2", embeddedChat("p2")), 200);

        HttpResponse<InputStream> response = streamed("/openai/deployments/m/chat/completions",
                "X-Test-Call", "/openai/deployments/app2/chat/completions", "X-Test-Hold", "true");
        try (InputStream body = response.body()) {
            assertEquals(200, response.statusCode());
            assertTrue(body.read(new byte[16]) > 0);
        }

        // the relay of p1 and the answer of p2
        awaitCondition(() -> TestOriginPluginProvider.CANCELLED.get() == 2);
    }

    @Test
    void testUserInfoThroughAnInterceptorsHost() {
        chatInterceptor("pi", "p1");
        model("m", "[\"pi\"]", "openaiChatCompletions");

        Response response = chat("/openai/deployments/m/chat/completions", CHAT_BODY, "X-Test-Call", "/v1/user/info", "X-Test-Call-Method", "GET");

        Response overHttp = send(HttpMethod.GET, "/v1/user/info");
        verify(overHttp, 200);
        verify(response, 200, overHttp.body());
    }

    private static final int ORIGIN_PORT = 4880;
    private static final String ORIGIN = "http://localhost:" + ORIGIN_PORT;
    private static final String ORIGIN_RESPONSE_ID = "resp-origin-1";
    private static final String NEXT_HOP = "/openai/deployments/interceptor/chat/completions";
    private static final String COUNT_TOKENS_PATH = "/anthropic/v1/messages/count_tokens";
    // differs from test-origin's own count, so a client can tell the origin's
    private static final String ORIGIN_COUNT = "{\"input_tokens\":12}";
    // the shared test config gives role default token limits on this model
    private static final String LIMITED_MODEL = "chat-gpt-35-turbo";
    private static final String[] JSON = {"content-type", "application/json"};
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String STREAM_BODY = "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String RESPONSES_BODY = "{\"model\":\"m\",\"input\":\"hi\"}";
    private static final String CHAT_ANSWER = """
            {"id":"chatcmpl-1","object":"chat.completion","created":0,"model":"m",
             "choices":[{"index":0,"message":{"role":"assistant","content":"from-origin"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""";
    private static final String RESPONSE_ANSWER = """
            {"id":"%s","object":"response","status":"completed",
             "output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"from-origin"}]}],
             "usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15}}""".formatted(ORIGIN_RESPONSE_ID);
    private static final String MESSAGE_ANSWER = """
            {"id":"msg_1","type":"message","role":"assistant","model":"m","content":[{"type":"text","text":"from-origin"}],
             "stop_reason":"end_turn","usage":{"input_tokens":10,"output_tokens":5}}""";
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    // every request the HTTP origin received, an HTTP interceptor's included, oldest first
    private final List<RecordedRequest> originRequests = new CopyOnWriteArrayList<>();
    // the HTTP hops of a mixed chain as they were reached
    private final List<String> hops = new CopyOnWriteArrayList<>();
    private TestWebServer origin;

    @BeforeEach
    void startOrigin() {
        TestOriginPluginProvider.reset();
        origin = new TestWebServer(ORIGIN_PORT, this::answerAsOrigin);
    }

    @AfterEach
    void stopOrigin() {
        origin.close();
    }

    /**
     * The HTTP origin of every model here, by the path it is sent: a chat completion, an embedding list, a response and
     * a stored response by id, an Anthropic message and its token count.
     */
    private MockResponse answerAsOrigin(RecordedRequest request) {
        originRequests.add(request);
        hops.add("origin after " + TestOriginPluginProvider.REQUESTS.size() + " plugin requests");
        String path = request.getPath().split("\\?", 2)[0];
        String body;
        if (path.endsWith("/chat/completions")) {
            body = CHAT_ANSWER;
        } else if (path.endsWith("/embeddings")) {
            body = "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[0.1]}],\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}";
        } else if (path.endsWith("/openai/v1/responses")) {
            body = RESPONSE_ANSWER;
        } else if (path.contains("/openai/v1/responses/")) {
            body = "{\"id\":\"%s\",\"object\":\"response\",\"status\":\"completed\"}".formatted(path.substring(path.lastIndexOf('/') + 1));
        } else if (path.endsWith("/anthropic/v1/messages/count_tokens")) {
            body = ORIGIN_COUNT;
        } else if (path.endsWith("/anthropic/v1/messages")) {
            body = MESSAGE_ANSWER;
        } else {
            return TestWebServer.createResponse(404, "the origin serves no " + path);
        }
        return TestWebServer.createResponse(200, body, "content-type", "application/json");
    }

    /**
     * Interceptor {@code name} at {@code /<name>} on the origin's port, which calls Core back on
     * {@link #NEXT_HOP} with the key and the {@code X-Test-*} headers it received and relays the answer.
     */
    private void httpInterceptor(String name) {
        verify(adminPut("/v1/interceptors/platform/" + name, "{\"endpoint\": \"" + ORIGIN + "/" + name + "\"}"), 200);
        origin.map(HttpMethod.POST, "/" + name, request -> {
            originRequests.add(request);
            hops.add(name + " after " + TestOriginPluginProvider.REQUESTS.size() + " plugin requests");
            List<String> headers = new ArrayList<>(List.of("api-key", request.getHeader("api-key"), "content-type", "application/json"));
            request.getHeaders().forEach(header -> {
                if (header.getFirst().regionMatches(true, 0, "X-Test-", 0, "X-Test-".length())) {
                    headers.add(header.getFirst());
                    headers.add(header.getSecond());
                }
            });
            Response next = send(HttpMethod.POST, NEXT_HOP, null, request.getBody().readUtf8(), headers.toArray(String[]::new));
            return TestWebServer.createResponse(next.status(), next.body(), "content-type", "application/json");
        });
    }

    /**
     * A response created on {@code m} through {@code pi}, its plugin calling on: the dial id the client got.
     */
    @SneakyThrows
    private String createdThroughThePlugin() {
        Response created = chat("/openai/v1/responses", RESPONSES_BODY, "X-Test-Call", "/openai/v1/responses");
        verify(created, 200);
        String id = readTree(created.body()).path("id").asText();
        assertFalse(id.isEmpty() || id.equals(ORIGIN_RESPONSE_ID), created.body());
        return id;
    }

    /**
     * Plugin {@code plugin} of id {@code test-origin}, and interceptor {@code name} served by it on chat completions.
     */
    private void chatInterceptor(String name, String plugin) {
        interceptor(name, plugin, "openaiChatCompletions");
    }

    /**
     * Plugin {@code plugin} of id {@code test-origin}, and interceptor {@code name} served by it on {@code types}.
     */
    private void interceptor(String name, String plugin, String... types) {
        plugin(plugin);
        List<String> entries = new ArrayList<>();
        for (String type : types) {
            entries.add("\"" + type + "\": {\"base_url\": \"dial-plugin://" + plugin + "\"}");
        }
        verify(adminPut("/v1/interceptors/platform/" + name, "{\"interfaces\": {" + String.join(", ", entries) + "}}"), 200);
    }

    /**
     * Platform model {@code name} with {@code interceptors}, served on {@code types} by the HTTP origin.
     */
    private void model(String name, String interceptors, String... types) {
        List<String> entries = new ArrayList<>();
        for (String type : types) {
            entries.add("\"" + type + "\": {\"base_url\": \"" + ORIGIN + "\"}");
        }
        verify(adminPut("/v1/models/platform/" + name, "{\"type\": \"chat\", \"interceptors\": " + interceptors
                + ", \"interfaces\": {" + String.join(", ", entries) + "}}"), 200);
    }

    private void plugin(String name) {
        verify(adminPut("/v1/plugins/platform/" + name, "{\"pluginId\": \"" + TestOriginPluginProvider.ID + "\", \"settings\": {}}"), 200);
    }

    private static String embeddedChat(String plugin) {
        return "{\"interfaces\": {\"openaiChatCompletions\": {\"base_url\": \"dial-plugin://" + plugin + "\"}}}";
    }

    private static String chatBody(String model) {
        return "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    }

    private static String messagesBody(String model) {
        return "{\"model\":\"" + model + "\",\"max_tokens\":16,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    }

    private static Request onlyRequest() {
        assertEquals(1, TestOriginPluginProvider.REQUESTS.size(), () -> TestOriginPluginProvider.REQUESTS.toString());
        return TestOriginPluginProvider.REQUESTS.get(0);
    }

    private static Request lastRequest() {
        List<Request> requests = TestOriginPluginProvider.REQUESTS;
        return requests.get(requests.size() - 1);
    }

    private static List<String> pluginUris() {
        return TestOriginPluginProvider.REQUESTS.stream().map(Request::uri).toList();
    }

    private RecordedRequest onlyOriginRequest() {
        assertEquals(1, originRequests.size(), this::originPathsText);
        return originRequests.get(0);
    }

    private List<String> originPaths() {
        return originRequests.stream().map(RecordedRequest::getPath).toList();
    }

    private String originPathsText() {
        return originPaths().toString();
    }

    /**
     * The per-request key is deleted a moment after the pass's answer: from then on Core answers it {@code 401}.
     */
    private void assertKeyDeleted(String key) {
        assertNotNull(key);
        awaitCondition(() -> send(HttpMethod.GET, "/v1/user/info", null, "", "api-key", key).status() == 401);
        verify(send(HttpMethod.GET, "/v1/user/info", null, "", "api-key", key), 401, "Unknown api key");
    }

    // Core writes a row after it has answered: none has come by now
    @SneakyThrows
    private void assertNoRows() {
        Thread.sleep(300);
        assertTrue(analyticsRows.isEmpty(), () -> analyticsRows.stream().map(AnalyticsLogContext::getDeploymentName).toList().toString());
    }

    @SneakyThrows
    private static void assertBadGateway(Response response, String message) {
        assertEquals(502, response.status(), response.body());
        assertEquals(message, readTree(response.body()).path("error").path("message").asText(), response.body());
    }

    @SneakyThrows
    private static JsonNode readTree(String json) {
        return ProxyUtil.MAPPER.readTree(json);
    }

    /**
     * A streamed chat completion to {@code path}, its body read as it arrives. Closing the body closes the connection.
     */
    @SneakyThrows
    private HttpResponse<InputStream> streamed(String path, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + serverPort + path))
                .version(HttpClient.Version.HTTP_1_1)
                .header("api-key", "proxyKey1")
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(STREAM_BODY));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private Response chat(String path, String body, String... headers) {
        String[] all = new String[headers.length + 2];
        all[0] = "content-type";
        all[1] = "application/json";
        System.arraycopy(headers, 0, all, 2, headers.length);
        return send(HttpMethod.POST, path, null, body, all);
    }

    private Response adminPut(String path, String body) {
        return send(HttpMethod.PUT, path, null, body, "authorization", "admin");
    }
}
