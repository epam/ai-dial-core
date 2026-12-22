package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Legacy {@code required} input is ignored on writes, stored records and calls. Nothing on a deployment route answers the coded
 * refusal of a resource consent.
 */
public class RequiredStarApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/required-star.json";
    private static final String CODE = "resource_consent_required";
    private static final String STAR = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]%s}""";
    private static final String REQUIRED_STAR = STAR.formatted(", \"required\": true");
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String RESPONSES_BODY = "{\"id\":\"resp_1\",\"object\":\"response\",\"output\":[],"
            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
    private static final String MESSAGES_BODY = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
            + "\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";

    private String userBucket;

    @BeforeEach
    void userBucket() {
        userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
    }

    // ---- A required star of a config-file application is ignored ----

    @Test
    @DialConfigLocation(CONFIG)
    void testUserCall() {
        AtomicReference<Response> read = new AtomicReference<>();

        try (TestWebServer server = upstreamReadingTheUsersFile(read)) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertNotNull(read.get(), "the application is called");
        assertCoded(read.get(), "star-app");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStarIsPendingOnUse() {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();

        try (TestWebServer server = upstream(key)) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertNotNull(key.get(), "the application is called");
        assertTrue(key.get().isPendingStar(), "the star is decided on use");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testApiKey() {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        String projectBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", "proxyKey1").body()).getString("bucket");
        String file = "/v1/files/" + projectBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "project", "api-key", "proxyKey1"), 200);
        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issued = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issued));
            read.set(send(HttpMethod.GET, file, null, "", "api-key", issued));
            return completion();
        })) {
            verify(chatWith("star-app", "api-key", "proxyKey1"), 200);
        }

        assertNotNull(key.get(), "the application is called");
        assertTrue(key.get().getPerRequestSharedResources().isEmpty(), "the uncovered star grants nothing");
        verify(read.get(), 403);
        assertFalse(read.get().body().contains(CODE), read.get()::body);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTokenWithoutUserId() {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();

        try (TestWebServer server = upstream(key)) {
            verify(chatWith("star-app", "authorization", "no-subject"), 200);
        }

        assertNotNull(key.get(), "the application is called");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAfterTheConsent() {
        verify(send(HttpMethod.POST, "/v1/consent/star-app", null, "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}",
                "authorization", "user"), 200);
        AtomicReference<Response> read = new AtomicReference<>();

        try (TestWebServer server = upstreamReadingTheUsersFile(read)) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertEquals(200, read.get().status(), "the star the user consented to gives the read");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testConsentDuringTheCall() {
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
        AtomicReference<Response> before = new AtomicReference<>();
        AtomicReference<Response> consent = new AtomicReference<>();
        AtomicReference<Response> after = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String key = request.getHeader("Api-Key");
            before.set(send(HttpMethod.GET, file, null, "", "api-key", key));
            consent.set(send(HttpMethod.POST, "/v1/consent/star-app", null, """
                    {"resourceConsent":{"entries":[{"url":"*","access":["read"]}]}}""",
                    "authorization", "user"));
            after.set(send(HttpMethod.GET, file, null, "", "api-key", key));
            return completion();
        })) {
            verify(chatWith("star-app", "authorization", "user"), 200);
        }

        assertNotNull(before.get(), "the application is called");
        assertCoded(before.get(), "star-app");
        verify(consent.get(), 200);
        verify(after.get(), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDependencyDeclaringTheStar() {
        AtomicReference<Response> read = new AtomicReference<>();
        AtomicReference<Integer> calledByCaller = new AtomicReference<>();
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);

        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/deployments/star-caller/chat/completions", request -> {
                calledByCaller.set(send(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", null, CHAT_BODY,
                        "api-key", request.getHeader("Api-Key"), "Content-Type", "application/json").status());
                return completion();
            });
            server.map(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", request -> {
                read.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")));
                return completion();
            });
            verify(chatWith("star-caller", "authorization", "user"), 200);
        }

        assertEquals(200, calledByCaller.get(), "the dependency is called");
        assertNotNull(read.get(), "the star application is called");
        assertCoded(read.get(), "star-app");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNoRefusalAudit() {
        List<String> events = captureAuditEvents("star-app", () -> {
            try (TestWebServer server = upstream(new AtomicReference<>())) {
                verify(chatWith("star-app", "authorization", "user"), 200);
            }
        });

        assertTrue(events.stream().noneMatch(event -> event.startsWith("event=resource_dependency_consent_required")), () -> "Events: " + events);
        assertTrue(events.stream().noneMatch(event -> event.startsWith("event=resource_dependency_runtime_fail")), () -> "Events: " + events);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRequiredEntryStillFails() {
        assertUncoveredEntryRuns("reports-app", "no-subject");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRequiredEntryOfUser() {
        assertUncoveredEntryRuns("reports-app", "user");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRequiredEntryNextToTheStar() {
        assertUncoveredEntryRuns("mixed-app", "no-subject");
    }

    // ---- Writes with legacy input ----

    @Test
    void testWriteOfRequiredStar() {
        Response response = putApp("a", REQUIRED_STAR);

        verify(response, 200);
        Response stored = send(HttpMethod.GET, "/v1/applications/" + userBucket + "/a", null, "", "authorization", "user");
        verify(stored, 200);
        assertFalse(stored.body().contains("\"required\""), stored.body());
        JsonObject entry = new JsonObject(stored.body()).getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals("*", entry.getJsonObject("target").getString("url"));
        assertEquals(List.of("READ"), entry.getJsonArray("access").getList());
    }

    @Test
    void testWriteOfStarWithoutRequired() {
        verify(putApp("a", STAR.formatted("")), 200);
    }

    @Test
    void testWriteOfRequiredEntryNextToTheStar() {
        verify(putApp("a", STAR.formatted(""), """
                {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"], "required": true}"""),
                200);
    }

    @Test
    void testWriteOfRequiredStarOfThePlatformApplication() {
        Response response = send(HttpMethod.PUT, "/v1/applications/platform/a", null, """
                {"endpoint": "http://localhost:4860/chat/completions", "resourceDependencies":
                 [{"kind": "dial.resourceLink", "linkId": "all", "target": {"url": "*"}, "access": ["read"], "required": true}]}""",
                "authorization", "admin");

        verify(response, 200);
        Response stored = send(HttpMethod.GET, "/v1/applications/platform/a", null, "", "authorization", "admin");
        verify(stored, 200);
        assertFalse(stored.body().contains("\"required\""), stored.body());
        JsonObject entry = new JsonObject(stored.body()).getJsonArray("resource_dependencies").getJsonObject(0);
        assertEquals("*", entry.getJsonObject("target").getString("url"));
        assertEquals(List.of("READ"), entry.getJsonArray("access").getList());
    }

    // ---- The status ----

    @Test
    @DialConfigLocation(CONFIG)
    void testStatusOfRequiredStar() {
        JsonObject status = statusOf("star-app");

        JsonArray entries = status.getJsonArray("entries");
        assertEquals(1, entries.size(), status::encode);
        assertEquals("*", entries.getJsonObject(0).getString("url"));
        assertFalse(entries.getJsonObject(0).containsKey("required"), status::encode);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStatusOfRequiredEntryNextToTheStar() {
        JsonArray entries = statusOf("mixed-app").getJsonArray("entries");

        assertEquals(2, entries.size(), entries::encode);
        assertEquals("files/{current-user}/reports/", entries.getJsonObject(0).getString("url"));
        assertEquals("*", entries.getJsonObject(1).getString("url"));
        for (Object value : entries) {
            JsonObject entry = (JsonObject) value;
            assertEquals(List.of("READ"), entry.getJsonArray("access").getList());
            assertTrue(entry.getJsonArray("consented").isEmpty(), entries::encode);
            assertTrue(entry.getJsonArray("covered").isEmpty(), entries::encode);
        }
        assertFalse(entries.getJsonObject(0).containsKey("required"), entries::encode);
        assertFalse(entries.getJsonObject(1).containsKey("required"), entries::encode);
    }

    // ---- No coded refusal on a deployment route ----

    @Test
    @DialConfigLocation(CONFIG)
    void testNoRefusalOnTheDeploymentRoutes() {
        List<String> paths = new CopyOnWriteArrayList<>();
        List<Response> responses;

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String path = request.getPath();
            paths.add(path);
            String body = path.contains("responses") ? RESPONSES_BODY : path.contains("messages") ? MESSAGES_BODY
                    : path.endsWith("/mcp") ? "{\"result\":\"ok\"}" : COMPLETION;
            return TestWebServer.createResponse(200, body, "Content-Type", "application/json");
        })) {
            responses = List.of(
                    chatWith("multi-star-app", "authorization", "user"),
                    send(HttpMethod.POST, "/openai/v1/responses", null, "{\"model\": \"multi-star-app\", \"input\": \"hi\"}",
                            "authorization", "user", "Content-Type", "application/json"),
                    send(HttpMethod.POST, "/anthropic/v1/messages", null,
                            "{\"model\": \"multi-star-app\", \"max_tokens\": 10, \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}",
                            "authorization", "user", "Content-Type", "application/json", "anthropic-version", "2023-06-01"),
                    send(HttpMethod.POST, "/v1/deployments/mcp-star-app/mcp", null, "{\"payload\":\"foo\"}",
                            "authorization", "user", "Content-type", "application/json"));
        }

        for (Response response : responses) {
            verify(response, 200);
            assertFalse(response.body().contains(CODE), response.body());
        }
        assertEquals(4, paths.size(), () -> "The upstream is called on each route: " + paths);
    }

    // ---- A stored application that already has a required star ----

    @Test
    void testStoredRequiredStar() {
        String url = "applications/" + userBucket + "/stored-app";
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromAnyUrl(url, dial.getEncryptionService());
        verify(putApp("stored-app", STAR.formatted("")), 200);
        JsonObject originalRecord = new JsonObject(dial.getResourceService().getResource(descriptor));
        assertEquals(url, originalRecord.getString("name"));
        assertNotNull(originalRecord.getString("reference"));
        originalRecord.put("resource_dependencies", new JsonArray().add(new JsonObject(REQUIRED_STAR)));
        String original = originalRecord.encode();
        dial.getResourceService().putResource(descriptor, original, EtagHeader.ANY, "user", false);

        Response stored = send(HttpMethod.GET, "/v1/" + url, null, "", "authorization", "user");
        verify(stored, 200);
        assertFalse(stored.body().contains("\"required\""), stored.body());
        assertEquals(original, dial.getResourceService().getResource(descriptor), "a read must preserve the original bytes");
        String path = "/v1/files/" + userBucket + "/stored-read.txt";
        verify(upload(HttpMethod.PUT, path, null, "stored", "authorization", "user"), 200);
        AtomicReference<Response> refused = new AtomicReference<>();
        try (TestWebServer origin = new TestWebServer(4860, request -> {
            String key = request.getHeader("Api-Key");
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty());
            refused.set(send(HttpMethod.GET, path, null, "", "api-key", key));
            return completion();
        })) {
            verify(chatWith(url, "authorization", "user"), 200);
        }
        assertCoded(refused.get(), url);
        assertEquals(original, dial.getResourceService().getResource(descriptor), "a call must also preserve original bytes");

        Response resubmitted = send(HttpMethod.PUT, "/v1/" + url, null, stored.body(), "authorization", "user");
        verify(resubmitted, 200);
        assertFalse(dial.getResourceService().getResource(descriptor).contains("\"required\""), "model rewrite omits the legacy field");

        JsonObject withoutList = new JsonObject(stored.body());
        withoutList.remove("resourceDependencies");
        withoutList.remove("resource_dependencies");
        verify(send(HttpMethod.PUT, "/v1/" + url, null, withoutList.encode(), "authorization", "user"), 200);
        assertFalse(dial.getResourceService().getResource(descriptor).contains("\"required\""), "subsequent writes keep the field absent");
    }

    // ---- helpers ----

    private void assertUncoveredEntryRuns(String app, String authorization) {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        String path = "/v1/files/" + userBucket + "/reports/first.txt";
        verify(upload(HttpMethod.PUT, path, null, "report", "authorization", "user"), 200);
        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issuedKey = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issuedKey));
            read.set(send(HttpMethod.GET, path, null, "", "api-key", issuedKey));
            return completion();
        })) {
            verify(chatWith(app, "authorization", authorization), 200);
        }
        assertNotNull(key.get(), "the origin receives a real key");
        assertTrue(key.get().getPerRequestSharedResources().isEmpty(), "the denied entry gives no grant");
        verify(read.get(), 403);
        if (authorization.equals("user")) {
            assertCoded(read.get(), app);
        } else {
            assertFalse(read.get().body().contains(CODE), read.get().body());
        }
    }

    private JsonObject statusOf(String id) {
        Response response = send(HttpMethod.GET, "/v1/consent/" + id, null, "", "authorization", "user");
        verify(response, 200);
        return new JsonObject(response.body()).getJsonObject("resourceConsentStatus");
    }

    /** Writes {@code applications/<user bucket>/<name>} as the user with these resource dependencies. */
    private Response putApp(String name, String... entries) {
        return send(HttpMethod.PUT, "/v1/applications/" + userBucket + "/" + name, null,
                body(name, "\"resource_dependencies\": [" + String.join(", ", entries) + "]"), "authorization", "user");
    }

    private static String body(String name, String... members) {
        String extra = members.length == 0 ? "" : ", " + String.join(", ", members);
        return "{\"endpoint\": \"http://localhost:4860/chat/completions\", \"display_name\": \"%s\"%s}".formatted(name, extra);
    }

    private Response chatWith(String id, String header, String credential) {
        return send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(id), null, CHAT_BODY,
                header, credential, "Content-Type", "application/json");
    }

    /** Answers chat completions of the application (the config-file ones at 4848, the stored ones at 4860) and keeps the key data of the last. */
    private TestWebServer upstream(AtomicReference<ApiKeyData> key) {
        return upstream(4848, key);
    }

    private TestWebServer upstream(int port, AtomicReference<ApiKeyData> key) {
        return new TestWebServer(port, request -> {
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
            return completion();
        });
    }

    /** Reads the user's file with the key it received, and keeps the answer. */
    private TestWebServer upstreamReadingTheUsersFile(AtomicReference<Response> answer) {
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
        return new TestWebServer(4848, request -> {
            answer.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")));
            return completion();
        });
    }

    private static void assertCoded(Response response, String application) {
        verify(response, 403);
        JsonObject error = new JsonObject(response.body()).getJsonObject("error");
        assertEquals(CODE, error.getString("code"), response.body());
        assertEquals(List.of(application), error.getJsonArray("applications").getList(), response.body());
    }

    private static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }
}
