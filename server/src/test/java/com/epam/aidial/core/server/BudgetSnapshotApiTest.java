package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code GET /v1/admin/spending-limits} (spec: budget-snapshot). In the config, mode is {@code off}, the file key {@code imf-file-secret}
 * has an id and is bound to {@code IMF/apps}, and the file key {@code proxyKey1} has no id.
 */
class BudgetSnapshotApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/key-budget-binding.json";
    private static final String PATH = "/v1/admin/spending-limits";
    private static final String ALICE = """
            [ { "source": "sub", "function": "EQUAL", "targets": ["alice"] } ]""";
    private static final String EVERYONE = """
            [ { "source": "sub", "function": "TRUE" } ]""";
    private static final String BUDGET = """
            { "priority": 10, "kind": "budget", "quantity": "cost", "object": %s, "per": ["subject"], "cost": %s }""";
    private static final String CAP = """
            { "kind": "cap", "quantity": "cost", "object": "*", "per": [], "cost": { "day": 100 } %s }""";
    private static final Set<String> BUDGET_FIELDS = Set.of("id", "kind", "origin", "costObject", "policy", "keyId", "displayName", "priority",
            "quantity", "objects", "per", "limits", "subject", "attachedTo", "expiresAt", "updatedAt");

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("access", new JsonObject().put("budgetReader", rolesRule("budget-reader")));
    }

    private static JsonObject rolesRule(String role) {
        return new JsonObject().put("rules", new JsonArray().add(
                new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add(role))));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testNothingConfigured() {
        JsonNode snapshot = snapshot();

        assertEquals(1, snapshot.get("formatVersion").asInt());
        assertTrue(snapshot.get("budgets").isEmpty());
        assertTrue(snapshot.get("packages").isEmpty());
        assertEquals("{\"budgets\":0,\"caps\":0,\"packages\":0,\"fileKeysWithoutId\":1,\"skippedRecords\":0}", snapshot.get("counts").toString());
        assertEquals("{\"mode\":\"off\",\"defaultCostObject\":\"ORG\"}", snapshot.get("spendingLimits").toString());
        assertEquals("{\"timezone\":\"UTC\",\"weekStartDay\":\"Mon\",\"resetTime\":\"00:00\"}", snapshot.get("resetSchedule").toString());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testAssignedBudgetIsListedAndAnEditIsVisibleAtOnce() {
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 10, \"month\": 200 }"));
        assign("projA/eng-alice", "project", ALICE, "");
        String builtAt = snapshot().get("configBuiltAt").asText();

        JsonNode budget = budget(snapshot(), "projA/eng-alice");
        assertEquals("budget", budget.get("kind").asText());
        assertEquals("assignment", budget.get("origin").asText());
        assertEquals("projA", budget.get("costObject").asText());
        assertEquals("project", budget.get("policy").asText());
        assertTrue(budget.get("keyId").isNull());
        assertEquals("projA/eng-alice", budget.get("displayName").asText());
        assertEquals(10, budget.get("priority").asInt());
        assertEquals("cost", budget.get("quantity").asText());
        assertEquals("[\"subject\"]", budget.get("per").toString());
        assertEquals("{\"day\":10,\"month\":200}", budget.get("limits").toString());
        assertEquals("[{\"source\":\"sub\",\"function\":\"EQUAL\",\"targets\":[\"alice\"]}]", budget.get("subject").toString());

        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 10, \"month\": 300 }"));

        JsonNode edited = snapshot();
        assertEquals("{\"day\":10,\"month\":300}", budget(edited, "projA/eng-alice").get("limits").toString());
        assertEquals(builtAt, edited.get("configBuiltAt").asText(), "a single edit does not move it");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testEveryFieldIsPresentAndTheOrderIsStable() {
        policy("monthly", BUDGET.formatted("\"*\"", "{ \"month\": 200 }"));
        assign("projB/b", "monthly", EVERYONE, "");
        assign("projA/a", "monthly", EVERYONE, "");
        policy("unscoped", CAP.formatted(", \"subject\": " + EVERYONE));

        JsonNode snapshot = snapshot();

        for (JsonNode budget : snapshot.get("budgets")) {
            Set<String> fields = new HashSet<>();
            budget.fieldNames().forEachRemaining(fields::add);
            assertEquals(BUDGET_FIELDS, fields);
        }
        JsonNode budget = budget(snapshot, "projA/a");
        assertEquals("{\"day\":null,\"month\":200}", budget.get("limits").toString());
        assertTrue(budget.get("expiresAt").isNull());
        assertEquals("[{\"source\":\"sub\",\"function\":\"TRUE\",\"targets\":null}]", budget.get("subject").toString());
        assertEquals(List.of("projA/a", "projB/b", "unscoped"), texts(snapshot.get("budgets"), "id"));
        JsonNode again = snapshot();
        assertEquals(snapshot.get("budgets"), again.get("budgets"));
        assertEquals(snapshot.get("packages"), again.get("packages"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSelfApplyingPolicyAndCaps() {
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 10 }"));
        assign("projA/eng-alice", "project", ALICE, "");
        policy("projA/team", BUDGET.formatted("\"*\"", "{ \"day\": 5 }").replace("\"per\"",
                "\"costObject\": \"projA\", \"subject\": " + EVERYONE + ", \"per\"").replace("\"priority\": 10", "\"priority\": 20"));
        policy("small-cap", CAP.formatted(""));
        assign("projA/hung", "small-cap", ALICE, ", \"attachedTo\": \"projA/eng-alice\"");
        policy("everywhere", CAP.formatted(", \"subject\": " + EVERYONE));

        JsonNode snapshot = snapshot();

        JsonNode team = budget(snapshot, "projA/team");
        assertEquals("policy", team.get("origin").asText());
        assertEquals("projA/team", team.get("policy").asText());
        assertEquals("cap", budget(snapshot, "projA/hung").get("kind").asText());
        assertEquals("projA/eng-alice", budget(snapshot, "projA/hung").get("attachedTo").asText());
        JsonNode everywhere = budget(snapshot, "everywhere");
        assertEquals("cap", everywhere.get("kind").asText());
        assertTrue(everywhere.get("costObject").isNull());
        assertTrue(everywhere.get("attachedTo").isNull());
        assertTrue(everywhere.get("priority").isNull());
        assertEquals(2, snapshot.get("counts").get("budgets").asInt());
        assertEquals(2, snapshot.get("counts").get("caps").asInt());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testCountsMatchTheLists() {
        putPackage("engineering", "\"weak\"");
        policy("project", BUDGET.formatted("\"@engineering\"", "{ \"day\": 10 }"));
        assign("projA/a", "project", ALICE, "");
        assign("projB/b", "project", ALICE, "");
        policy("everywhere", CAP.formatted(", \"subject\": " + EVERYONE));

        assertEquals("{\"budgets\":2,\"caps\":1,\"packages\":1,\"fileKeysWithoutId\":1,\"skippedRecords\":0}", snapshot().get("counts").toString());
    }

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void testExpiredBudgetIsListed() {
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 10 }"));
        String expiresAt = Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS).toString();
        assign("projA/ticket", "project", ALICE, ", \"expiresAt\": \"" + expiresAt + "\"");
        Thread.sleep(2100);

        assertEquals(expiresAt, budget(snapshot(), "projA/ticket").get("expiresAt").asText());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testKeyBudgetsAndNoSecrets() {
        policy("IMF/apps", BUDGET.formatted("\"*\"", "{ \"day\": 10 }"));
        verify(send(HttpMethod.PUT, "/v1/keys/platform/imf-app", null, """
                { "key": "imf-blob-secret", "project": "IMF", "role": "apps", "budget": { "policy": "IMF/apps", "costObject": "IMF" } }""",
                "authorization", "admin"), 200);

        Response response = read("authorization", "admin");
        JsonNode snapshot = json(response);

        JsonNode blobKey = budget(snapshot, "IMF/key:imf-app");
        assertEquals("key", blobKey.get("origin").asText());
        assertEquals("keys/platform/imf-app", blobKey.get("keyId").asText());
        assertFalse(blobKey.get("updatedAt").isNull());
        JsonNode fileKey = budget(snapshot, "IMF/key:imf-file");
        assertEquals("keys/platform/imf-file", fileKey.get("keyId").asText());
        assertTrue(fileKey.get("updatedAt").isNull(), "a key of a config file has no edit time");
        assertEquals(1, snapshot.get("counts").get("fileKeysWithoutId").asInt());
        for (String secret : List.of("imf-blob-secret", "imf-file-secret", "proxyKey1")) {
            assertFalse(response.body().contains(secret), secret);
        }

        verify(send(HttpMethod.DELETE, "/v1/policies/platform/IMF/apps", null, null, "authorization", "admin"), 204);

        assertTrue(snapshot().get("budgets").isEmpty(), "both budgets are withdrawn");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFileKeyMovedToTheApiIsListedOnce() {
        policy("IMF/apps", BUDGET.formatted("\"*\"", "{ \"day\": 10 }"));
        assertTrue(budget(snapshot(), "IMF/key:imf-file").get("updatedAt").isNull());

        verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"keys\"]}", "authorization", "admin"), 200);

        JsonNode moved = snapshot();
        assertEquals(List.of("IMF/key:imf-file"), texts(moved.get("budgets"), "id"));
        assertFalse(budget(moved, "IMF/key:imf-file").get("updatedAt").isNull());
        assertEquals(0, moved.get("counts").get("fileKeysWithoutId").asInt());
        verify(reload(), 200);
        assertEquals(moved.get("budgets"), snapshot().get("budgets"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPackagesAreListedApart() {
        putPackage("engineering", "\"weak\", \"strong\"");
        policy("packaged", BUDGET.formatted("[\"gpt-6-luna\", \"@engineering\"]", "{ \"day\": 10 }"));
        assign("projA/a", "packaged", ALICE, "");
        JsonNode before = snapshot();
        assertEquals("[\"@engineering\",\"gpt-6-luna\"]", budget(before, "projA/a").get("objects").toString());
        assertEquals("engineering", before.get("packages").get(0).get("name").asText());
        assertEquals("[\"strong\",\"weak\"]", before.get("packages").get(0).get("deployments").toString());

        putPackage("engineering", "\"weak\", \"strong\", \"medium\"");

        JsonNode after = snapshot();
        assertEquals("[\"medium\",\"strong\",\"weak\"]", after.get("packages").get(0).get("deployments").toString());
        assertTrue(time(after.get("packages").get(0)).isAfter(time(before.get("packages").get(0))));
        assertEquals(time(budget(before, "projA/a")), time(budget(after, "projA/a")));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testUpdatedAtFollowsTheLatestEditAndSurvivesRebuild() {
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 500 }"));
        assign("projA/a", "project", ALICE, "");
        JsonNode assigned = budget(snapshot(), "projA/a");

        Instant beforeEdit = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 600 }"));
        JsonNode edited = snapshot();
        assertTrue(time(budget(edited, "projA/a")).isAfter(time(assigned)));
        assertFalse(time(budget(edited, "projA/a")).isBefore(beforeEdit));

        verify(reload(), 200);
        JsonNode reloaded = snapshot();
        assertEquals(edited.get("budgets").toString(), reloaded.get("budgets").toString(), "the same text, amounts included");
        assertTrue(Instant.parse(reloaded.get("configBuiltAt").asText()).isAfter(Instant.parse(edited.get("configBuiltAt").asText())));

        verify(send(HttpMethod.POST, "/v1/admin/apply", null, """
                { "manifests": [ { "kind": "Policy", "name": "policies/platform/project", "spec": %s } ] }
                """.formatted(BUDGET.formatted("\"*\"", "{ \"day\": 700 }")), "authorization", "admin"), 200);
        JsonNode applied = budget(snapshot(), "projA/a");
        assertEquals("{\"day\":700,\"month\":null}", applied.get("limits").toString());
        assertTrue(time(applied).isAfter(time(budget(reloaded, "projA/a"))));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFailedRebuildKeepsTheLastGoodSnapshot() {
        policy("project", BUDGET.formatted("\"*\"", "{ \"day\": 10 }"));
        assign("projA/a", "project", ALICE, "");
        JsonNode before = snapshot();
        storeMalformedPolicy(dial);

        verify(reload(), 500);

        JsonNode after = snapshot();
        assertEquals(before.get("budgets"), after.get("budgets"));
        assertEquals(before.get("configBuiltAt"), after.get("configBuiltAt"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWindowRange() {
        JsonNode windows = snapshot().get("windows");

        YearMonth current = YearMonth.now(ZoneOffset.UTC);
        List<String> months = names(windows, "month");
        assertEquals(14, months.size());
        assertEquals(current.minusMonths(12).toString(), months.get(0));
        assertEquals(current.plusMonths(1).toString(), months.get(13));
        List<String> days = names(windows, "day");
        assertEquals(current.minusMonths(12).atDay(1).toString(), days.get(0));
        assertEquals(current.plusMonths(1).atEndOfMonth().toString(), days.get(days.size() - 1));
        assertEquals("day", windows.get(0).get("period").asText());
        assertEquals(current.minusMonths(12).atDay(1) + "T00:00:00Z", windows.get(0).get("start").asText());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWindowsFollowTheResetSchedule() {
        settings("{ \"rateLimitSchedule\": { \"timezone\": \"Europe/Warsaw\" } }");
        JsonNode warsaw = snapshot();
        assertEquals("Europe/Warsaw", warsaw.get("resetSchedule").get("timezone").asText());
        Set<Long> hours = new HashSet<>();
        JsonNode previous = null;
        for (JsonNode window : warsaw.get("windows")) {
            if (previous != null && previous.get("period").equals(window.get("period"))) {
                assertEquals(previous.get("end"), window.get("start"), "no gap and no overlap");
            }
            previous = window;
            if (window.get("period").asText().equals("day")) {
                Instant start = Instant.parse(window.get("start").asText());
                assertEquals(window.get("name").asText() + "T00:00", start.atZone(ZoneId.of("Europe/Warsaw")).toLocalDateTime().toString());
                hours.add(Duration.between(start, Instant.parse(window.get("end").asText())).toHours());
            }
        }
        assertEquals(Set.of(23L, 24L, 25L), hours);

        settings("{ \"rateLimitSchedule\": { \"timezone\": \"UTC\", \"resetTime\": \"06:00\" } }");
        for (JsonNode window : snapshot().get("windows")) {
            String day = window.get("period").asText().equals("day") ? window.get("name").asText() : window.get("name").asText() + "-01";
            assertEquals(day + "T06:00:00Z", window.get("start").asText());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testWhoMayRead() {
        verify(send(HttpMethod.PUT, "/v1/keys/platform/runner", null, """
                { "key": "runner-secret", "project": "ADAS", "role": "budget-reader" }""", "authorization", "admin"), 200);

        verify(read("api-key", "runner-secret"), 200);
        verify(read("authorization", "roles:budget-reader"), 200);
        verify(send(HttpMethod.GET, "/v1/admin/health/config", null, null, "api-key", "runner-secret"), 403);
        verify(send(HttpMethod.GET, "/v1/policies/platform/project", null, null, "api-key", "runner-secret"), 403);
        Response refused = read("authorization", "user");
        verify(refused, 403);
        assertEquals("Forbidden", refused.body());

        ApiKeyData application = new ApiKeyData();
        application.setExtractedClaims(createRolesClaims("budget-reader"));
        application.setSourceDeployment("testapp");
        application.setTraceId("trace-id");
        apiKeyStore.assignPerRequestApiKey(application);
        verify(read("api-key", application.getPerRequestKey()), 403);
    }

    /** The settings without {@code access.budgetReader}. */
    static class NoReaderRules extends ResourceBaseTest {

        @Test
        void testOnlyAdminsRead() {
            verify(send(HttpMethod.GET, PATH, null, null, "authorization", "roles:budget-reader"), 403);
            verify(send(HttpMethod.GET, PATH, null, null, "authorization", "admin"), 200);
        }
    }

    static class EmptyAdminRules extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject().put("admin", new JsonObject().put("rules", new JsonArray())));
        }

        @Test
        void testNobodyReads() {
            verify(send(HttpMethod.GET, PATH, null, null, "authorization", "admin"), 403);
            verify(send(HttpMethod.GET, PATH, null, null, "authorization", "user"), 403);
        }
    }

    static class SkipInvalid extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("config", new JsonObject().put("onInvalidEntity", "skip"));
        }

        @Test
        void testSkippedPolicyIsCounted() {
            storeMalformedPolicy(dial);
            verify(send(HttpMethod.POST, "/v1/ops/config/reload", null, "", "authorization", "admin"), 200);

            JsonNode snapshot = json(send(HttpMethod.GET, PATH, null, null, "authorization", "admin"));

            assertTrue(snapshot.get("budgets").isEmpty());
            assertEquals(1, snapshot.get("counts").get("skippedRecords").asInt());
        }
    }

    private static void storeMalformedPolicy(AiDial dial) {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.POLICY, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "broken");
        dial.getProxy().getResourceService().putResource(descriptor, "{ \"kind\": \"budget\" }", EtagHeader.ANY, "test");
    }

    private Response read(String... headers) {
        return send(HttpMethod.GET, PATH, null, null, headers);
    }

    private JsonNode snapshot() {
        return json(read("authorization", "admin"));
    }

    @SneakyThrows
    private static JsonNode json(Response response) {
        assertEquals(200, response.status(), response.body());
        return ProxyUtil.MAPPER.readTree(response.body());
    }

    private Response reload() {
        return send(HttpMethod.POST, "/v1/ops/config/reload", null, "", "authorization", "admin");
    }

    private void settings(String body) {
        verify(send(HttpMethod.PUT, "/v1/settings/platform/global", null, body, "authorization", "admin"), 200);
    }

    private void policy(String path, String body) {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/" + path, null, body, "authorization", "admin"), 200);
    }

    private void assign(String path, String policy, String subject, String extra) {
        verify(send(HttpMethod.PUT, "/v1/policy_assignments/platform/" + path, null, """
                { "policy": "%s", "costObject": "%s", "subject": %s %s }
                """.formatted(policy, path.substring(0, path.indexOf('/')), subject, extra), "authorization", "admin"), 200);
    }

    private void putPackage(String name, String members) {
        verify(send(HttpMethod.PUT, "/v1/packages/platform/" + name, null, "{ \"deployments\": [" + members + "] }", "authorization", "admin"), 200);
    }

    private static JsonNode budget(JsonNode snapshot, String id) {
        JsonNode found = StreamSupport.stream(snapshot.get("budgets").spliterator(), false)
                .filter(budget -> budget.get("id").asText().equals(id)).findFirst().orElse(null);
        assertNotNull(found, () -> id + " in " + snapshot.get("budgets"));
        return found;
    }

    private static Instant time(JsonNode record) {
        return Instant.parse(record.get("updatedAt").asText());
    }

    private static List<String> texts(JsonNode array, String field) {
        return StreamSupport.stream(array.spliterator(), false).map(node -> node.get(field).asText()).toList();
    }

    private static List<String> names(JsonNode windows, String period) {
        return StreamSupport.stream(windows.spliterator(), false)
                .filter(window -> window.get("period").asText().equals(period)).map(window -> window.get("name").asText()).toList();
    }
}
