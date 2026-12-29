package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.InitiatorAccess;
import com.epam.aidial.core.storage.util.UrlUtil;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The user's resource consent: decisions through {@code POST /v1/consent/{id}}, the list and revocation.
 */
public class UserResourceConsentApiTest extends ResourceBaseTest {

    private static final String STAR_RW = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";
    private static final String STAR_R = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]}""";
    private static final String REPORTS_R = """
            {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"]}""";

    private static final List<Integer> NONE = List.of(403, 403);
    private static final List<Integer> READ_ONLY = List.of(200, 403);
    private static final List<Integer> READ_WRITE = List.of(200, 200);

    private String userBucket;
    private String userFile;

    @BeforeEach
    void userBucket() {
        userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
        userFile = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, userFile, null, "a", "authorization", "user"), 200);
    }

    @Test
    void testConsentToTheStar() {
        String app = putApp("star-app", STAR_RW);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\", \"write\"]}"), 200);

        assertEquals(Map.of(app, Map.of("*", Set.of("READ", "WRITE"))), listed());
    }

    @Test
    void testStarOfApplicationWithoutList() {
        String app = putApp("plain-app", null);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        assertEquals(Map.of(app, Map.of("*", Set.of("READ"))), listed());
    }

    @Test
    void testEntryNotDeclared() {
        String app = putApp("star-app", STAR_RW);

        verify(decide(app, "{\"url\": \"files/{current-user}/other/\", \"access\": [\"read\"]}"), 400,
                "Resource consent names an entry the application does not declare: files/{current-user}/other/");
        assertEquals(Map.of(), listed());
    }

    @Test
    void testRightsWiderThanDeclared() {
        String app = putApp("read-star-app", STAR_R);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\", \"write\"]}"), 400,
                "Resource consent asks for more than the application declares: *");
    }

    @Test
    void testEmptyDecision() {
        String app = putApp("star-app", STAR_RW);

        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, "{\"resourceConsent\": {\"entries\": []}}", "authorization", "user"), 400);
        verify(decide(app, "{\"url\": \"*\", \"access\": []}"), 400);
        assertEquals(Map.of(), listed());
    }

    @Test
    void testNullAccessElement() {
        // an application that declares no star: the rights are checked against the star's limit, which holds no null
        String app = putApp("plain-app", null);

        verify(decide(app, "{\"url\": \"*\", \"access\": [null]}"), 400);

        assertEquals(Map.of(), listed());
    }

    @Test
    void testLaterDecisionSetsTheNamedUrls() {
        String app = putApp("star-reports-app", STAR_RW + ", " + REPORTS_R);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\", \"write\"]}, {\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        assertEquals(Map.of(app, Map.of("*", Set.of("READ"), "files/{current-user}/reports/", Set.of("READ"))), listed());
    }

    @Test
    void testDecisionForNonApplication() {
        for (String id : List.of("chat-gpt-35-turbo", "git")) {
            Response response = decide(id, "{\"url\": \"*\", \"access\": [\"read\"]}");
            assertEquals(404, response.status(), () -> id + ": " + response.body());
        }
        assertEquals(Map.of(), listed());
    }

    @Test
    void testDecisionOnRecreatedApplication() {
        time = 1000;
        String app = putApp("x", STAR_RW + ", " + REPORTS_R);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);
        time = 2000;
        putApp("x", STAR_RW + ", " + REPORTS_R);

        verify(decide(app, "{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);

        assertEquals(Map.of(app, Map.of("files/{current-user}/reports/", Set.of("READ"))), listed());
    }

    @Test
    void testRecordOutOfReach() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        Response response = send(HttpMethod.GET, "/v1/user_resource_consent/" + userBucket + "/" + app, null, "", "authorization", "user");

        assertEquals(404, response.status(), response.body());
    }

    @Test
    void testBothTogether() {
        String document = deploymentConsentDocument();

        verify(send(HttpMethod.POST, "/v1/consent/secured-app", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""".formatted(document),
                "authorization", "user"), 200);

        assertTrue(deploymentConsentAccepted());
        assertEquals(Map.of("secured-app", Map.of("*", Set.of("READ"))), listed());
    }

    @Test
    void testOneOfTheTwoInvalid() {
        String document = deploymentConsentDocument();

        verify(send(HttpMethod.POST, "/v1/consent/secured-app", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "files/{current-user}/x/", "access": ["read"]}]}}"""
                .formatted(document), "authorization", "user"), 400);

        assertEquals(false, deploymentConsentAccepted());
        assertEquals(Map.of(), listed());
    }

    @Test
    void testNeither() {
        verify(send(HttpMethod.POST, "/v1/consent/secured-app", null, "{}", "authorization", "user"), 400, "User consent is missed");
    }

    @Test
    void testProjectApiKeyRefused() {
        String app = putApp("star-app", STAR_RW);

        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}"),
                403, "Only a user can consent to resources");
        // refused before the body's deployment consent is written
        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, """
                {"consent": {"deployments": {}}, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}"""),
                403, "Only a user can consent to resources");
    }

    @Test
    void testApplicationTheUserMayNotCall() {
        Response response = send(HttpMethod.POST, "/v1/consent/secured-app", null,
                "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}", "authorization", "roles:outsider");

        verify(response, 403);
        assertEquals(Map.of(), listedBy("roles:outsider"));
    }

    @Test
    void testOtherUsersPrivateApplication() {
        String app = "applications/" + bucket + "/private-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, "{\"endpoint\": \"http://localhost:4860/chat/completions\"}"), 200);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 403);

        assertEquals(Map.of(), listed());
    }

    @Test
    void testRecordPathTooLong() {
        // the application's path fits the storage limit; the record's, under the user's bucket and its own type, does not
        String segment = "s".repeat(210);
        String app = putApp(String.join("/", segment, segment, segment, segment), STAR_RW);

        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 400);

        assertEquals(Map.of(), listed());
    }

    @Test
    void testListConsents() {
        String first = putApp("first-app", STAR_RW);
        String second = putApp("second-app", null);
        verify(decide(first, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(decide(second, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        JsonArray consents = list("user");

        assertEquals(Set.of(first, second), names(consents));
        consents.forEach(item -> assertEquals(false, ((JsonObject) item).getBoolean("stale"), consents::encode));
    }

    @Test
    void testStaleRecordListed() {
        time = 1000;
        String deleted = putApp("x", STAR_RW);
        String recreated = putApp("y", STAR_RW);
        verify(decide(deleted, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(decide(recreated, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + deleted, null, "", "authorization", "user"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + recreated, null, "", "authorization", "user"), 200);
        time = 2000;
        putApp("y", STAR_RW);

        JsonArray consents = list("user");

        assertEquals(Set.of(deleted, recreated), names(consents));
        consents.forEach(item -> assertEquals(true, ((JsonObject) item).getBoolean("stale"), consents::encode));
    }

    @Test
    void testRevokeOneEntry() {
        String app = putApp("star-reports-app", STAR_RW + ", " + REPORTS_R);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}, {\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);

        verify(send(HttpMethod.DELETE, "/v1/consent/" + app, "url=*", "", "authorization", "user"), 200);

        assertEquals(Map.of(app, Map.of("files/{current-user}/reports/", Set.of("READ"))), listed());
    }

    @Test
    void testRevokeForDeletedApplication() {
        String app = putApp("x", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);

        verify(send(HttpMethod.DELETE, "/v1/consent/" + app, null, "", "authorization", "user"), 200);

        assertEquals(Map.of(), listed());
    }

    @Test
    void testRevokeEncodedName() {
        String app = putApp("my%20app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        assertEquals(Set.of(app), listed().keySet());

        verify(send(HttpMethod.DELETE, "/v1/consent/" + app, null, "", "authorization", "user"), 200);

        assertEquals(Map.of(), listed());
    }

    @Test
    @DialConfigLocation("dial-config/consent-config-apps.json")
    void testRevokeConfigApplicationByListedName() {
        String encoded = UrlUtil.encodePathSegment("spaced app%");
        verify(decide(encoded, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        assertEquals(Set.of("spaced app%"), listed().keySet());

        verify(send(HttpMethod.DELETE, "/v1/consent/" + encoded, null, "", "authorization", "user"), 200);

        assertEquals(Map.of(), listed());
    }

    @Test
    void testRevokeOfNothing() {
        verify(send(HttpMethod.DELETE, "/v1/consent/applications/" + userBucket + "/never", null, "", "authorization", "user"), 200);
    }

    @Test
    void testDeploymentConsentKept() {
        String document = deploymentConsentDocument();
        verify(send(HttpMethod.POST, "/v1/consent/secured-app", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""".formatted(document),
                "authorization", "user"), 200);

        verify(send(HttpMethod.DELETE, "/v1/consent/secured-app", null, "", "authorization", "user"), 200);

        assertTrue(deploymentConsentAccepted());
        assertEquals(Map.of(), listed());
    }

    @Test
    void testPerRequestKeyCannotRevoke() {
        ApiKeyData key = new ApiKeyData();
        key.setExtractedClaims(createClaims("user"));
        key.setSourceDeployment("app");
        key.setExecutionPath(List.of("app"));
        apiKeyStore.assignPerRequestApiKey(key);

        verify(send(HttpMethod.DELETE, "/v1/consent/secured-app", null, "", "api-key", key.getPerRequestKey()), 403);
        verify(send(HttpMethod.GET, "/v1/consent", null, "", "api-key", key.getPerRequestKey()), 403);
    }

    @Test
    void testUserConsentRoutes() {
        verify(send(HttpMethod.GET, "/v1/consent", null, "", "authorization", "user"), 200);
        verify(send(HttpMethod.DELETE, "/v1/consent/applications/" + userBucket + "/app", null, "", "authorization", "user"), 200);
    }

    // ---- aliases: the right to call along the path of the call ----

    @Test
    void testAliasThatAdmitsTheUser() {
        putAlias("a1", "outsider");

        verify(decideAs("roles:outsider", "aliases/public/a1", "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        verify(decideAs("roles:outsider", "secured-app", "{\"url\": \"*\", \"access\": [\"read\"]}"), 403);

        assertEquals(Map.of("secured-app", Map.of("*", Set.of("READ"))), listedBy("roles:outsider"));
    }

    @Test
    void testDecisionThroughAnAlias() {
        putAlias("a1", "outsider");
        putAlias("a2", "outsider");
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/aliases/public/a1", null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/aliases/public/a1", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""".formatted(document),
                "authorization", "roles:outsider"), 200);
        String second = new JsonObject(send(HttpMethod.GET, "/v1/consent/aliases/public/a2", null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/aliases/public/a2", null, "{\"consent\": " + second + "}",
                "authorization", "roles:outsider"), 200);

        ApiKeyData key = callAndCaptureKey("aliases/public/a2", 9876, "authorization", "roles:outsider");

        assertTrue(key.isPendingStar(), "secured-app has no list: its star is decided when the key is used");
        assertNull(key.getInitiatorAccess());
    }

    @Test
    void testAliasNameRemovesNothing() {
        putAlias("a1", "outsider");
        verify(decideAs("roles:outsider", "aliases/public/a1", "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        verify(send(HttpMethod.DELETE, "/v1/consent/aliases/public/a1", null, "", "authorization", "roles:outsider"), 200);

        assertEquals(Set.of("secured-app"), listedBy("roles:outsider").keySet());
    }

    // ---- the star in the key ----

    @Test
    void testStarInTheKey() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");

        // a consent short of the declared rights may be widened during the call: decided when the key is used
        assertTrue(key.isPendingStar());
        assertFalse(key.getPerRequestSharedResources().containsKey("*"));
        assertEquals(READ_ONLY, accessOf(app));
    }

    @Test
    void testStarApprovedByAnAdministrator() {
        String app = "applications/public/star-admin-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4860/chat/completions", "display_name": "Star", "resource_dependencies": [%s]}"""
                .formatted(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");

        assertEquals(new InitiatorAccess(Set.of(ResourceAccessType.READ, ResourceAccessType.WRITE), InitiatorAccess.CoveredBy.ADMIN),
                key.getInitiatorAccess());
    }

    @Test
    void testStarOfApplicationWithoutListInTheKey() {
        String app = putApp("plain-app", null);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");

        assertTrue(key.isPendingStar());
        assertNull(key.getInitiatorAccess(), "the record is not read when the key is issued");
    }

    @Test
    void testNoInitiatorAccessWithoutStar() {
        String app = putApp("plain-app", null);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");

        assertNull(key.getInitiatorAccess());
        assertTrue(key.isPendingStar());
    }

    @Test
    void testTokenWithoutUserHoldsNoConsent() {
        // claims with no user id or project: no bucket, so there is no record to read and none to write
        try (TestWebServer server = new TestWebServer(7001)) {
            server.map(HttpMethod.POST, "/openai/deployments/10k/chat/completions", request -> TestWebServer.createResponse(200,
                    "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}", "Content-Type", "application/json"));
            verify(send(HttpMethod.POST, "/openai/deployments/app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "no-subject", "Content-Type", "application/json"), 200);
        }
        verify(send(HttpMethod.GET, "/v1/consent/app", null, "", "authorization", "no-subject"), 200);
        verify(send(HttpMethod.POST, "/v1/consent/app", null, "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}",
                "authorization", "no-subject"), 403, "Only a user can consent to resources");
    }

    @Test
    void testExplicitEntryConsentedByTheUser() {
        String app = putApp("reports-app", REPORTS_R);
        verify(decide(app, "{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);
        String report = "/v1/files/" + userBucket + "/reports/first.txt";
        verify(upload(HttpMethod.PUT, report, null, "report", "authorization", "user"), 200);
        AtomicReference<ApiKeyData> issuedKey = new AtomicReference<>();
        AtomicReference<Response> read = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4860, request -> {
            String originKey = request.getHeader("Api-Key");
            issuedKey.set(apiKeyStore.getPerRequestKeyDataOnMaster(originKey));
            read.set(send(HttpMethod.GET, report, null, "", "api-key", originKey));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/" + app + "/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }
        verify(read.get(), 200, "report");
        ApiKeyData key = issuedKey.get();

        assertEquals(Set.of(ResourceAccessType.READ),
                key.getPerRequestSharedResources().get("files/" + userBucket + "/reports/").permissions());
        assertNull(key.getInitiatorAccess());
        assertTrue(key.isPendingStar(), "the list declares no star, which the user may still consent to during the call");
    }

    @Test
    void testReCreatedApplication() {
        reCreatedApplication("[\"read\", \"write\"]");
    }

    @Test
    void testReCreatedApplicationWithReadOnlyConsent() {
        reCreatedApplication("[\"read\"]");
    }

    private void reCreatedApplication(String consented) {
        time = 1000;
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": " + consented + "}"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);
        time = 2000;
        putApp("star-app", STAR_RW);

        assertEquals(NONE, accessOf(app));
    }

    @Test
    void testApiKeyInitiator() {
        String app = "applications/" + bucket + "/key-star-app";
        // no list: a user initiator would get a pending star, so only the API-key initiator explains the absence
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4860/chat/completions", "display_name": "Star"}"""), 200);

        ApiKeyData key = callAndCaptureKey(app, "api-key", "proxyKey1");

        assertNull(key.getInitiatorAccess());
        assertFalse(key.isPendingStar(), "an API-key initiator holds no consent");
    }

    // ---- cover ----

    @Test
    void testApprovedEntryAndTheUsersStar() {
        String app = "applications/public/team-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4860/chat/completions", "display_name": "Team", "resource_dependencies": [
                 {"kind": "dial.resourceLink", "link_id": "team", "target": {"url": "files/{current-user}/team/"}, "access": ["write"]}]}""",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");

        assertEquals(Set.of(ResourceAccessType.WRITE), key.getPerRequestSharedResources().get("files/" + userBucket + "/team/").permissions());
        assertEquals(READ_ONLY, accessOf(app), "the user's star gives the read, not the write");
        assertEquals(true, new JsonObject(send(HttpMethod.GET, "/v1/admin-consent/" + app, null, "", "authorization", "admin").body())
                .getBoolean("consented"));
    }

    @Test
    void testWidenedEntryKeepsTheConsentedPart() {
        String app = putApp("star-app", STAR_R);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        putApp("star-app", STAR_RW);

        ApiKeyData key = callAndCaptureKey(app, "authorization", "user");
        assertTrue(key.isPendingStar(), "the consent no longer covers all the star could give");
        assertEquals(READ_ONLY, accessOf(app));
    }

    @Test
    void testStarRemovedFromTheList() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\", \"write\"]}"), 200);
        putApp("star-app", STAR_R);
        List<Integer> narrowed = accessOf(app);
        putApp("star-app", REPORTS_R);

        List<Integer> removed = accessOf(app);

        assertEquals(READ_ONLY, narrowed);
        assertEquals(READ_WRITE, removed);
    }

    @Test
    void testEditsKeepTheConsent() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\", \"write\"]}"), 200);
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4861/chat/completions", "display_name": "Edited", "resource_dependencies": [%s]}"""
                .formatted(STAR_RW), "authorization", "user"), 200);

        assertEquals(READ_WRITE, accessOf(app, 4861));
    }

    @Test
    void testRemovedEntryComesBack() {
        String app = putApp("reports-app", REPORTS_R);
        verify(decide(app, "{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);
        putApp("reports-app", STAR_R);
        putApp("reports-app", STAR_R + ", " + REPORTS_R);

        assertTrue(callAndCaptureKey(app, "authorization", "user").getPerRequestSharedResources()
                .containsKey("files/" + userBucket + "/reports/"));
    }

    @Test
    void testExplicitEntryAfterRevocation() {
        String app = putApp("reports-app", REPORTS_R);
        verify(decide(app, "{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);
        String file = "/v1/files/" + userBucket + "/reports/r.txt";
        verify(upload(HttpMethod.PUT, file, null, "r", "authorization", "user"), 200);

        AtomicReference<List<Integer>> statuses = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4860)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                int before = send(HttpMethod.GET, file, null, "", "api-key", key).status();
                verify(send(HttpMethod.DELETE, "/v1/consent/" + app, null, "", "authorization", "user"), 200);
                statuses.set(List.of(before, send(HttpMethod.GET, file, null, "", "api-key", key).status()));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(List.of(200, 200), statuses.get(), "a live key keeps the explicit grant");
        assertFalse(callAndCaptureKey(app, "authorization", "user").getPerRequestSharedResources()
                .containsKey("files/" + userBucket + "/reports/"), "the next call's key does not");
    }

    @Test
    void testKeptStarStopsWhenApplicationIsRecreated() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);

        AtomicReference<List<Integer>> statuses = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4860)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                int before = send(HttpMethod.GET, file, null, "", "api-key", key).status();
                verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);
                putApp("star-app", STAR_RW);
                statuses.set(List.of(before, send(HttpMethod.GET, file, null, "", "api-key", key).status()));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(List.of(200, 403), statuses.get(), "the re-created application needs a new consent");
    }

    @Test
    void testKeptStarStopsWhenApplicationIsDeleted() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);

        AtomicReference<List<Integer>> statuses = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4860)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                int before = send(HttpMethod.GET, file, null, "", "api-key", key).status();
                verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);
                statuses.set(List.of(before, send(HttpMethod.GET, file, null, "", "api-key", key).status()));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(List.of(200, 403), statuses.get(), "a deleted application keeps no star");
    }

    @Test
    void testAdministratorEditsTheApprovedList() {
        String app = "applications/public/star-admin-app";
        String body = """
                {"endpoint": "http://localhost:4860/chat/completions", "display_name": "Star", "resource_dependencies": [%s]}""";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);
        String file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);

        AtomicReference<Integer> live = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4860)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted(STAR_RW + ", " + REPORTS_R), "authorization", "admin"), 200);
                live.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")).status());
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(200, live.get(), "the live key keeps the star");
        assertEquals(NONE, accessOf(app), "the next call's key carries none, and the user has not consented to the new list");
    }

    @Test
    void testMoveAndCopy() {
        moveAndCopy("[\"read\", \"write\"]", READ_WRITE);
    }

    @Test
    void testMoveAndCopyWithReadOnlyConsent() {
        moveAndCopy("[\"read\"]", READ_ONLY);
    }

    private void moveAndCopy(String consented, List<Integer> expectedOfTheOriginal) {
        String moved = putApp("x", STAR_RW);
        String copied = putApp("w", STAR_RW);
        verify(decide(moved, "{\"url\": \"*\", \"access\": " + consented + "}"), 200);
        verify(decide(copied, "{\"url\": \"*\", \"access\": " + consented + "}"), 200);
        String y = "applications/" + userBucket + "/y";
        String z = "applications/" + userBucket + "/z";
        verify(operationRequest("/v1/ops/resource/move", "{\"sourceUrl\": \"%s\", \"destinationUrl\": \"%s\"}".formatted(moved, y),
                "authorization", "user"), 200);
        verify(operationRequest("/v1/ops/resource/copy", "{\"sourceUrl\": \"%s\", \"destinationUrl\": \"%s\"}".formatted(copied, z),
                "authorization", "user"), 200);

        assertEquals(NONE, accessOf(y));
        assertEquals(NONE, accessOf(z));
        assertEquals(expectedOfTheOriginal, accessOf(copied));
    }

    @Test
    void testOverwriteIsAnEdit() {
        overwrite("[\"read\", \"write\"]", READ_WRITE);
    }

    @Test
    void testOverwriteWithReadOnlyConsent() {
        overwrite("[\"read\"]", READ_ONLY);
    }

    private void overwrite(String consented, List<Integer> expected) {
        String app = putApp("x", STAR_RW);
        String other = putApp("other", STAR_RW);
        verify(decide(app, "{\"url\": \"*\", \"access\": " + consented + "}"), 200);
        verify(operationRequest("/v1/ops/resource/copy", "{\"sourceUrl\": \"%s\", \"destinationUrl\": \"%s\", \"overwrite\": true}"
                .formatted(other, app), "authorization", "user"), 200);

        assertEquals(expected, accessOf(app));
    }

    @Test
    void testConsentDocumentOfApplicationWithoutList() {
        String app = putApp("plain-app", null);
        verify(decide(app, "{\"url\": \"*\", \"access\": [\"read\"]}"), 200);

        JsonObject answer = new JsonObject(send(HttpMethod.GET, "/v1/consent/" + app, null, "", "authorization", "user").body());

        assertFalse(answer.getJsonObject("consent").containsKey("resources"), answer::encode);
        assertEquals(new JsonObject("""
                {"adminConsented": false, "entries": [{"url": "*", "access": ["READ"], "consented": ["READ"], "covered": ["READ"]}]}"""),
                answer.getJsonObject("resourceConsentStatus"));
    }

    @Test
    void testLegacyRequiredFlagIsLeftOutOfTheStatus() {
        String app = putApp("star-app", STAR_R + ", " + REPORTS_R.replace("\"access\"", "\"required\": true, \"access\""));

        JsonObject status = new JsonObject(send(HttpMethod.GET, "/v1/consent/" + app, null, "", "authorization", "user").body())
                .getJsonObject("resourceConsentStatus");

        List<JsonObject> entries = status.getJsonArray("entries").stream().map(entry -> (JsonObject) entry).toList();
        assertEquals(2, entries.size(), status::encode);
        assertEquals("*", entries.get(0).getString("url"));
        assertFalse(entries.get(0).containsKey("required"), status::encode);
        assertEquals("files/{current-user}/reports/", entries.get(1).getString("url"));
        assertFalse(entries.get(1).containsKey("required"), status::encode);
        assertEquals(List.of("READ"), entries.get(1).getJsonArray("access").getList());
        assertTrue(entries.get(1).getJsonArray("consented").isEmpty());
        assertTrue(entries.get(1).getJsonArray("covered").isEmpty());
        verify(decide(app, "{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}"), 200);
        JsonObject covered = new JsonObject(send(HttpMethod.GET, "/v1/consent/" + app, null, "", "authorization", "user").body())
                .getJsonObject("resourceConsentStatus").getJsonArray("entries").getJsonObject(1);
        assertEquals(List.of("READ"), covered.getJsonArray("consented").getList());
        assertEquals(List.of("READ"), covered.getJsonArray("covered").getList());
        assertFalse(covered.containsKey("required"), covered::encode);
    }

    /** The statuses of the user's file read and written with the key of a call of the application by the user: what the key may do. */
    private List<Integer> accessOf(String app) {
        return accessOf(app, 4860);
    }

    private List<Integer> accessOf(String app, int port) {
        AtomicReference<List<Integer>> statuses = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                statuses.set(List.of(send(HttpMethod.GET, userFile, null, "", "api-key", key).status(),
                        upload(HttpMethod.PUT, userFile, null, "w", "api-key", key).status()));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }
        return statuses.get();
    }

    /** Calls the application; returns the key data it received, as stored. */
    private ApiKeyData callAndCaptureKey(String app, String header, String credential) {
        return callAndCaptureKey(app, 4860, header, credential);
    }

    private ApiKeyData callAndCaptureKey(String app, int port, String header, String credential) {
        AtomicReference<ApiKeyData> key = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                key.set(apiKeyStore.getPerRequestKeyDataOnMaster(request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", header, credential, "Content-Type", "application/json"), 200);
        }
        return key.get();
    }

    /** Creates {@code applications/<user bucket>/<name>} as the user, with the entries given (none when null). */
    private String putApp(String name, String dependencies) {
        String section = dependencies == null ? "" : ", \"resource_dependencies\": [" + dependencies + "]";
        String url = "applications/" + userBucket + "/" + name;
        verify(send(HttpMethod.PUT, "/v1/" + url, null, """
                {"endpoint": "http://localhost:4860/chat/completions", "display_name": "%s"%s}""".formatted(name, section),
                "authorization", "user"), 200);
        return url;
    }

    private Response decide(String id, String entries) {
        return decideAs("user", id, entries);
    }

    private Response decideAs(String authorization, String id, String entries) {
        return send(HttpMethod.POST, "/v1/consent/" + id, null, "{\"resourceConsent\": {\"entries\": [" + entries + "]}}",
                "authorization", authorization);
    }

    /** A public alias of {@code secured-app}, whose own roles admit only {@code user}, admitting {@code role}. */
    private void putAlias(String name, String role) {
        verify(send(HttpMethod.PUT, "/v1/aliases/public/" + name, null, """
                {"userRoles": ["%s"], "target": {"path": "applications/secured-app"}}""".formatted(role), "authorization", "admin"), 200);
    }

    private Map<String, Map<String, Set<String>>> listed() {
        return listedBy("user");
    }

    private Map<String, Map<String, Set<String>>> listedBy(String authorization) {
        return list(authorization).stream().map(item -> (JsonObject) item).collect(Collectors.toMap(
                item -> item.getString("application"),
                item -> item.getJsonArray("entries").stream().map(entry -> (JsonObject) entry).collect(Collectors.toMap(
                        entry -> entry.getString("url"),
                        entry -> entry.getJsonArray("access").stream().map(Object::toString).collect(Collectors.toSet())))));
    }

    private JsonArray list(String authorization) {
        Response response = send(HttpMethod.GET, "/v1/consent", null, "", "authorization", authorization);
        verify(response, 200);
        return new JsonObject(response.body()).getJsonArray("resourceConsents");
    }

    private static Set<String> names(JsonArray consents) {
        return consents.stream().map(item -> ((JsonObject) item).getString("application")).collect(Collectors.toSet());
    }

    private String deploymentConsentDocument() {
        Response response = send(HttpMethod.GET, "/v1/consent/secured-app", null, "", "authorization", "user");
        verify(response, 200);
        return new JsonObject(response.body()).getJsonObject("consent").encode();
    }

    private Boolean deploymentConsentAccepted() {
        return new JsonObject(send(HttpMethod.GET, "/v1/consent/secured-app", null, "", "authorization", "user").body()).getBoolean("accepted");
    }

    /** A global reader's rights to call another user's application do not open consent to it. */
    public static class GlobalReader extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject()
                    .put("admin", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("admin")))))
                    .put("globalReader", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("global-reader"))))));
        }

        @Test
        void testGlobalReaderOnAnotherUsersApplication() {
            String app = "applications/" + bucket + "/private-app";
            verify(send(HttpMethod.PUT, "/v1/" + app, null, "{\"endpoint\": \"http://localhost:4860/chat/completions\"}"), 200);
            verify(send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "roles:global-reader"), 200);

            verify(send(HttpMethod.POST, "/v1/consent/" + app, null,
                    "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}", "authorization", "roles:global-reader"),
                    403, "Forbidden deployment: " + app);
        }
    }
}
