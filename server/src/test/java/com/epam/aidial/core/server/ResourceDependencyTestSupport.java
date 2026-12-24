package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.service.AdminConsentService;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Builders and probes for the resource dependency API tests that call an application served on {@link #PORT}. */
abstract class ResourceDependencyTestSupport extends ResourceBaseTest {

    static final int PORT = 4893;
    static final String REPORTS = "files/{current-user}/reports/";
    static final String CHAT = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

    /** A link entry with read and write access; {@code required} is a raw JSON value, or null to omit the property. */
    static String buildEntry(String target, boolean camel, String required) {
        return "{\"kind\":\"dial.resourceLink\",\"" + (camel ? "linkId" : "link_id") + "\":\"scope\","
                + "\"target\":{\"url\":\"" + target + "\"},\"access\":[\"read\",\"write\"]"
                + (required == null ? "" : ",\"required\":" + required) + "}";
    }

    static String buildApplication(String entries, boolean camel) {
        return "{\"endpoint\":\"http://localhost:" + PORT + "/chat/completions\",\"baseUrl\":\"http://localhost:" + PORT + "\","
                + "\"display_name\":\"Application\",\"description\":\"preserved description\","
                + "\"reference\":\"00000000-0000-0000-0000-000000000001\","
                + "\"interfaces\":{\"openaiChatCompletions\":{\"overridePaths\":{\"postAzureOpenaiChatCompletions\":\"/chat/completions\"}}},"
                + "\"" + (camel ? "resourceDependencies" : "resource_dependencies") + "\":[" + entries + "]}";
    }

    String bucketOf(String caller) {
        Response response = sendAs(HttpMethod.GET, "/v1/bucket", "", caller);
        verify(response, 200);
        return new JsonObject(response.body()).getString("bucket");
    }

    Response sendAs(HttpMethod method, String path, String body, String caller) {
        return send(method, path, null, body, caller.equals("proxyKey1") ? "api-key" : "authorization", caller,
                "Content-Type", "application/json", "anthropic-version", "2023-06-01");
    }

    String putApplication(String name, String body, String author, String appBucket) {
        String app = "applications/" + appBucket + "/" + name;
        verify(sendAs(HttpMethod.PUT, "/v1/" + app, body, author), 200);
        return app;
    }

    JsonObject readApplication(String app, String author) {
        Response response = sendAs(HttpMethod.GET, "/v1/" + app, "", author);
        verify(response, 200);
        return new JsonObject(response.body());
    }

    void approve(String app) {
        verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + deploymentId(app), reviewedResources(app), "admin"), 200);
    }

    String readApprovalSnapshot(String app) {
        String snapshot = dial.getProxy().getResourceService().getResource(AdminConsentService.adminConsentDescriptor(deploymentId(app)));
        assertNotNull(snapshot, app + ": approval record must exist");
        return snapshot;
    }

    void consent(String app, String target, String rights, String caller) {
        verify(sendAs(HttpMethod.POST, "/v1/consent/" + deploymentId(app),
                "{\"resourceConsent\":{\"entries\":[{\"url\":\"" + target + "\",\"access\":" + rights + "}]}}", caller), 200);
    }

    JsonObject statusOf(String app, String caller) {
        Response response = sendAs(HttpMethod.GET, "/v1/consent/" + deploymentId(app), "", caller);
        verify(response, 200);
        JsonObject status = new JsonObject(response.body());
        assertNoRequired(status);
        return status;
    }

    Response readWithKey(String path, String key) {
        return send(HttpMethod.GET, path, null, "", "api-key", key);
    }

    void createFile(String path, String caller) {
        verify(upload(HttpMethod.PUT, path, null, "original", caller.equals("proxyKey1") ? "api-key" : "authorization", caller), 200);
    }

    /** Calls the application and runs the probe with the key its origin receives. */
    void invoke(String app, String caller, Consumer<String> withKey) {
        AtomicInteger invocations = new AtomicInteger();
        try (HandlerFailures failures = new HandlerFailures(); TestWebServer server = new TestWebServer(PORT, failures.guard(request -> {
            invocations.incrementAndGet();
            String key = request.getHeader("Api-Key");
            assertNotNull(key, "the real origin must receive a key");
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
            withKey.accept(key);
            return completion();
        }))) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, caller), 200);
        }
        assertEquals(1, invocations.get(), "the origin must be invoked exactly once");
    }

    void assertNoGrant(String key) {
        ApiKeyData data = apiKeyStore.getPerRequestKeyDataOnMaster(key);
        assertNotNull(data);
        assertNull(data.getInitiatorAccess());
        assertEquals(Map.of(), data.getPerRequestSharedResources());
    }

    static String deploymentId(String url) {
        for (String prefix : List.of("applications/platform/", "routers/platform/", "models/platform/", "aliases/platform/")) {
            if (url.startsWith(prefix)) {
                return url.substring(prefix.length());
            }
        }
        return url;
    }

    /**
     * Asserts that no dependency entry and no consent status entry of {@code json} holds the discarded {@code required} property.
     * {@code json} is an application, a router, a consent status, or a consent review response.
     */
    static void assertNoRequired(JsonObject json) {
        for (String key : List.of("resource_dependencies", "resourceDependencies", "entries")) {
            JsonArray entries = json.getJsonArray(key);
            for (int i = 0; entries != null && i < entries.size(); i++) {
                assertFalse(entries.getJsonObject(i).containsKey("required"), key + "[" + i + "] must not hold required: " + json.encode());
            }
        }
        JsonObject status = json.getJsonObject("resourceConsentStatus");
        if (status != null) {
            assertNoRequired(status);
        }
        JsonObject dependencyStatuses = json.getJsonObject("dependencyResourceConsentStatus");
        if (dependencyStatuses != null) {
            dependencyStatuses.forEach(dependency -> assertNoRequired(dependencyStatuses.getJsonObject(dependency.getKey())));
        }
    }

    /** As {@link #assertNoRequired(JsonObject)}, for a record as stored. */
    static void assertNoRequired(String storedBlob) {
        assertNoRequired(new JsonObject(storedBlob));
    }

    static void assertCoded(Response response, String app) {
        assertEquals(403, response.status(), response::body);
        JsonObject body = new JsonObject(response.body());
        assertEquals("resource_consent_required", body.getJsonObject("error").getString("code"), response::body);
        assertEquals("permission_error", body.getJsonObject("error").getString("type"));
        assertEquals(List.of(app), body.getJsonObject("error").getJsonArray("applications").getList(), response::body);
    }

    static void assertPlain(Response response) {
        assertEquals(403, response.status(), response::body);
        assertFalse(response.body().contains("resource_consent_required"), response::body);
    }

    /**
     * Handlers run on the server thread, where a failed assertion would not fail the test: the first one is kept and thrown on close,
     * so it surfaces, as a suppressed exception when the call's own assertions failed first.
     */
    static final class HandlerFailures implements AutoCloseable {
        private final AtomicReference<Throwable> first = new AtomicReference<>();

        TestWebServer.Handler guard(TestWebServer.Handler handler) {
            return request -> {
                try {
                    return handler.map(request);
                } catch (Throwable e) {
                    first.compareAndSet(null, e);
                    return completion();
                }
            };
        }

        @Override
        public void close() {
            Throwable failure = first.get();
            if (failure != null) {
                throw new AssertionError("The origin handler failed: " + failure, failure);
            }
        }
    }

    static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }
}
