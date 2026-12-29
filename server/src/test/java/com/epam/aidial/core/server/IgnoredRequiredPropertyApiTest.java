package com.epam.aidial.core.server;

import com.epam.aidial.core.server.config.FileConfigStore;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonParseException;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The {@code required} property of a resource dependency is accepted for any JSON value, then discarded: it is never returned or stored. */
class IgnoredRequiredPropertyApiTest extends ResourceDependencyTestSupport {

    private static final String CONFIG = "dial-config/ignored-required.json";
    private static final List<String> VALUES = List.of("true", "\"legacy\"");
    private static final List<String> TARGETS = List.of("*", REPORTS);

    @TempDir
    Path configDirectory;

    private FileConfigStore fileStore;

    @Test
    void testRequiredIsDiscardedOnApplicationWrite() {
        for (String author : List.of("user", "admin")) {
            String appBucket = author.equals("user") ? bucketOf(author) : "public";
            for (String target : TARGETS) {
                String app = "applications/" + appBucket + "/custom-" + (target.equals("*") ? "star" : "reports");
                JsonObject first = null;
                for (String value : VALUES) {
                    verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(buildEntry(target, false, value), false), author), 200);
                    JsonObject read = readApplication(app, author);
                    assertDiscarded(read, target);
                    assertNoRequired(readStoredBlob(app));
                    if (first == null) {
                        first = read;
                    } else {
                        assertStableApplicationFields(first, read);
                    }
                }
            }
        }
    }

    @Test
    void testEntryWithoutDelegateIsStoredWithoutRequiredAndDelegate() {
        String app = putApplication("no-delegate", buildApplication(buildEntry(REPORTS, false, "true"), false), "user", bucketOf("user"));

        String stored = readStoredBlob(app);

        assertNoRequired(stored);
        assertFalse(stored.contains("\"delegate\""), stored);
    }

    @Test
    void testRequiredIsDiscardedOnPlatformCamelWrite() {
        for (String target : TARGETS) {
            for (String value : VALUES) {
                String app = putApplication("platform-camel-" + TARGETS.indexOf(target) + "-" + VALUES.indexOf(value),
                        buildApplication(buildEntry(target, true, null), true), "admin", "platform");
                JsonObject baseline = readApplication(app, "admin");
                approve(app);
                String approval = readApprovalSnapshot(app);

                verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(buildEntry(target, true, value), true), "admin"), 200);

                JsonObject rewritten = readApplication(app, "admin");
                assertDiscarded(rewritten, target);
                assertStableApplicationFields(baseline, rewritten);
                assertEquals(approval, readApprovalSnapshot(app), "the approval must survive the write");
                assertNoRequired(readStoredBlob(app));
                assertTrue(statusOf(app, "user").getJsonObject("resourceConsentStatus").getBoolean("adminConsented"));
            }
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testRequiredIsDiscardedOnConfigFileLoadAndMigrate() throws Exception {
        JsonObject config;
        try (var input = getClass().getClassLoader().getResourceAsStream(CONFIG)) {
            assertNotNull(input);
            config = new JsonObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        List<String> names = List.of("star-app", "reports-app");
        JsonObject applications = config.getJsonObject("applications");
        applications.getJsonObject("reports-app").getJsonArray("resourceDependencies").getJsonObject(0).put("required", "legacy");
        for (String name : names) {
            applications.getJsonObject(name)
                    .put("reference", "00000000-0000-0000-0000-000000000001")
                    .put("display_version", "1.0")
                    .put("intro", new JsonObject().put("en", "Preserved introduction").put("fr", "Introduction"))
                    .put("viewer_url", "https://example.com/viewer")
                    .put("editor_url", "https://example.com/editor")
                    .put("description_keywords", new JsonArray().add("legacy").add("migration"));
        }
        String original = config.encode();
        JsonObject absentConfig = new JsonObject(original);
        for (String name : names) {
            absentConfig.getJsonObject("applications").getJsonObject(name).getJsonArray("resourceDependencies")
                    .getJsonObject(0).remove("required");
        }
        Path file = loadConfigFile(absentConfig.encode());
        Map<String, JsonObject> baselines = new LinkedHashMap<>();
        for (String name : names) {
            baselines.put(name, readConfigApplication(name));
        }
        loadConfigFile(original);
        String approvals = "";
        for (String name : names) {
            JsonObject loaded = readConfigApplication(name);
            assertNoRequired(loaded);
            assertEquals(baselines.get(name), loaded, name + ": every config-file field matches the absent-property baseline");
            approve(name, loaded);
            approvals += readApprovalSnapshot(name);
            AtomicInteger invoked = new AtomicInteger();
            try (TestWebServer server = new TestWebServer(4848, request -> {
                invoked.incrementAndGet();
                return completion();
            })) {
                verify(sendAs(HttpMethod.POST, "/openai/deployments/" + name + "/chat/completions", CHAT, "user"), 200);
            }
            assertEquals(1, invoked.get(), name);
        }
        assertEquals(original, Files.readString(file), "GET, call and approval must not rewrite the config file");

        for (boolean dryRun : List.of(true, false)) {
            Response response = sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate", "{\"types\":[\"applications\"],\"dryRun\":" + dryRun + "}", "admin");
            verify(response, 200);
            JsonArray results = new JsonObject(response.body()).getJsonArray("results");
            for (String name : names) {
                String app = "applications/platform/" + name;
                JsonObject result = results.stream().map(JsonObject.class::cast)
                        .filter(item -> app.equals(item.getString("resourceUrl"))).findFirst().orElseThrow();
                assertEquals(dryRun ? "would_migrate" : "migrated", result.getString("status"), result::encode);
                if (dryRun) {
                    assertNull(readStoredBlob(app), "a dry run must not write " + app);
                } else {
                    JsonObject migrated = readApplication(app, "admin");
                    assertDiscarded(migrated, name.equals("star-app") ? "*" : REPORTS, Set.of("READ"));
                    JsonObject expected = baselines.get(name).copy();
                    assertNull(expected.getValue("author"), name + ": the baseline has no author");
                    expected.put("author", "admin user");
                    assertEquals("valid", migrated.getString("status"), name + ": the API status");
                    assertEquals(name, migrated.remove("name"), name + ": the API projects the short name");
                    expected.remove("name");
                    assertEquals(expected, migrated, name + ": the first migration preserves every application field");
                    String stored = readStoredBlob(app);
                    assertNoRequired(stored);
                    JsonObject storedApplication = new JsonObject(stored);
                    assertEquals(app, storedApplication.remove("name"), name + ": the stored name is canonical");
                    assertEquals("valid", expected.remove("status"), name + ": the status belongs only to the API projection");
                    assertEquals(expected, storedApplication, name + ": the stored blob preserves every application field");
                }
            }
        }
        String after = "";
        for (String name : names) {
            after += readApprovalSnapshot(name);
        }
        assertEquals(approvals, after, "the approvals must survive the migration");
        assertEquals(original, Files.readString(file), "the migration must not rewrite the config file");
    }

    @Test
    void testStoredRecordWithRequiredKeepsBytesAndApproval() {
        String userBucket = bucketOf("user");
        String file = "/v1/files/" + userBucket + "/reports/first.txt";
        createFile(file, "user");
        for (String author : List.of("user", "admin")) {
            String appBucket = author.equals("user") ? userBucket : "public";
            for (String value : VALUES) {
                String app = putApplication("stored-" + author + "-" + VALUES.indexOf(value),
                        buildApplication(buildEntry(REPORTS, false, null), false), author, appBucket);
                var descriptor = ResourceDescriptorFactory.fromAnyUrl(app, encryptionService);
                JsonObject record = new JsonObject(readStoredBlob(app));
                record.put("resource_dependencies", new JsonArray().add(new JsonObject(buildEntry(REPORTS, false, value))));
                String original = record.encode();
                dial.getResourceService().putResource(descriptor, original, EtagHeader.ANY, author, false);

                JsonObject read = readApplication(app, author);
                assertNoRequired(read);
                assertEquals(original, readStoredBlob(app), "a read must preserve the stored bytes");
                invoke(app, "user", key -> assertCoded(readWithKey(file, key), app));
                assertEquals(original, readStoredBlob(app), "a call must preserve the stored bytes");

                String approval = null;
                if (author.equals("admin")) {
                    approve(app);
                    approval = readApprovalSnapshot(app);
                } else {
                    consent(app, REPORTS, "[\"read\",\"write\"]", "user");
                }
                invoke(app, "user", key -> verify(readWithKey(file, key), 200));
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, read.encode(), author), 200);
                assertNoRequired(readStoredBlob(app));

                JsonObject status = statusOf(app, "user").getJsonObject("resourceConsentStatus");
                if (approval == null) {
                    assertEquals(Set.of("READ", "WRITE"), Set.copyOf(status.getJsonArray("entries").getJsonObject(0).getJsonArray("consented").getList()));
                } else {
                    assertEquals(approval, readApprovalSnapshot(app), "the approval must survive the write");
                    assertTrue(status.getBoolean("adminConsented"));
                }
            }
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testStatusHasNoRequired() {
        JsonArray star = statusOf("star-app", "user").getJsonObject("resourceConsentStatus").getJsonArray("entries");
        assertEquals(1, star.size(), star::encode);
        assertEquals("*", star.getJsonObject(0).getString("url"));

        JsonArray mixed = statusOf("mixed-app", "user").getJsonObject("resourceConsentStatus").getJsonArray("entries");
        assertEquals(2, mixed.size(), mixed::encode);
        assertEquals("files/{current-user}/reports/", mixed.getJsonObject(0).getString("url"));
        assertEquals("*", mixed.getJsonObject(1).getString("url"));
        for (Object value : mixed) {
            JsonObject entry = (JsonObject) value;
            assertEquals(List.of("READ"), entry.getJsonArray("access").getList());
            assertTrue(entry.getJsonArray("consented").isEmpty(), mixed::encode);
            assertTrue(entry.getJsonArray("covered").isEmpty(), mixed::encode);
        }
    }

    @Test
    void testMalformedJsonStaysRejected() throws Exception {
        assertThrows(JsonParseException.class, () -> loadConfigFile("{\"applications\":{\"a\":{\"resourceDependencies\":[{\"required\":tru}]}}}"));

        String app = "applications/" + bucketOf("user") + "/malformed-stored";
        String malformed = "{\"resourceDependencies\":[{\"required\":tru}]}";
        dial.getResourceService().putResource(ResourceDescriptorFactory.fromAnyUrl(app, encryptionService), malformed, EtagHeader.ANY, "user", false);
        Response read = sendAs(HttpMethod.GET, "/v1/" + app, "", "user");
        assertEquals(400, read.status(), read::body);
        assertEquals("Provided payload do not match required schema", read.body(), "a malformed stored record cannot become an application");
        AtomicInteger invoked = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(PORT, request -> {
            invoked.incrementAndGet();
            return completion();
        })) {
            Response call = sendAs(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", CHAT, "user");
            assertEquals(500, call.status(), call::body);
            assertTrue(call.body().startsWith("Failed to process deployment: " + app), call::body);
        }
        assertEquals(0, invoked.get());
        assertEquals(malformed, readStoredBlob(app), "a failed read must not rewrite the stored bytes");

        String broken = "{\"resource_dependencies\":[{\"required\":tru}]}";
        Response userWrite = sendAs(HttpMethod.PUT, "/v1/applications/" + bucketOf("user") + "/broken", broken, "user");
        assertEquals(400, userWrite.status(), userWrite::body);
        assertEquals("Provided payload do not match required schema", userWrite.body());
        for (Response response : List.of(sendAs(HttpMethod.PUT, "/v1/applications/platform/broken", broken, "admin"),
                sendAs(HttpMethod.POST, "/v1/admin/apply", broken, "admin"))) {
            assertEquals(400, response.status(), response::body);
            assertEquals("Invalid JSON at line 1, column 39", response.body());
        }
    }

    private Path loadConfigFile(String json) throws Exception {
        Path file = configDirectory.resolve("ignored-required-config.json");
        Files.writeString(file, json);
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        if (fileStore == null) {
            JsonObject settings = new JsonObject().put("files", new JsonArray().add(file.toString())).put("reload", 60000L);
            fileStore = new FileConfigStore(dial.getProxy().getVertx(), settings, apiKeyStore, PluginRegistry.EMPTY, List.of());
            Field field = MergedConfigStore.class.getDeclaredField("fileConfigStore");
            field.setAccessible(true);
            field.set(store, fileStore);
        }
        store.reload();
        return file;
    }

    private JsonObject readConfigApplication(String name) {
        Response response = sendAs(HttpMethod.GET, "/v1/admin/config/file/applications/" + name, "", "admin");
        verify(response, 200);
        return new JsonObject(response.body());
    }

    private void approve(String app, JsonObject reviewed) {
        JsonArray resources = new JsonArray();
        for (Object value : reviewed.getJsonArray("resource_dependencies")) {
            JsonObject entry = (JsonObject) value;
            resources.add(new JsonObject().put("url", entry.getJsonObject("target").getString("url")).put("access", entry.getJsonArray("access")));
        }
        verify(sendAs(HttpMethod.POST, "/v1/admin-consent/" + deploymentId(app), new JsonObject().put("resources", resources).encode(), "admin"), 200);
    }

    private static void assertDiscarded(JsonObject application, String target) {
        assertDiscarded(application, target, Set.of("READ", "WRITE"));
    }

    private static void assertDiscarded(JsonObject application, String target, Set<String> access) {
        assertNoRequired(application);
        JsonArray entries = application.getJsonArray("resource_dependencies");
        assertEquals(1, entries.size(), application::encode);
        JsonObject entry = entries.getJsonObject(0);
        assertEquals(target, entry.getJsonObject("target").getString("url"));
        assertEquals(access, Set.copyOf(entry.getJsonArray("access").getList()));
        assertFalse(entry.getBoolean("delegate", false));
    }

    private static void assertStableApplicationFields(JsonObject before, JsonObject after) {
        JsonObject stableBefore = before.copy();
        JsonObject stableAfter = after.copy();
        for (String field : List.of("updated_at", "updatedAt")) {
            stableBefore.remove(field);
            stableAfter.remove(field);
        }
        assertEquals(stableBefore, stableAfter, "every other returned field must be preserved");
    }
}
