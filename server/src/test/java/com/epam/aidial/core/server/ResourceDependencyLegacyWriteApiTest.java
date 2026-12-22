package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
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

/** Actual application/config writes and old-record reads; no model-only boundary substitutions. */
class ResourceDependencyLegacyWriteApiTest extends ResourceDependencyLegacySupport {

    @Test
    void testLegacyDependencyWriteParity() {
        for (String author : List.of("user", "admin")) {
            String appBucket = author.equals("user") ? bucketOf(author) : "public";
            Coverage coverage = author.equals("user") ? Coverage.USER : Coverage.ADMIN;
            for (String target : List.of("*", REPORTS)) {
                JsonObject baseline = null;
                JsonObject approvalBaseline = null;
                String app = "applications/" + appBucket + "/custom-" + (target.equals("*") ? "star" : "reports");
                for (Row row : rows().stream().filter(candidate -> candidate.target().equals(target)).toList()) {
                    verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(row.buildEntry(false), false), author), 200);
                    JsonObject read = readApplication(app, author);
                    assertDiscarded(read, row);
                    if (baseline == null) {
                        baseline = read;
                        if (coverage == Coverage.ADMIN) {
                            approve(app);
                        } else {
                            consent(app, row.target(), "[\"read\",\"write\"]", author);
                        }
                    } else {
                        assertEquals(baseline, read, row.id() + ": all other application fields");
                    }
                    if (coverage == Coverage.ADMIN) {
                        Response approval = sendAs(HttpMethod.GET, "/v1/admin-consent/" + app, "", "admin");
                        verify(approval, 200);
                        JsonObject currentApproval = new JsonObject(approval.body());
                        assertTrue(currentApproval.getBoolean("consented"));
                        if (approvalBaseline == null) {
                            approvalBaseline = currentApproval;
                        } else {
                            assertEquals(approvalBaseline, currentApproval, row.id() + ": complete approval snapshot must survive");
                        }
                    }
                    assertStatus(statusOf(app, author).getJsonObject("resourceConsentStatus"), row, coverage == Coverage.ADMIN,
                            coverage == Coverage.USER ? Set.of("READ", "WRITE") : Set.of(), Set.of("READ", "WRITE"));
                    assertFalse(readStoredBlob(app).contains("\"required\""), row.id());
                    String callerBucket = bucketOf(author);
                    String file = "/v1/files/" + callerBucket + "/reports/first.txt";
                    String foreignCaller = author.equals("user") ? "admin" : "user";
                    String foreign = "/v1/files/" + bucketOf(foreignCaller) + "/private.txt";
                    createFile(file, author);
                    createFile(foreign, foreignCaller);
                    invoke(app, author, key -> {
                        assertGrant(key, row, callerBucket, coverage);
                        verify(readWithKey(file, key), 200, "original");
                        verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
                        assertPlain(readWithKey(foreign, key));
                    });
                }
            }
        }
    }

    @Test
    void testLegacyPlatformDependencyWriteParity() {
        for (Row row : rows()) {
            for (boolean camel : List.of(false, true)) {
                String app = putApplication("platform-" + row.id() + "-" + camel,
                        buildApplication(new Row(row.number(), row.target(), 0).buildEntry(camel), camel), "admin", "platform");
                JsonObject baseline = readApplication(app, "admin");
                assertDiscarded(baseline, row);
                approve(app, baseline);
                String approvalBaseline = readApprovalSnapshot(app);
                verify(sendAs(HttpMethod.PUT, "/v1/" + app, buildApplication(row.buildEntry(camel), camel), "admin"), 200);
                JsonObject rewritten = readApplication(app, "admin");
                assertDiscarded(rewritten, row);
                assertStableApplicationFields(baseline, rewritten, row.id());
                assertEquals(approvalBaseline, readApprovalSnapshot(app), row.id() + ": complete approval snapshot");
                assertFalse(readStoredBlob(app).contains("\"required\""));
                assertStatus(statusOf(app, "user").getJsonObject("resourceConsentStatus"), row, true, Set.of(), Set.of("READ", "WRITE"));
                assertCoveredResourceAccess(app, row, Coverage.ADMIN);
            }
        }
    }

    @Test
    void testLegacyDependencyApplyParity() {
        for (boolean precheck : List.of(true, false)) {
            for (Row row : rows()) {
                for (boolean camel : List.of(false, true)) {
                    String app = "applications/platform/apply-" + row.id() + "-" + precheck + "-" + camel;
                    Response response = sendAs(HttpMethod.POST, "/v1/admin/apply",
                            buildManifest(app, buildApplication(new Row(row.number(), row.target(), 0).buildEntry(camel), camel), precheck), "admin");
                    verify(response, 200);
                    JsonObject body = new JsonObject(response.body());
                    assertEquals(1, body.getInteger("applied"));
                    assertEquals(0, body.getInteger("failed"));
                    assertEquals("APPLIED", body.getJsonArray("results").getJsonObject(0).getString("status"));
                    JsonObject baseline = readApplication(app, "admin");
                    assertDiscarded(baseline, row);
                    approve(app, baseline);
                    String approvalBaseline = readApprovalSnapshot(app);
                    Response reapplied = sendAs(HttpMethod.POST, "/v1/admin/apply",
                            buildManifest(app, buildApplication(row.buildEntry(camel), camel), precheck), "admin");
                    assertManifestResult(reapplied, 200, "APPLIED", null);
                    JsonObject rewritten = readApplication(app, "admin");
                    assertDiscarded(rewritten, row);
                    assertStableApplicationFields(baseline, rewritten, row.id() + ": precheck=" + precheck);
                    assertEquals(approvalBaseline, readApprovalSnapshot(app), row.id() + ": complete approval snapshot");
                    assertFalse(readStoredBlob(app).contains("\"required\""));
                    assertStatus(statusOf(app, "user").getJsonObject("resourceConsentStatus"), row, true, Set.of(), Set.of("READ", "WRITE"));
                    assertCoveredResourceAccess(app, row, Coverage.ADMIN);
                }
            }
        }
    }

    @Test
    void testLegacyDependencyValidateParity() {
        for (Row row : rows()) {
            for (boolean camel : List.of(false, true)) {
                String app = "applications/platform/validate-" + row.id() + "-" + camel;
                Response response = sendAs(HttpMethod.POST, "/v1/admin/validate",
                        buildManifest(app, buildApplication(row.buildEntry(camel), camel), true), "admin");
                verify(response, 200);
                JsonObject body = new JsonObject(response.body());
                assertEquals(1, body.getInteger("valid"));
                assertEquals(0, body.getInteger("failed"));
                assertEquals("VALID", body.getJsonArray("results").getJsonObject(0).getString("status"));
                verify(sendAs(HttpMethod.GET, "/v1/" + app, "", "admin"), 404);
                assertNull(readStoredBlob(app), "validate must not persist " + row.id());

                verify(sendAs(HttpMethod.PUT, "/v1/" + app,
                        buildApplication(new Row(row.number(), row.target(), 0).buildEntry(camel), camel), "admin"), 200);
                JsonObject existing = readApplication(app, "admin");
                approve(app, existing);
                String storedBefore = readStoredBlob(app);
                String approvalBefore = readApprovalSnapshot(app);
                Response existingValidation = sendAs(HttpMethod.POST, "/v1/admin/validate",
                        buildManifest(app, buildApplication(row.buildEntry(camel), camel), true), "admin");
                assertManifestResult(existingValidation, 200, "VALID", null);
                assertEquals(storedBefore, readStoredBlob(app), row.id() + ": validate must not mutate existing bytes");
                assertEquals(approvalBefore, readApprovalSnapshot(app), row.id() + ": validate must not mutate approval");
            }
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testLegacyDependencyMigrateParity() throws Exception {
        String original;
        try (var input = getClass().getClassLoader().getResourceAsStream(CONFIG)) {
            assertNotNull(input);
            original = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonObject originalConfig = new JsonObject(original);
        for (String name : originalConfig.getJsonObject("applications").fieldNames()) {
            originalConfig.getJsonObject("applications").getJsonObject(name)
                    .put("reference", "00000000-0000-0000-0000-000000000001")
                    .put("display_version", "1.0")
                    .put("intro", new JsonObject().put("en", "Preserved introduction").put("fr", "Introduction"))
                    .put("viewer_url", "https://example.com/viewer")
                    .put("editor_url", "https://example.com/editor")
                    .put("description_keywords", new JsonArray().add("legacy").add("migration"));
        }
        original = originalConfig.encode();
        JsonObject absentConfig = new JsonObject(original);
        JsonObject applications = absentConfig.getJsonObject("applications");
        for (String name : applications.fieldNames()) {
            JsonObject application = applications.getJsonObject(name);
            JsonArray entries = application.getJsonArray("resource_dependencies", application.getJsonArray("resourceDependencies"));
            entries.getJsonObject(0).remove("required");
        }
        loadOriginalConfig(original);
        Map<String, JsonObject> configuredBaselines = new LinkedHashMap<>();
        Map<String, String> approvalBaselines = new LinkedHashMap<>();
        Map<String, String> migratedBlobs = new LinkedHashMap<>();
        String callerBucket = bucketOf("user");
        String file = "/v1/files/" + callerBucket + "/reports/first.txt";
        createFile(file, "user");
        for (Row row : rows()) {
            for (String spelling : List.of("snake", "camel")) {
                String name = spelling + "-" + row.id();
                Response configured = sendAs(HttpMethod.GET, "/v1/admin/config/file/applications/" + name, "", "admin");
                verify(configured, 200);
                JsonObject baseline = new JsonObject(configured.body());
                configuredBaselines.put(name, baseline);
                invoke(name, "user", key -> {
                    assertGrant(key, row, callerBucket, Coverage.NONE);
                    assertCoded(readWithKey(file, key), name);
                });
                approve(name, baseline);
                approvalBaselines.put(name, readApprovalSnapshot(name));
            }
        }
        assertEquals(original, Files.readString(legacyConfigDirectory.resolve("legacy-dependency-removal-original-config.json")),
                "original config GET/calls/approval must not rewrite file bytes");
        loadOriginalConfig(absentConfig.encode());
        for (Row row : rows()) {
            for (String spelling : List.of("snake", "camel")) {
                String name = spelling + "-" + row.id();
                Response configured = sendAs(HttpMethod.GET, "/v1/admin/config/file/applications/" + name, "", "admin");
                verify(configured, 200);
                JsonObject current = new JsonObject(configured.body());
                assertDiscarded(current, row);
                assertEquals(configuredBaselines.get(name), current, name + ": all config-file fields");
                configuredBaselines.put(name, current);
                assertEquals(approvalBaselines.get(name), readApprovalSnapshot(name), name + ": legacy-only reload preserves approval");
                assertNull(readStoredBlob("applications/platform/" + name), name + ": original config load does not persist");
            }
        }
        assertEquals(absentConfig.encode(), Files.readString(legacyConfigDirectory.resolve("legacy-dependency-removal-original-config.json")),
                "config GET/approval reads must not rewrite file bytes");
        loadOriginalConfig(original);
        for (boolean dryRun : List.of(true, false)) {
            Response response = sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate",
                    "{\"types\":[\"applications\"],\"dryRun\":" + dryRun + "}", "admin");
            verify(response, 200);
            JsonArray results = new JsonObject(response.body()).getJsonArray("results");
            for (Row row : rows()) {
                for (String spelling : List.of("snake", "camel")) {
                    String name = spelling + "-" + row.id();
                    String app = "applications/platform/" + name;
                    JsonObject migrated = results.stream().map(JsonObject.class::cast)
                            .filter(result -> app.equals(result.getString("resourceUrl"))).findFirst().orElseThrow();
                    assertEquals(dryRun ? "would_migrate" : "migrated", migrated.getString("status"), row.id());
                    assertEquals(approvalBaselines.get(name), readApprovalSnapshot(app), name + ": pre-existing approval survives migration");
                    if (dryRun) {
                        assertNull(readStoredBlob(app), "dry run cannot rewrite " + app);
                    } else {
                        JsonObject read = readApplication(app, "admin");
                        assertDiscarded(read, row);
                        JsonObject expected = configuredBaselines.get(name).copy();
                        assertNull(expected.getValue("author"), name + ": configured baseline has no author");
                        expected.put("author", "admin user");
                        assertEquals("admin user", read.getString("author"), name + ": migration defaults the application author");
                        assertEquals(name, read.getString("name"), name + ": platform API projects the short name");
                        assertEquals("valid", read.getString("status"), name + ": platform API status");
                        assertEquals("00000000-0000-0000-0000-000000000001", read.getString("reference"),
                                name + ": migration preserves the configured reference");
                        assertNull(read.getValue("created_at"), name + ": platform API does not overlay storage creation time");
                        assertNull(read.getValue("updated_at"), name + ": platform API does not overlay storage update time");
                        if (Boolean.getBoolean("legacyDependencyRemoval.negativeControl")
                                || Boolean.parseBoolean(System.getenv("LEGACY_DEPENDENCY_REMOVAL_NEGATIVE_CONTROL"))) {
                            expected.put("description", "Deliberately wrong first-migration description");
                        }
                        assertEquals(expected, read, name + ": first migration preserves every application field");
                        String stored = readStoredBlob(app);
                        assertFalse(stored.contains("\"required\""));
                        JsonObject expectedStored = expected.copy().put("name", app);
                        assertEquals("valid", expectedStored.remove("status"), name + ": status belongs only to the API projection");
                        JsonObject storedApplication = new JsonObject(stored);
                        assertEquals(app, storedApplication.getString("name"), name + ": writer stores the canonical resource name");
                        assertEquals(expectedStored, storedApplication, name + ": first migration preserves every stored application field");
                        migratedBlobs.put(app, stored);
                        assertCoveredResourceAccess(app, row, Coverage.ADMIN);
                    }
                }
            }
        }
        for (boolean dryRun : List.of(true, false)) {
            Response repeated = sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate",
                    "{\"types\":[\"applications\"],\"dryRun\":" + dryRun + "}", "admin");
            verify(repeated, 200);
            JsonArray results = new JsonObject(repeated.body()).getJsonArray("results");
            for (Map.Entry<String, String> entry : migratedBlobs.entrySet()) {
                String app = entry.getKey();
                JsonObject result = results.stream().map(JsonObject.class::cast)
                        .filter(item -> app.equals(item.getString("resourceUrl"))).findFirst().orElseThrow();
                assertEquals(dryRun ? "would_skip" : "skipped", result.getString("status"), result::encode);
                assertEquals("already in blob", result.getString("reason"), result::encode);
                assertEquals(entry.getValue(), readStoredBlob(app), app + ": retry preserves every stored field and byte");
                assertEquals(approvalBaselines.get(deploymentId(app)), readApprovalSnapshot(app), app + ": retry preserves complete approval");
            }
        }
        assertEquals(original, Files.readString(legacyConfigDirectory.resolve("legacy-dependency-removal-original-config.json")));
    }

    @Test
    void testLegacyStoredDependencyReadRewriteParity() {
        String callerBucket = bucketOf("user");
        String file = "/v1/files/" + callerBucket + "/reports/first.txt";
        createFile(file, "user");
        for (String author : List.of("user", "admin")) {
            String appBucket = author.equals("user") ? callerBucket : "public";
            Coverage coverage = author.equals("user") ? Coverage.USER : Coverage.ADMIN;
            for (Row row : rows()) {
                for (boolean camel : List.of(false, true)) {
                    String app = putApplication("stored-" + row.id() + "-" + camel,
                            buildApplication(row.buildEntry(camel), camel), author, appBucket);
                    var descriptor = ResourceDescriptorFactory.fromAnyUrl(app, encryptionService);
                    JsonObject originalRecord = new JsonObject(readStoredBlob(app));
                    assertEquals(app, originalRecord.getString("name"));
                    assertNotNull(originalRecord.getString("reference"));
                    originalRecord.remove("resource_dependencies");
                    originalRecord.put(camel ? "resourceDependencies" : "resource_dependencies", new JsonArray().add(new JsonObject(row.buildEntry(camel))));
                    String original = originalRecord.encode();
                    dial.getResourceService().putResource(descriptor, original, EtagHeader.ANY, author, false);
                    JsonObject read = readApplication(app, author);
                    assertDiscarded(read, row);
                    assertEquals(original, readStoredBlob(app), "GET preserves bytes " + row.id());
                    invoke(app, "user", key -> {
                        assertGrant(key, row, callerBucket, Coverage.NONE);
                        assertCoded(readWithKey(file, key), app);
                    });
                    assertEquals(original, readStoredBlob(app), "call preserves bytes " + row.id());
                    JsonObject approvalBaseline = null;
                    if (coverage == Coverage.ADMIN) {
                        approve(app);
                        Response approval = sendAs(HttpMethod.GET, "/v1/admin-consent/" + app, "", "admin");
                        verify(approval, 200);
                        approvalBaseline = new JsonObject(approval.body());
                        assertTrue(approvalBaseline.getBoolean("consented"));
                    } else {
                        consent(app, row.target(), "[\"read\",\"write\"]", "user");
                    }
                    assertCoveredResourceAccess(app, row, coverage);
                    assertEquals(original, readStoredBlob(app), "covered call also preserves bytes " + row.id());
                    verify(sendAs(HttpMethod.PUT, "/v1/" + app, read.encode(), author), 200);
                    String rewritten = readStoredBlob(app);
                    assertNotNull(rewritten);
                    assertFalse(rewritten.contains("\"required\""));
                    JsonObject rewrittenRead = readApplication(app, author);
                    Long updatedBefore = read.getLong("updated_at", read.getLong("updatedAt"));
                    Long updatedAfter = rewrittenRead.getLong("updated_at", rewrittenRead.getLong("updatedAt"));
                    assertNotNull(updatedBefore, row.id() + ": timestamp before rewrite");
                    assertNotNull(updatedAfter, row.id() + ": timestamp after rewrite");
                    assertTrue(updatedAfter >= updatedBefore, row.id() + ": rewrite timestamp must not decrease");
                    JsonObject preservedBefore = read.copy();
                    JsonObject preservedAfter = rewrittenRead.copy();
                    for (String field : List.of("updated_at", "updatedAt")) {
                        preservedBefore.remove(field);
                        preservedAfter.remove(field);
                    }
                    assertEquals(preservedBefore, preservedAfter, "rewrite preserves all other returned fields");
                    assertStatus(statusOf(app, "user").getJsonObject("resourceConsentStatus"), row, coverage == Coverage.ADMIN,
                            coverage == Coverage.USER ? Set.of("READ", "WRITE") : Set.of(), Set.of("READ", "WRITE"));
                    if (coverage == Coverage.ADMIN) {
                        Response approval = sendAs(HttpMethod.GET, "/v1/admin-consent/" + app, "", "admin");
                        verify(approval, 200);
                        JsonObject currentApproval = new JsonObject(approval.body());
                        assertTrue(currentApproval.getBoolean("consented"));
                        assertEquals(approvalBaseline, currentApproval, row.id() + ": complete approval snapshot must survive rewrite");
                    }
                }
            }
        }
    }

    @Test
    void testReadOnlyDeploymentTargetsOnEveryWritePath() throws Exception {
        JsonObject freshApplications = new JsonObject();
        Map<String, String> freshErrors = new LinkedHashMap<>();
        String userBucket = bucketOf("user");
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (String group : List.of("applications", "toolsets")) {
                String target = group + "/public/coverage-target";
                String error = "WRITE is not a dependency right on " + group;
                for (boolean write : List.of(false, true)) {
                    String name = "read-only-" + group + "-" + variant + "-" + write;
                    JsonObject entry = new JsonObject(new Row(9, target, variant).buildEntry(false))
                            .put("access", new JsonArray().add(write ? "write" : "read"));
                    String body = buildApplication(entry.encode(), false);
                    freshApplications.put("migrate-" + name, new JsonObject(body));
                    freshErrors.put("applications/platform/migrate-" + name, write ? error : "");
                    for (String author : List.of("user", "admin")) {
                        String app = "applications/" + (author.equals("user") ? userBucket : "platform") + "/" + name;
                        Response put = sendAs(HttpMethod.PUT, "/v1/" + app, body, author);
                        verify(put, write ? 400 : 200);
                        if (write) {
                            assertTrue(put.body().startsWith("Invalid resource dependencies"), put::body);
                            assertTrue(put.body().contains(error), put::body);
                            assertNull(readStoredBlob(app), app);
                        } else {
                            assertFalse(readStoredBlob(app).contains("\"required\""), app);
                        }
                    }
                    // Separate IDs keep a successful READ control from making a rejected write look persisted.
                    String manifestApp = "applications/platform/manifest-" + name;
                    for (boolean precheck : List.of(true, false)) {
                        Response applied = sendAs(HttpMethod.POST, "/v1/admin/apply", buildManifest(manifestApp, body, precheck), "admin");
                        assertManifestResult(applied, write && precheck ? 422 : 200, write ? "FAILED" : "APPLIED", write ? error : null);
                    }
                    Response validate = sendAs(HttpMethod.POST, "/v1/admin/validate", buildManifest(manifestApp, body, true), "admin");
                    assertManifestResult(validate, write ? 422 : 200, write ? "FAILED" : "VALID", write ? error : null);
                    if (write) {
                        assertNull(readStoredBlob(manifestApp), manifestApp);
                    }
                }
            }
        }
        // Migration sees fresh IDs: it must validate these entries, not skip the PUT controls above.
        loadOriginalConfig(buildOriginalConfig(freshApplications));
        for (boolean dryRun : List.of(true, false)) {
            Response migrated = sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate",
                    "{\"types\":[\"applications\"],\"dryRun\":" + dryRun + "}", "admin");
            verify(migrated, 200);
            JsonArray results = new JsonObject(migrated.body()).getJsonArray("results");
            assertEquals(freshErrors.size(), results.size());
            for (Map.Entry<String, String> entry : freshErrors.entrySet()) {
                String app = entry.getKey();
                boolean write = !entry.getValue().isEmpty();
                JsonObject result = results.stream().map(JsonObject.class::cast)
                        .filter(item -> app.equals(item.getString("resourceUrl"))).findFirst().orElseThrow();
                assertEquals(write ? (dryRun ? "would_fail" : "failed") : (dryRun ? "would_migrate" : "migrated"),
                        result.getString("status"), result::encode);
                if (write) {
                    assertTrue(result.getString("reason").startsWith("Invalid resource dependencies"), result::encode);
                    assertTrue(result.getString("reason").contains(entry.getValue()), result::encode);
                }
                if (dryRun || write) {
                    assertNull(readStoredBlob(app), app);
                } else {
                    assertFalse(readStoredBlob(app).contains("\"required\""), app);
                }
            }
        }
    }

    private static void assertManifestResult(Response response, int httpStatus, String status, String error) {
        assertEquals(httpStatus, response.status(), response::body);
        JsonObject body = new JsonObject(response.body());
        JsonObject result = body.getJsonArray("results").getJsonObject(0);
        assertEquals(1, body.getJsonArray("results").size(), response::body);
        assertEquals(status, result.getString("status"), response::body);
        if (error != null) {
            assertEquals(1, body.getInteger("failed"), response::body);
            assertTrue(result.getString("error").startsWith("Invalid resource dependencies"), response::body);
            assertTrue(result.getString("error").contains(error), response::body);
        } else {
            assertEquals(0, body.getInteger("failed"), response::body);
            assertEquals(1, body.getInteger(status.equals("VALID") ? "valid" : "applied"), response::body);
        }
    }

    @Test
    void testDependencyShapeViolationsOnEveryWritePath() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (JsonArray entries : buildInvalidSections(variant)) {
                String body = buildApplication(entries.encode().substring(1, entries.encode().length() - 1), false);
                assertEquals(400, sendAs(HttpMethod.PUT, "/v1/applications/" + bucketOf("user") + "/invalid", body, "user").status());
                assertEquals(400, sendAs(HttpMethod.PUT, "/v1/applications/platform/invalid", body, "admin").status());
                for (boolean precheck : List.of(true, false)) {
                    Response response = sendAs(HttpMethod.POST, "/v1/admin/apply", buildManifest("applications/platform/invalid", body, precheck), "admin");
                    verify(response, precheck ? 422 : 200);
                    assertEquals("FAILED", new JsonObject(response.body()).getJsonArray("results").getJsonObject(0).getString("status"));
                }
                Response validate = sendAs(HttpMethod.POST, "/v1/admin/validate", buildManifest("applications/platform/invalid", body, true), "admin");
                verify(validate, 422);
                assertEquals("FAILED", new JsonObject(validate.body()).getJsonArray("results").getJsonObject(0).getString("status"));
                assertNull(readStoredBlob("applications/platform/invalid"));
            }
        }
    }

    @Test
    void testEntryLimitReportsOnlyTheCap() {
        for (int variant = 0; variant < VALUES.size(); variant++) {
            JsonArray entries = new JsonArray();
            for (int i = 0; i < 101; i++) {
                entries.add(new JsonObject(new Row(9, REPORTS, variant).buildEntry(false)).put("kind", "wrong").put("link_id", " "));
            }
            String section = entries.encode();
            String body = buildApplication(section.substring(1, section.length() - 1), false);
            for (String author : List.of("user", "admin")) {
                String appBucket = author.equals("user") ? bucketOf("user") : "platform";
                Response response = sendAs(HttpMethod.PUT, "/v1/applications/" + appBucket + "/cap", body, author);
                verify(response, 400);
                assertTrue(response.body().contains("the section exceeds 100 entries"), response::body);
                assertFalse(response.body().contains("kind must be"), "over-cap is reported alone");
                assertFalse(response.body().contains("linkId is required"), "over-cap is reported alone");
            }
        }
    }

    @Test
    void testInvalidOriginalConfigMigrateDryAndWrite() throws Exception {
        // These are original file inputs. File applications skip list validation; migration must still validate writes.
        JsonObject applications = new JsonObject();
        List<String> rejectedIds = new ArrayList<>();
        List<String> parseRejected = new ArrayList<>();
        int id = 0;
        for (int variant = 0; variant < VALUES.size(); variant++) {
            for (JsonArray entries : buildInvalidSections(variant)) {
                String name = "invalid-" + id++;
                String body = buildApplication(entries.encode().substring(1, entries.encode().length() - 1), false);
                // Invalid enum values cannot enter a Config; check them separately at the original-file parse boundary.
                if (entries.encode().contains("bogus")) {
                    parseRejected.add(buildOriginalConfig(new JsonObject().put(name, new JsonObject(body))));
                } else {
                    applications.put(name, new JsonObject(body));
                    rejectedIds.add("applications/platform/" + name);
                }
            }
        }
        for (String json : parseRejected) {
            assertThrows(Exception.class, () -> loadOriginalConfig(json));
        }
        loadOriginalConfig(buildOriginalConfig(applications));
        for (boolean dryRun : List.of(true, false)) {
            Response response = sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate",
                    "{\"types\":[\"applications\"],\"dryRun\":" + dryRun + "}", "admin");
            verify(response, 200);
            JsonArray results = new JsonObject(response.body()).getJsonArray("results");
            assertEquals(rejectedIds.size(), results.size());
            for (String app : rejectedIds) {
                JsonObject result = results.stream().map(JsonObject.class::cast).filter(item -> app.equals(item.getString("resourceUrl")))
                        .findFirst().orElseThrow();
                assertEquals(dryRun ? "would_fail" : "failed", result.getString("status"), result::encode);
                assertTrue(result.getString("reason").contains("Invalid resource dependencies"), result::encode);
                assertNull(readStoredBlob(app), "invalid file application must never be persisted");
            }
        }
    }

    @Test
    void testMalformedOriginalFileAndStoredJsonRemainRejected() throws Exception {
        for (String malformed : List.of("{", "{\"applications\":{\"a\":{\"resourceDependencies\":[{\"required\":tru}]}}}")) {
            assertThrows(Exception.class, () -> loadOriginalConfig(malformed));
        }
        String userBucket = bucketOf("user");
        String app = "applications/" + userBucket + "/malformed-stored";
        String malformed = "{\"resourceDependencies\":[{\"required\":tru}]}";
        dial.getResourceService().putResource(ResourceDescriptorFactory.fromAnyUrl(app, encryptionService), malformed, EtagHeader.ANY, "user", false);
        Response read = sendAs(HttpMethod.GET, "/v1/" + app, "", "user");
        assertTrue(read.status() >= 400, "malformed stored JSON cannot become a valid application");
        AtomicInteger invoked = new AtomicInteger();
        try (TestWebServer server = new TestWebServer(PORT, request -> {
            invoked.incrementAndGet();
            return completion();
        })) {
            Response call = sendAs(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", CHAT, "user");
            assertTrue(call.status() >= 400, "malformed stored JSON must not start an application");
        }
        assertEquals(0, invoked.get());
        assertEquals(malformed, readStoredBlob(app), "a failed read cannot rewrite original bytes");
    }

    @Test
    void testMalformedJsonIsNotLegacyCompatibility() {
        for (String broken : List.of("{", "{\"resource_dependencies\":[}", "{\"resource_dependencies\":[{\"required\":tru}]}")) {
            verify(sendAs(HttpMethod.PUT, "/v1/applications/" + bucketOf("user") + "/broken", broken, "user"), 400);
            verify(sendAs(HttpMethod.PUT, "/v1/applications/platform/broken", broken, "admin"), 400);
            verify(sendAs(HttpMethod.POST, "/v1/admin/apply", broken, "admin"), 400);
            verify(sendAs(HttpMethod.POST, "/v1/admin/validate", broken, "admin"), 400);
            verify(sendAs(HttpMethod.POST, "/v1/admin/config/file/migrate", broken, "admin"), 400);
        }
    }

    @Test
    void testLegacyParityNegativeControl() {
        Row absent = rows().getFirst();
        String app = putApplication("negative-control", buildApplication(absent.buildEntry(false), false), "admin", "platform");
        JsonObject entry = readApplication(app, "admin").getJsonArray("resource_dependencies").getJsonObject(0);
        // Opt in for the fail-first verification pass. The normal suite retains only the correct expectation.
        if (Boolean.getBoolean("legacyDependencyRemoval.negativeControl")
                || Boolean.parseBoolean(System.getenv("LEGACY_DEPENDENCY_REMOVAL_NEGATIVE_CONTROL"))) {
            assertTrue(entry.containsKey("required"), "deliberately wrong absent-baseline expectation: instrument must fail");
        } else {
            assertFalse(entry.containsKey("required"));
        }
    }

    static String buildManifest(String app, String body, boolean precheck) {
        return new JsonObject().put("precheck", precheck).put("manifests", new JsonArray().add(new JsonObject()
                .put("kind", "Application").put("name", app).put("spec", new JsonObject(body)))).encode();
    }

    private void assertCoveredResourceAccess(String app, Row row, Coverage coverage) {
        String callerBucket = bucketOf("user");
        String file = "/v1/files/" + callerBucket + "/reports/first.txt";
        String outside = "/v1/files/" + callerBucket + "/outside.txt";
        String foreign = "/v1/files/" + bucketOf("admin") + "/private.txt";
        createFile(file, "user");
        createFile(outside, "user");
        createFile(foreign, "admin");
        invoke(app, "user", key -> {
            assertGrant(key, row, callerBucket, coverage);
            verify(readWithKey(file, key), 200, "original");
            verify(upload(HttpMethod.PUT, file, null, "original", "api-key", key), 200);
            if (row.isStar()) {
                verify(readWithKey(outside, key), 200, "original");
            } else {
                verify(readWithKey(outside, key), 403);
            }
            assertPlain(readWithKey(foreign, key));
        });
    }

    static List<JsonArray> buildInvalidSections(int variant) {
        JsonObject valid = new JsonObject(new Row(9, REPORTS, variant).buildEntry(false));
        List<JsonArray> sections = new ArrayList<>();
        sections.add(new JsonArray().addNull());
        for (Map.Entry<String, Object> field : Map.<String, Object>of("kind", "wrong", "link_id", " ", "access", new JsonArray(),
                "target", new JsonObject().put("url", "users/bob/files/f/")).entrySet()) {
            sections.add(new JsonArray().add(valid.copy().put(field.getKey(), field.getValue())));
        }
        sections.add(new JsonArray().add(valid.copy().putNull("kind")));
        sections.add(new JsonArray().add(valid.copy().putNull("link_id")));
        sections.add(new JsonArray().add(valid.copy().putNull("target")));
        sections.add(new JsonArray().add(valid.copy().putNull("access")));
        sections.add(new JsonArray().add(valid.copy()).add(valid.copy()));
        for (String url : List.of("", " ", " files/public/f/", "files/public/f/ ", "files/{current-user}/%GG", "files/public",
                "files/public/{current-user}/f", "unknown/public/f", "applications/{current-user}/x", "toolsets/{current-user}/x",
                "files/public/*/", "files/public/%7Bcurrent-user%7D/", "files/public/../f", "files/public/./f", "files/public//f")) {
            sections.add(new JsonArray().add(valid.copy().put("target", new JsonObject().put("url", url))));
        }
        for (JsonArray access : List.of(new JsonArray().add("share"), new JsonArray().add("bogus"))) {
            sections.add(new JsonArray().add(valid.copy().put("access", access)));
        }
        JsonObject star = new JsonObject(new Row(1, "*", variant).buildEntry(false));
        sections.add(new JsonArray().add(star).add(star.copy().put("link_id", "second")));
        JsonArray tooMany = new JsonArray();
        for (int i = 0; i < 101; i++) {
            tooMany.add(valid.copy().put("link_id", "entry-" + i));
        }
        sections.add(tooMany);
        return sections;
    }
}
