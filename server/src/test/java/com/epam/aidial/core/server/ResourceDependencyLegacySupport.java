package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.config.FileConfigStore;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.service.AdminConsentService;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared instruments; only the concrete API tests claim HTTP boundary coverage. */
abstract class ResourceDependencyLegacySupport extends ResourceBaseTest {

    static final String CONFIG = "legacy-dependency-removal-matrix.json";
    static final String LINKS = "legacy-dependency-removal-links.json";
    static final int PORT = 4893;
    static final String REPORTS = "files/{current-user}/reports/";
    static final List<String> VALUES = List.of("", "false", "true", "null", "\"legacy\"", "1", "{\"legacy\":true}", "[true,\"legacy\"]");
    static final Set<ResourceAccessType> READ_WRITE = Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE);
    static final String CHAT = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    static final String COMPLETION = "{\"id\":\"chatcmpl-legacy\",\"object\":\"chat.completion\",\"choices\":[],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

    @TempDir
    Path legacyConfigDirectory;

    private FileConfigStore legacyFileStore;

    /** Expected coverage at key issuance; later consent changes are checked through the Resource API. */
    enum Coverage {
        NONE, ADMIN, USER
    }

    record Row(int number, String target, int variant) {
        String id() {
            return "m" + number;
        }

        boolean isStar() {
            return target.equals("*");
        }

        String buildEntry(boolean camel) {
            return "{\"kind\":\"dial.resourceLink\",\"" + (camel ? "linkId" : "link_id") + "\":\"scope\","
                    + "\"target\":{\"url\":\"" + target + "\"},\"access\":[\"read\",\"write\"]" + buildLegacyProperty(variant) + "}";
        }
    }

    static List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        for (String target : List.of("*", REPORTS)) {
            for (int variant = 0; variant < VALUES.size(); variant++) {
                rows.add(new Row(rows.size() + 1, target, variant));
            }
        }
        return rows;
    }

    static String buildLegacyProperty(int variant) {
        return variant == 0 ? "" : ",\"required\":" + VALUES.get(variant);
    }

    /** Installs an original JSON fixture in this test's server, never mutating a published Config. */
    void loadOriginalConfig(String json) throws Exception {
        Path file = legacyConfigDirectory.resolve("legacy-dependency-removal-original-config.json");
        Files.writeString(file, json);
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        if (legacyFileStore == null) {
            JsonObject settings = new JsonObject().put("files", new JsonArray().add(file.toString())).put("reload", 60000L);
            legacyFileStore = new FileConfigStore(dial.getProxy().getVertx(), settings, apiKeyStore, PluginRegistry.EMPTY, List.of());
            Field field = MergedConfigStore.class.getDeclaredField("fileConfigStore");
            field.setAccessible(true);
            field.set(store, legacyFileStore);
        }
        store.reload();
    }

    static String buildOriginalConfig(JsonObject applications) {
        return new JsonObject().put("applications", applications)
                .put("models", new JsonObject().put("hidden-model", new JsonObject().put("type", "chat")
                        .put("endpoint", "http://localhost:" + PORT + "/hidden/chat/completions").put("userRoles", new JsonArray())))
                .put("keys", new JsonObject().put("proxyKey1", new JsonObject().put("project", "p1").put("role", "default-user")))
                .put("roles", new JsonObject().put("default-user", new JsonObject())).encode();
    }

    static String buildApplication(String entries, boolean camel) {
        return "{\"endpoint\":\"http://localhost:" + PORT + "/chat/completions\",\"baseUrl\":\"http://localhost:" + PORT + "\","
                + "\"display_name\":\"Legacy boundary\",\"description\":\"preserved description\","
                + "\"reference\":\"00000000-0000-0000-0000-000000000001\","
                + "\"interfaces\":{\"openaiChatCompletions\":{\"overridePaths\":{\"postAzureOpenaiChatCompletions\":\"/chat/completions\"}},"
                + "\"openaiEmbeddings\":{\"overridePaths\":{\"postAzureOpenaiEmbeddings\":\"/embeddings\"}},"
                + "\"openaiResponses\":{\"overridePaths\":{\"postOpenaiResponses\":\"/responses\"}},"
                + "\"anthropicMessages\":{\"overridePaths\":{\"postAnthropicMessages\":\"/messages\",\"postAnthropicMessagesCountTokens\":\"/messages/count_tokens\"}}},"
                + "\"mcp\":{\"endpoint\":\"http://localhost:" + PORT + "/mcp\",\"transport\":\"HTTP\",\"forwardPerRequestKey\":true},"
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

    static void assertDiscarded(JsonObject application, Row row) {
        assertFalse(application.encode().contains("\"required\""), row.id() + ": " + application.encode());
        assertEquals("Legacy boundary", application.getString("display_name"));
        assertEquals("preserved description", application.getString("description"));
        assertEquals("http://localhost:" + PORT + "/chat/completions", application.getString("endpoint"));
        JsonArray entries = application.getJsonArray("resource_dependencies");
        assertEquals(1, entries.size(), row.id());
        JsonObject entry = entries.getJsonObject(0);
        assertEquals("dial.resourceLink", entry.getString("kind"));
        assertEquals("scope", entry.getString("link_id"));
        assertEquals(row.target(), entry.getJsonObject("target").getString("url"));
        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(entry.getJsonArray("access").getList()));
        assertFalse(entry.getBoolean("delegate", false));
    }

    void approve(String app) {
        verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + deploymentId(app), reviewedResources(app), "admin"), 200);
    }

    void approve(String app, JsonObject reviewedApplication) {
        JsonArray resources = new JsonArray();
        for (Object value : reviewedApplication.getJsonArray("resource_dependencies")) {
            JsonObject entry = (JsonObject) value;
            resources.add(new JsonObject().put("url", entry.getJsonObject("target").getString("url")).put("access", entry.getJsonArray("access")));
        }
        verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + deploymentId(app),
                new JsonObject().put("resources", resources).encode(), "admin"), 200);
    }

    String readApprovalSnapshot(String app) {
        String snapshot = dial.getProxy().getResourceService().getResource(AdminConsentService.adminConsentDescriptor(deploymentId(app)));
        assertNotNull(snapshot, app + ": approval record must exist");
        return snapshot;
    }

    static void assertStableApplicationFields(JsonObject before, JsonObject after, String label) {
        Long updatedBefore = before.getLong("updated_at", before.getLong("updatedAt"));
        Long updatedAfter = after.getLong("updated_at", after.getLong("updatedAt"));
        if (updatedBefore == null && updatedAfter == null) {
            assertEquals(before, after, label + ": every returned field must be preserved");
            return;
        }
        assertNotNull(updatedBefore, label + ": timestamp before write");
        assertNotNull(updatedAfter, label + ": timestamp after write");
        assertTrue(updatedAfter >= updatedBefore, label + ": timestamp must not decrease");
        JsonObject stableBefore = before.copy();
        JsonObject stableAfter = after.copy();
        for (String field : List.of("updated_at", "updatedAt")) {
            stableBefore.remove(field);
            stableAfter.remove(field);
        }
        assertEquals(stableBefore, stableAfter, label + ": every other returned field must be preserved");
    }

    void consent(String app, String target, String rights, String caller) {
        verify(sendAs(HttpMethod.POST, "/v1/consent/" + deploymentId(app),
                "{\"resourceConsent\":{\"entries\":[{\"url\":\"" + target + "\",\"access\":" + rights + "}]}}", caller), 200);
    }

    JsonObject statusOf(String app, String caller) {
        Response response = sendAs(HttpMethod.GET, "/v1/consent/" + deploymentId(app), "", caller);
        verify(response, 200);
        assertFalse(response.body().contains("\"required\""), response.body());
        return new JsonObject(response.body());
    }

    static void assertStatus(JsonObject status, Row row, boolean admin, Set<String> consented, Set<String> covered) {
        assertEquals(admin, status.getBoolean("adminConsented"));
        JsonArray entries = status.getJsonArray("entries");
        assertEquals(1, entries.size(), row.id() + ": " + status.encode());
        JsonObject entry = entries.getJsonObject(0);
        assertEquals(row.target(), entry.getString("url"));
        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(entry.getJsonArray("access").getList()));
        assertEquals(consented, Set.copyOf(entry.getJsonArray("consented").getList()));
        assertEquals(covered, Set.copyOf(entry.getJsonArray("covered").getList()));
        assertFalse(status.encode().contains("\"required\""));
    }

    Response readWithKey(String path, String key) {
        return send(HttpMethod.GET, path, null, "", "api-key", key);
    }

    void createFile(String path, String caller) {
        verify(upload(HttpMethod.PUT, path, null, "original", caller.equals("proxyKey1") ? "api-key" : "authorization", caller), 200);
    }

    void invoke(String app, String caller, Consumer<String> withKey) {
        AtomicInteger invocations = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(PORT, request -> {
            invocations.incrementAndGet();
            String key = request.getHeader("Api-Key");
            assertNotNull(key, "the real origin must receive a key");
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
            withKey.accept(key);
            return completion();
        })) {
            verify(sendAs(HttpMethod.POST, "/openai/deployments/" + deploymentId(app) + "/chat/completions", CHAT, caller), 200);
        }
        assertEquals(1, invocations.get(), "a refused entry must not stop or duplicate origin invocation");
    }

    static String deploymentId(String url) {
        for (String prefix : List.of("applications/platform/", "routers/platform/", "models/platform/", "aliases/platform/")) {
            if (url.startsWith(prefix)) {
                return url.substring(prefix.length());
            }
        }
        return url;
    }

    void assertGrant(String key, Row row, String callerBucket, Coverage coverage) {
        ApiKeyData data = apiKeyStore.getPerRequestKeyDataOnMaster(key);
        assertNotNull(data);
        if (row.isStar() && coverage == Coverage.ADMIN) {
            assertEquals(new InitiatorAccess(READ_WRITE, InitiatorAccess.CoveredBy.ADMIN), data.getInitiatorAccess(), row.id());
            assertFalse(data.isPendingStar(), row.id());
        } else {
            assertNull(data.getInitiatorAccess(), row.id() + ": no baked star");
            if (row.isStar() && coverage == Coverage.USER) {
                assertTrue(data.isPendingStar(), row.id() + ": user star is decided on use");
            }
        }
        if (!row.isStar() && coverage != Coverage.NONE) {
            String target = "files/" + callerBucket + "/reports/";
            assertEquals(Set.of(target), data.getPerRequestSharedResources().keySet(), row.id());
            assertEquals(READ_WRITE, data.getPerRequestSharedResources().get(target).permissions(), row.id());
        } else {
            assertEquals(Map.of(), data.getPerRequestSharedResources(), row.id() + ": no explicit grant");
        }
    }

    static void assertCoded(Response response, String app) {
        assertEquals(403, response.status(), response::body);
        JsonObject body = new JsonObject(response.body());
        assertEquals("resource_consent_required", body.getJsonObject("error").getString("code"), response::body);
        assertEquals("permission_error", body.getJsonObject("error").getString("type"));
        assertEquals(List.of(app), body.getJsonObject("error").getJsonArray("applications").getList(), response::body);
        assertEquals("application/json", response.headers().entrySet().stream()
                .filter(header -> header.getKey().equalsIgnoreCase("Content-Type")).map(Map.Entry::getValue).findFirst().orElse(null));
    }

    static void assertPlain(Response response) {
        assertEquals(403, response.status(), response::body);
        assertFalse(response.body().contains("resource_consent_required"), response::body);
    }

    static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }
}
