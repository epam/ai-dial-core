package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.BackgroundJobRecord;
import com.epam.aidial.core.server.data.ResponseMetadata;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResponseIdUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.Future;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ResponsesInterceptorsApiTest extends ResourceBaseTest {
    private static final String PATH = "/openai/v1/responses";
    private static final String ANSWER = "{\"id\":\"original\",\"status\":\"completed\",\"output\":[]}";

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("backgroundJob", new JsonObject()
                .put("initialPollIntervalMs", 1000).put("schedulerTickIntervalMs", 20));
    }

    private void mapInterceptors(TestWebServer server, List<String> returnedIds, boolean stream) {
        for (String name : List.of("i1", "i2")) {
            server.map(HttpMethod.POST, "/" + name + PATH, request -> {
                Response next = send(HttpMethod.POST, PATH, null, request.getBody().readUtf8(),
                        "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                returnedIds.add(next.body());
                return TestWebServer.createResponse(next.status(), next.body(), "Content-Type",
                        stream ? "text/event-stream" : "application/json");
            });
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void storedModelResponseKeepsOneEncodedIdThroughTwoInterceptors() throws IOException {
        List<String> returned = new CopyOnWriteArrayList<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, returned, false);
            server.map(HttpMethod.POST, "/origin" + PATH, 200, ANSWER, "Content-Type", "application/json");
            Response created = send(HttpMethod.POST, PATH, null, "{\"model\":\"model\",\"store\":true}",
                    "Content-Type", "application/json");
            verify(created, 200);
            String id = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();
            assertEquals(ResponseIdUtil.createResponseId("model", "original", "upstream"), id);
            assertEquals(2, returned.size());
            for (String body : returned) {
                assertEquals(id, ProxyUtil.MAPPER.readTree(body).path("id").asText());
            }
            ResponseMetadata metadata = dial.getProxy().getResponseMetadataService().getMetadata(id);
            assertNotNull(metadata);
            assertEquals("model", metadata.getDeploymentName());
            AtomicInteger itemInterceptors = new AtomicInteger();
            for (String name : List.of("i1", "i2")) {
                server.map(HttpMethod.GET, "/" + name + PATH + "/" + id, request -> {
                    itemInterceptors.incrementAndGet();
                    Response next = send(HttpMethod.GET, PATH + "/" + id, null, "", "api-key", request.getHeader("api-key"));
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.GET, "/origin" + PATH + "/original", 200, ANSWER, "Content-Type", "application/json");
            Response forbidden = send(HttpMethod.GET, PATH + "/" + id, null, "", "api-key", "otherKey");
            verify(forbidden, 403);
            assertEquals(0, itemInterceptors.get());
            Response fetched = send(HttpMethod.GET, PATH + "/" + id, null, "");
            verify(fetched, 200);
            assertEquals(2, itemInterceptors.get());
            assertEquals(id, ProxyUtil.MAPPER.readTree(fetched.body()).path("id").asText());

            for (String name : List.of("i1", "i2")) {
                server.map(HttpMethod.POST, "/" + name + PATH + "/" + id + "/cancel", request -> {
                    Response next = send(HttpMethod.POST, PATH + "/" + id + "/cancel", null, request.getBody().readUtf8(),
                            "api-key", request.getHeader("api-key"), "Content-Type", request.getHeader("Content-Type"));
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
                server.map(HttpMethod.DELETE, "/" + name + PATH + "/" + id, request -> {
                    Response next = send(HttpMethod.DELETE, PATH + "/" + id, null, "", "api-key", request.getHeader("api-key"));
                    // Inner hops must not delete metadata that the outer layer still owns.
                    assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.POST, "/origin" + PATH + "/original/cancel", request -> {
                assertEquals("", request.getBody().readUtf8());
                return TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, PATH + "/" + id + "/cancel", null, ""), 200);
            server.map(HttpMethod.DELETE, "/origin" + PATH + "/original", 200, "{}", "Content-Type", "application/json");
            verify(send(HttpMethod.DELETE, PATH + "/" + id, null, ""), 200);
            assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void statelessResponseEncodesOriginalIdWithoutSavingMetadata() throws IOException {
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, new CopyOnWriteArrayList<>(), false);
            server.map(HttpMethod.POST, "/origin" + PATH, 200, ANSWER, "Content-Type", "application/json");
            Response created = send(HttpMethod.POST, PATH, null, "{\"model\":\"model\",\"store\":false}",
                    "Content-Type", "application/json");
            verify(created, 200);
            String id = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();
            assertEquals(ResponseIdUtil.createResponseId("model", "original", "upstream"), id);
            assertNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void streamingApplicationResponseOmitsUpstreamAndSavesMetadataOnce() throws IOException {
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, new CopyOnWriteArrayList<>(), true);
            String sse = "event: response.created\ndata: {\"response\":" + ANSWER + "}\n\n"
                    + "event: response.completed\ndata: {\"response\":" + ANSWER + "}\n\n";
            server.map(HttpMethod.POST, "/origin" + PATH, 200, sse, "Content-Type", "text/event-stream");
            Response created = send(HttpMethod.POST, PATH, null, "{\"model\":\"app\",\"store\":true,\"stream\":true}",
                    "Content-Type", "application/json");
            verify(created, 200);
            String id = ResponseIdUtil.createResponseId("app", "original");
            for (String line : created.body().lines().filter(value -> value.startsWith("data: ")).toList()) {
                JsonNode event = ProxyUtil.MAPPER.readTree(line.substring(6));
                assertEquals(id, event.path("response").path("id").asText());
            }
            assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
            assertNull(ResponseIdUtil.decodeResponseId(id).upstreamId());
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void backgroundJobPollsThroughTheEntireChainAndReleasesItsKeys() throws IOException {
        String id = ResponseIdUtil.createResponseId("model", "original", "upstream");
        AtomicInteger itemHops = new AtomicInteger();
        AtomicReference<String> servingKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, new CopyOnWriteArrayList<>(), false);
            for (String name : List.of("i1", "i2")) {
                server.map(HttpMethod.GET, "/" + name + PATH + "/" + id, request -> {
                    itemHops.incrementAndGet();
                    Response next = send(HttpMethod.GET, PATH + "/" + id, null, "", "api-key", request.getHeader("api-key"));
                    return TestWebServer.createResponse(next.status(), next.body(), "Content-Type", "application/json");
                });
            }
            server.map(HttpMethod.GET, "/origin" + PATH + "/original", 200, ANSWER, "Content-Type", "application/json");
            server.map(HttpMethod.POST, "/origin" + PATH, request -> {
                servingKey.set(request.getHeader("api-key"));
                return TestWebServer.createResponse(200, ANSWER.replace("completed", "queued"), "Content-Type", "application/json");
            });
            Response created = send(HttpMethod.POST, PATH, null, "{\"model\":\"model\",\"store\":true,\"background\":true}",
                    "Content-Type", "application/json");
            verify(created, 200);
            assertEquals(id, ProxyUtil.MAPPER.readTree(created.body()).path("id").asText());
            BackgroundJobRecord record = ProxyUtil.convertToObject(dial.getProxy().getResourceService()
                    .getResource(ResponseIdUtil.getBackgroundJobDescriptor(id)), BackgroundJobRecord.class);
            assertNotNull(record);
            assertEquals("model", record.deploymentName());
            assertNotNull(record.initiatorBucket());
            assertNotEquals(record.encryptedPollingKey(), record.encryptedPerRequestKey());
            awaitCondition(() -> !dial.getProxy().getBackgroundJobService().isJobActive(id));
            awaitCondition(() -> analyticsRows.stream().anyMatch(row -> "model".equals(row.getDeploymentName())));
            assertEquals(2, itemHops.get());
            assertNull(apiKeyStore.getApiKeyData(servingKey.get(), null).recover(ignored -> Future.succeededFuture(null))
                    .toCompletionStage().toCompletableFuture().join());
            assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void applicationJsonResponseToStreamingRequestStillGetsEncodedId() throws IOException {
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, new CopyOnWriteArrayList<>(), false);
            server.map(HttpMethod.POST, "/origin" + PATH, 200, ANSWER, "Content-Type", "application/json");
            Response created = send(HttpMethod.POST, PATH, null, "{\"model\":\"app\",\"store\":true,\"stream\":true}",
                    "Content-Type", "application/json");
            verify(created, 200);
            String id = ProxyUtil.MAPPER.readTree(created.body()).path("id").asText();
            assertEquals(ResponseIdUtil.createResponseId("app", "original"), id);
            assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
        }
    }

    @Test
    @DialConfigLocation("dial-config/responses-interceptors.json")
    void completedBackgroundStreamRemovesItsJobAndReleasesTheServingKey() throws IOException {
        AtomicReference<String> servingKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            mapInterceptors(server, new CopyOnWriteArrayList<>(), true);
            String sse = "event: response.created\ndata: {\"response\":" + ANSWER.replace("completed", "queued") + "}\n\n"
                    + "event: response.completed\ndata: {\"response\":" + ANSWER + "}\n\n";
            server.map(HttpMethod.POST, "/origin" + PATH, request -> {
                servingKey.set(request.getHeader("api-key"));
                return TestWebServer.createResponse(200, sse, "Content-Type", "text/event-stream");
            });
            Response created = send(HttpMethod.POST, PATH, null,
                    "{\"model\":\"app\",\"store\":true,\"stream\":true,\"background\":true}", "Content-Type", "application/json");
            verify(created, 200);
            String id = ResponseIdUtil.createResponseId("app", "original");
            List<String> frames = created.body().lines().filter(line -> line.startsWith("data: ")).toList();
            assertEquals(2, frames.size());
            for (String frame : frames) {
                assertEquals(id, ProxyUtil.MAPPER.readTree(frame.substring(6)).path("response").path("id").asText());
            }
            assertNotNull(dial.getProxy().getResponseMetadataService().getMetadata(id));
            awaitCondition(() -> !dial.getProxy().getBackgroundJobService().isJobActive(id));
            awaitCondition(() -> apiKeyStore.getApiKeyData(servingKey.get(), null).recover(ignored -> Future.succeededFuture(null))
                    .toCompletionStage().toCompletableFuture().join() == null);
        }
    }
}
