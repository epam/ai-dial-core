package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.EncryptedContentAffinityUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertLinesMatch;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @ParameterizedTest
    @CsvSource({
            "GET, false", "CANCEL, false", "DELETE, false",
            "GET, true", "CANCEL, true", "DELETE, true"
    })
    public void testMetadataAccessCheckedBeforeInterceptors(String operation, boolean interceptorKey) throws IOException {
        configureResponseInterceptors();
        String responseId = ResponseIdUtil.wrapResponseId("metadata-upstream", "resp_forbidden", "metadata-intercepted");
        ResponseMetadata metadata = new ResponseMetadata("metadata-intercepted", "Users/other-user/", null);
        writeResponseMetadata(responseId, metadata);
        String header = interceptorKey ? "api-key" : "authorization";
        String credentials = interceptorKey ? createResponseInterceptorKey().getPerRequestKey() : "user";
        AtomicInteger requests = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            requests.incrementAndGet();
            return TestWebServer.createResponse(500, "Unexpected interceptor or origin request");
        })) {
            verify(sendResponseOperation(operation, responseId, header, credentials), 403, "Access denied");
            assertEquals(0, requests.get(), "Access must be checked before the first or next interceptor and the origin");
        }
        assertEquals(ProxyUtil.MAPPER.readTree(ProxyUtil.convertToString(metadata)),
                ProxyUtil.MAPPER.readTree(dial.getProxy().getResourceService()
                        .getResource(ResponseIdUtil.getResponseMetadataDescriptor(responseId))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "CANCEL", "DELETE"})
    public void testMissingMetadataWithInterceptorKey(String operation) {
        configureResponseInterceptors();
        ApiKeyData interceptorKey = createResponseInterceptorKey();
        assertTrue(interceptorKey.isInterceptor());
        String responseId = ResponseIdUtil.wrapResponseId("metadata-upstream", "resp_missing", "metadata-intercepted");
        ResourceService resourceService = dial.getProxy().getResourceService();
        assertNull(resourceService.getResource(ResponseIdUtil.getResponseMetadataDescriptor(responseId)));
        AtomicInteger requests = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            requests.incrementAndGet();
            return TestWebServer.createResponse(500, "Unexpected next interceptor or origin request");
        })) {
            verifyJson(sendResponseOperation(operation, responseId, "api-key", interceptorKey.getPerRequestKey()),
                    404, missingResponseBody(responseId));
            assertEquals(0, requests.get(), "A missing response must not reach the next interceptor or the origin");
        }
    }

    @ParameterizedTest
    @CsvSource({"authorization, user, Users/user/, false", "api-key, proxyKey1, Keys/EPM-RTC-GPT/, true"})
    public void testStoredResponseMetadata(String header, String credentials, String initiatorBucket, boolean explicitStore) throws IOException {
        ResourceService resourceService = dial.getProxy().getResourceService();
        AtomicInteger requests = new AtomicInteger();
        String originBody = "{\"id\":\"resp_metadata\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                requests.incrementAndGet();
                assertEquals("modelKey", request.getHeader("X-UPSTREAM-KEY"));
                return TestWebServer.createResponse(200, originBody, "Content-Type", "application/json");
            });
            server.map(HttpMethod.GET, "/openai/v1/responses/resp_metadata", request -> {
                requests.incrementAndGet();
                assertEquals("modelKey", request.getHeader("X-UPSTREAM-KEY"));
                return TestWebServer.createResponse(200, originBody, "Content-Type", "application/json");
            });
            String body = "{\"model\":\"gpt-3-turbo\",\"input\":\"hi\",\"stream\":false"
                    + (explicitStore ? ",\"store\":true" : "") + "}";
            Response created = send(HttpMethod.POST, "/openai/v1/responses", null, body,
                    header, credentials, "Content-Type", "application/json");
            verify(created, 200);
            String responseId = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();
            assertEquals(ResponseIdUtil.wrapResponseId("responses-upstream", "resp_metadata", "gpt-3-turbo"), responseId);
            ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
            assertEquals("response_metadata", descriptor.getBucketName());
            assertEquals(responseId, descriptor.getParent().getName());
            assertEquals("metadata.json", descriptor.getName());
            JsonNode stored = ProxyUtil.MAPPER.readTree(resourceService.getResource(descriptor));
            assertEquals(ProxyUtil.MAPPER.readTree("""
                    {"deploymentName":"gpt-3-turbo","initiatorBucket":"%s"}
                    """.formatted(initiatorBucket)), stored);
            Response retrieved = send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null, header, credentials);
            verifyJson(retrieved, 200, originBody.replace("resp_metadata", responseId));
            assertEquals(2, requests.get());
        }
    }

    @Test
    public void testStoredResponseReadBackCarriesRouterName() throws IOException {
        String responseId = ResponseIdUtil.wrapResponseId("up-b", "resp_router", "responses-cache");
        writeResponseMetadata(responseId, new ResponseMetadata("responses-cache", "Users/user/", "router-answer"));
        String originBody = "{\"id\":\"resp_router\",\"model\":\"origin-model\",\"status\":\"completed\",\"output\":[]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.GET, "/openai/v1/responses/resp_router", request -> {
                assertEquals("keyB", request.getHeader("X-UPSTREAM-KEY"));
                assertEquals("responses-cache", request.getHeader("X-DIAL-DEPLOYMENT-ID"));
                return TestWebServer.createResponse(200, originBody, "Content-Type", "application/json");
            });
            verifyJson(send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null, "authorization", "user"),
                    200, originBody.replace("resp_router", responseId).replace("origin-model", "router-answer"));
            verify(send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null, "authorization", "admin"), 403, "Access denied");
        }
    }

    @Test
    public void testDeleteRemovesMetadata() {
        String responseId = ResponseIdUtil.wrapResponseId("responses-upstream", "resp_delete", "gpt-3-turbo");
        writeResponseMetadata(responseId, new ResponseMetadata("gpt-3-turbo", "Users/user/", null));
        ResourceService resourceService = dial.getProxy().getResourceService();
        AtomicInteger requests = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            requests.incrementAndGet();
            assertEquals("DELETE", request.getMethod());
            assertEquals("/openai/v1/responses/resp_delete", request.getPath());
            assertEquals("modelKey", request.getHeader("X-UPSTREAM-KEY"));
            return TestWebServer.createResponse(200, "{\"id\":\"resp_delete\",\"deleted\":true}", "Content-Type", "application/json");
        })) {
            Response deleted = send(HttpMethod.DELETE, "/openai/v1/responses/" + responseId, null, null, "authorization", "user");
            verifyJson(deleted, 200, "{\"id\":\"" + responseId + "\",\"deleted\":true}");
            assertNull(resourceService.getResource(ResponseIdUtil.getResponseMetadataDescriptor(responseId)));
            verifyJson(send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null, "authorization", "user"),
                    404, missingResponseBody(responseId));
            assertEquals(1, requests.get(), "A deleted response must not reach the origin again");
        }
    }

    @Test
    public void testBackgroundJobCompletesFromItsOwnRecord() throws IOException, InterruptedException {
        ResourceService resourceService = dial.getProxy().getResourceService();
        AtomicReference<String> jobKey = new AtomicReference<>();
        AtomicInteger gets = new AtomicInteger();
        String terminalBody = "{\"id\":\"resp_background\",\"object\":\"response\",\"status\":\"completed\",\"output\":[],"
                + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5,\"total_tokens\":15}}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/v1/responses", request -> {
                jobKey.set(request.getHeader("api-key"));
                return TestWebServer.createResponse(200, "{\"id\":\"resp_background\",\"status\":\"queued\",\"output\":[]}",
                        "Content-Type", "application/json");
            });
            server.map(HttpMethod.GET, "/openai/v1/responses/resp_background", request -> {
                gets.incrementAndGet();
                assertEquals("modelKey", request.getHeader("X-UPSTREAM-KEY"));
                return TestWebServer.createResponse(200, terminalBody, "Content-Type", "application/json");
            });
            Response created = send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"gpt-3-turbo\",\"background\":true,\"store\":true,\"input\":\"hi\"}", "Content-Type", "application/json");
            verify(created, 200);
            String responseId = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();
            ResourceDescriptor metadataDescriptor = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
            String metadataBody = resourceService.getResource(metadataDescriptor);
            assertNotNull(metadataBody);
            assertTrue(dial.getProxy().getBackgroundJobService().isJobActive(responseId));
            assertNotNull(jobKey.get());
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(jobKey.get()));

            Response completed = send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null);
            verifyJson(completed, 200, terminalBody.replace("resp_background", responseId));
            awaitCondition(() -> !dial.getProxy().getBackgroundJobService().isJobActive(responseId));
            awaitAnalyticsRows(1);
            awaitCondition(() -> apiKeyStore.getPerRequestKeyDataOnMaster(jobKey.get()) == null);
            verifyJson(send(HttpMethod.GET, "/openai/v1/responses/" + responseId, null, null),
                    200, terminalBody.replace("resp_background", responseId));
            // Allow a duplicate completion, if present, to finish its asynchronous accounting.
            Thread.sleep(1000);
            Response limits = send(HttpMethod.GET, "/v1/deployments/gpt-3-turbo/limits", null, null);
            verify(limits, 200);
            LimitStats stats = ProxyUtil.convertToObject(limits.body(), LimitStats.class);
            assertEquals(15, stats.getMinuteTokenStats().getUsed());
            assertEquals(15, stats.getDayTokenStats().getUsed());
            assertEquals(15, stats.getWeekTokenStats().getUsed());
            assertEquals(15, stats.getMonthTokenStats().getUsed());
            assertEquals(1, analyticsRows.size(), "Terminal GETs must account for a background job once");
            assertEquals(2, gets.get());
            assertFalse(dial.getProxy().getBackgroundJobService().isJobActive(responseId));
            assertEquals(metadataBody, resourceService.getResource(metadataDescriptor));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testStreamingRequestWithoutSseWritesNoMetadata(boolean background) {
        String originBody = "{\"id\":\"resp_up\"}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/v1/responses", 200, originBody, "Content-Type", "application/json");
            Response response = send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"gpt-3-turbo\",\"stream\":true,\"store\":true,\"background\":" + background + ",\"input\":\"hi\"}",
                    "Content-Type", "application/json");
            verify(response, 200, originBody);
            for (ResourceTypes type : List.of(ResourceTypes.RESPONSE_METADATA, ResourceTypes.BACKGROUND_JOB)) {
                String namespace = switch (type) {
                    case RESPONSE_METADATA -> "response_metadata";
                    case BACKGROUND_JOB -> "background_jobs";
                    default -> throw new AssertionError("Unexpected resource type " + type);
                };
                ResourceDescriptor folder = ResourceDescriptorFactory.fromDecoded(type, namespace, namespace + "/", null);
                assertTrue(dial.getProxy().getResourceService().listResources(folder, ignored -> { }).isEmpty(), namespace);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "CANCEL", "DELETE"})
    public void testUnknownResponseId(String operation) {
        String responseId = ResponseIdUtil.wrapResponseId("responses-upstream", "resp_unknown", "gpt-3-turbo");
        AtomicInteger requests = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            requests.incrementAndGet();
            return TestWebServer.createResponse(500, "Unexpected origin request");
        })) {
            verifyJson(sendResponseOperation(operation, responseId, "authorization", "user"), 404, missingResponseBody(responseId));
            assertEquals(0, requests.get());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "GET, resp_123", "CANCEL, resp_123", "DELETE, resp_123",
            "GET, dial_gpt-3-turbo_0123", "CANCEL, dial_gpt-3-turbo_0123", "DELETE, dial_gpt-3-turbo_0123",
            "GET, dialenc_invalid", "GET, dial_x_y"
    })
    public void testIdThatIsNotAResponseIdOfCore(String operation, String responseId) {
        configureResponseInterceptors();
        AtomicInteger requests = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848, request -> {
            requests.incrementAndGet();
            return TestWebServer.createResponse(500, "Unexpected interceptor or origin request");
        })) {
            verifyJson(sendResponseOperation(operation, responseId, "authorization", "user"), 404, missingResponseBody(responseId));
            assertEquals(0, requests.get(), "An id from before the upgrade must reach no interceptor and no origin");
        }
    }

    // responses-api "Create through interceptors": the id an interceptor hands out gets a record of its own
    @Test
    public void testInterceptorIdIsStoredAndCheckedBeforeTheInterceptor() throws IOException {
        configureResponseInterceptors();
        String answer = "{\"id\":\"icpt_resp_1\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}";
        AtomicInteger reads = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/metadata-first/openai/v1/responses", 200, answer, "Content-Type", "application/json");
            server.map(HttpMethod.GET, "/metadata-first/openai/v1/responses/icpt_resp_1", request -> {
                reads.incrementAndGet();
                return TestWebServer.createResponse(200, answer, "Content-Type", "application/json");
            });

            Response created = send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"metadata-intercepted\",\"input\":\"hi\"}", "authorization", "user", "Content-Type", "application/json");
            verifyJson(created, 200, answer);
            assertEquals(new ResponseMetadata("metadata-intercepted", "Users/user/", null), readResponseMetadata("icpt_resp_1"));

            verify(send(HttpMethod.GET, "/openai/v1/responses/icpt_resp_1", null, null, "authorization", "admin"), 403, "Access denied");
            assertEquals(0, reads.get(), "Access must be checked before the interceptor");
            verifyJson(send(HttpMethod.GET, "/openai/v1/responses/icpt_resp_1", null, null, "authorization", "user"), 200, answer);
            assertEquals(1, reads.get());
        }
    }

    @Test
    public void testInterceptorIdIsStoredFromTheFirstStreamEvent() throws IOException {
        configureResponseInterceptors();
        String events = """
                event: response.created
                data: {"type":"response.created","response":{"id":"icpt_stream_1","status":"in_progress"}}

                event: response.completed
                data: {"type":"response.completed","response":{"id":"icpt_stream_1","status":"completed"}}

                """;
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/metadata-first/openai/v1/responses", 200, events, "Content-Type", "text/event-stream");

            Response created = send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"metadata-intercepted\",\"input\":\"hi\",\"stream\":true}",
                    "authorization", "user", "Content-Type", "application/json");
            verify(created, 200);
            assertTrue(created.body().contains("icpt_stream_1"));
            assertEquals(new ResponseMetadata("metadata-intercepted", "Users/user/", null), readResponseMetadata("icpt_stream_1"));
        }
    }

    @Test
    public void testInterceptorRelayingAnIdOfTheSameOwnerKeepsItsRecord() throws IOException {
        configureResponseInterceptors();
        ResponseMetadata metadata = new ResponseMetadata("metadata-intercepted", "Users/user/", "inner-router");
        writeResponseMetadata("icpt_relayed", metadata);
        String answer = "{\"id\":\"icpt_relayed\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/metadata-first/openai/v1/responses", 200, answer, "Content-Type", "application/json");

            verifyJson(send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"metadata-intercepted\",\"input\":\"hi\"}", "authorization", "user", "Content-Type", "application/json"),
                    200, answer);
        }
        assertEquals(metadata, readResponseMetadata("icpt_relayed"));
    }

    @Test
    public void testInterceptorIdOfAnotherOwnerFailsTheCreate() {
        configureResponseInterceptors();
        ResponseMetadata metadata = new ResponseMetadata("metadata-intercepted", "Users/other-user/", null);
        writeResponseMetadata("icpt_taken", metadata);
        String answer = "{\"id\":\"icpt_taken\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/metadata-first/openai/v1/responses", 200, answer, "Content-Type", "application/json");

            // the connection is dropped before the answer ends, so the client never reads it whole
            assertThrows(Exception.class, () -> send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"metadata-intercepted\",\"input\":\"hi\"}", "authorization", "user", "Content-Type", "application/json"));
        }
        assertEquals(metadata, readResponseMetadata("icpt_taken"));
    }

    @Test
    public void testInterceptorStoreFalseWritesNoRecord() {
        configureResponseInterceptors();
        String answer = "{\"id\":\"icpt_unstored\",\"object\":\"response\",\"status\":\"completed\",\"output\":[]}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/metadata-first/openai/v1/responses", 200, answer, "Content-Type", "application/json");

            verifyJson(send(HttpMethod.POST, "/openai/v1/responses", null,
                    "{\"model\":\"metadata-intercepted\",\"input\":\"hi\",\"store\":false}",
                    "authorization", "user", "Content-Type", "application/json"), 200, answer);
        }
        assertNull(readResponseMetadata("icpt_unstored"));
    }

    @Test
    public void testDeleteThroughInterceptorRemovesTheRecordOfTheClientId() {
        configureResponseInterceptors();
        writeResponseMetadata("icpt_delete", new ResponseMetadata("metadata-intercepted", "Users/user/", null));
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.DELETE, "/metadata-first/openai/v1/responses/icpt_delete", 200,
                    "{\"id\":\"icpt_delete\",\"object\":\"response\",\"deleted\":true}", "Content-Type", "application/json");

            verify(sendResponseOperation("DELETE", "icpt_delete", "authorization", "user"), 200);
        }
        assertNull(readResponseMetadata("icpt_delete"));
    }

    private void configureResponseInterceptors() {
        for (String interceptor : List.of("metadata-first", "metadata-next")) {
            verify(send(HttpMethod.PUT, "/v1/interceptors/platform/" + interceptor, null, """
                    {"endpoint":"http://localhost:4848/%s/chat/completions",
                     "interfaces":{"openaiResponses":{"base_url":"http://localhost:4848/%s"}}}
                    """.formatted(interceptor, interceptor), "authorization", "admin"), 200);
        }
        verify(send(HttpMethod.PUT, "/v1/models/platform/metadata-intercepted", null, """
                {"type":"chat","responsesEndpoint":"http://localhost:4848/origin/openai/v1/responses",
                 "interceptors":["metadata-first","metadata-next"],
                 "upstreams":[{"id":"metadata-upstream","endpoint":"http://origin","key":"origin-key"}]}
                """, "authorization", "admin"), 200);
        assertEquals(List.of("metadata-first", "metadata-next"),
                dial.getProxy().getConfigStore().get().getModels().get("metadata-intercepted").getInterceptors());
    }

    private ApiKeyData createResponseInterceptorKey() {
        ApiKeyData key = new ApiKeyData();
        key.setExtractedClaims(createClaims("user"));
        key.setSourceDeployment("metadata-first");
        key.setInitialDeployment("metadata-intercepted");
        key.setInterceptors(List.of("metadata-first", "metadata-next"));
        key.setInterceptorIndex(0);
        key.setExecutionPath(List.of("metadata-intercepted", "metadata-first"));
        key.setTraceId("0123456789abcdef0123456789abcdef");
        key.setSpanId("0123456789abcdef");
        apiKeyStore.assignPerRequestApiKey(key);
        assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key.getPerRequestKey()).isInterceptor());
        return key;
    }

    private ResponseMetadata readResponseMetadata(String responseId) {
        return dial.getProxy().getResponseMetadataService().getMetadata(responseId);
    }

    private void writeResponseMetadata(String responseId, ResponseMetadata metadata) {
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
        dial.getProxy().getResourceService().putResource(descriptor, ProxyUtil.convertToString(metadata), EtagHeader.NEW_ONLY);
    }

    private Response sendResponseOperation(String operation, String responseId, String header, String credentials) {
        HttpMethod method = switch (operation) {
            case "GET" -> HttpMethod.GET;
            case "CANCEL" -> HttpMethod.POST;
            case "DELETE" -> HttpMethod.DELETE;
            default -> throw new AssertionError("Unexpected response operation " + operation);
        };
        String path = "/openai/v1/responses/" + responseId + ("CANCEL".equals(operation) ? "/cancel" : "");
        return send(method, path, null, null, header, credentials);
    }

    private static String missingResponseBody(String responseId) {
        return """
                {"error":{"message":"Response with id '%s' not found.","display_message":"Response with id '%s' not found.",
                 "type":"invalid_request_error"}}
                """.formatted(responseId, responseId);
    }

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("backgroundJob", new JsonObject().put("initialPollIntervalMs", 60000));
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
