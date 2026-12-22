package com.epam.aidial.core.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an application's key does when a resource access needs the user's consent: the refusal tells the application to ask. */
public class ResourceConsentDuringCallApiTest extends ResourceBaseTest {

    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String STAR_RW = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";
    private static final String STAR_R = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]}""";
    private static final List<String> LEGACY_VALUES = List.of("", ", \"required\": false", ", \"required\": true", ", \"required\": null",
            ", \"required\": \"legacy\"", ", \"required\": 1", ", \"required\": {\"legacy\": true}", ", \"required\": [true, \"legacy\"]");

    private String userBucket;
    private String file;

    @BeforeEach
    void userBucket() {
        userBucket = bucketOf("user");
        file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
    }

    // ---- Consent asked during the call ----

    @Test
    void testReadWithoutTheStar() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> read(file, key));

        assertCoded(refused, app);
    }

    @Test
    void testThroughAnAlias() {
        putAlias("a1", "outsider");
        acceptDeploymentConsent("aliases/public/a1");

        Response refused = throughTheApp("aliases/public/a1", 9876, "roles:outsider", key -> read(file, key));

        assertCoded(refused, "aliases/public/a1");
    }

    @Test
    void testApplicationWithoutList() {
        String app = putApp("plain-app", null);

        Response refused = throughTheApp(app, "user", key -> read(file, key));

        assertCoded(refused, app);
    }

    @Test
    void testListingInsideProject() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key ->
                send(HttpMethod.GET, "/v2/metadata/projects/" + userBucket + "/p/", null, "", "api-key", key));

        assertCoded(refused, app);
    }

    @Test
    void testCopyKeepsThePlainRefusal() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/resource/copy", null,
                "{\"sourceUrl\": \"files/%s/a.txt\", \"destinationUrl\": \"files/%s/b.txt\"}".formatted(userBucket, userBucket),
                "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testMoveKeepsThePlainRefusal() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/resource/move", null,
                "{\"sourceUrl\": \"files/%s/a.txt\", \"destinationUrl\": \"files/%s/b.txt\"}".formatted(userBucket, userBucket),
                "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testSharingKeepsThePlainRefusal() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/resource/share/create", null,
                "{\"invitationType\": \"link\", \"resources\": [{\"url\": \"files/%s/a.txt\"}]}".formatted(userBucket),
                "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testPublicationKeepsThePlainRefusal() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "r", "targetFolder": "public/reviewed/", "resources": [{"action": "ADD", "sourceUrl": "files/%s/a.txt", "targetUrl": "files/public/reviewed/a.txt"}]}
                """.formatted(userBucket), "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testToolsetSignInAndOutKeepThePlainRefusal() {
        String toolset = "toolsets/" + userBucket + "/tools";
        verify(send(HttpMethod.PUT, "/v1/" + toolset, null, TOOLSET_CREATE_REQEUST_BODY, "authorization", "user"), 200);
        String signIn = """
                {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY", "api_key": "Bearer app-secret"}""".formatted(toolset);
        String signOut = """
                {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY"}""".formatted(toolset);
        String app = putApp("star-app", STAR_RW);

        List<Response> refused = throughTheApp(app, "user", key -> List.of(
                send(HttpMethod.POST, "/v1/ops/toolset/signin", null, signIn, "api-key", key),
                send(HttpMethod.POST, "/v1/ops/toolset/signout", null, signOut, "api-key", key)));

        refused.forEach(ResourceConsentDuringCallApiTest::assertPlain);
    }

    @Test
    void testAttachmentsAndToolsetCallsKeepPlainRefusal() {
        String toolset = "toolsets/" + userBucket + "/excluded-tools";
        verify(send(HttpMethod.PUT, "/v1/" + toolset, null, TOOLSET_CREATE_REQEUST_BODY, "authorization", "user"), 200);
        String callee = "applications/public/attachment-callee";
        verify(send(HttpMethod.PUT, "/v1/" + callee, null, body("attachment-callee", 4872, ""), "authorization", "admin"), 200);
        String app = putApp("exclusion-caller", STAR_RW);
        AtomicInteger targetHits = new AtomicInteger();
        List<Response> refused;
        try (TestWebServer target = new TestWebServer(4872, request -> {
            targetHits.incrementAndGet();
            return completion();
        })) {
            refused = throughTheApp(app, "user", key -> List.of(
                    send(HttpMethod.POST, "/openai/deployments/" + callee + "/chat/completions", null, """
                            {"messages":[{"role":"user","content":"read it","custom_content":{"attachments":[{"url":"files/%s/a.txt"}]}}]}"""
                            .formatted(userBucket), "api-key", key, "Content-Type", "application/json"),
                    send(HttpMethod.POST, "/v1/toolset/" + toolset + "/mcp", null,
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"tag\",\"arguments\":{}}}",
                            "api-key", key, "Content-Type", "application/json")));
        }
        refused.forEach(ResourceConsentDuringCallApiTest::assertPlain);
        assertEquals(0, targetHits.get(), "the attachment cannot be handed to B without access");
    }

    @Test
    void testReviewCopyTheUserCannotReadKeepsThePlainRefusal() {
        String adminBucket = bucketOf("admin");
        String source = "files/" + adminBucket + "/review.txt";
        verify(upload(HttpMethod.PUT, "/v1/" + source, null, "r", "authorization", "admin"), 200);
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "r", "targetFolder": "public/reviewed/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/reviewed/review.txt"}]}
                """.formatted(source), "authorization", "admin");
        verify(created, 200);
        String reviewUrl = "/v1/" + new JsonObject(created.body()).getJsonArray("resources").getJsonObject(0).getString("reviewUrl");
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> read(reviewUrl, key));

        assertPlain(refused);
    }

    @Test
    void testCodedRefusalThroughConversationsAndPrompts() {
        String conversation = "/v1/conversations/" + userBucket + "/c1";
        String prompt = "/v1/prompts/" + userBucket + "/p1";
        verify(send(HttpMethod.PUT, conversation, null, CONVERSATION_BODY_1, "authorization", "user"), 200);
        verify(send(HttpMethod.PUT, prompt, null, PROMPT_BODY, "authorization", "user"), 200);
        String app = putApp("star-app", STAR_RW);

        List<Response> refused = throughTheApp(app, "user", key -> List.of(read(conversation, key), read(prompt, key)));

        refused.forEach(response -> assertCoded(response, app));
    }

    @Test
    void testCodedRefusalOnDelete() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.DELETE, file, null, "", "api-key", key));

        assertCoded(refused, app);
    }

    @Test
    void testChainNamesTheApplicationOfTheRefusedKey() {
        String called = "applications/public/called-app";
        verify(send(HttpMethod.PUT, "/v1/" + called, null, body("called-app", 4871, ""), "authorization", "admin"), 200);
        String first = "applications/public/chain-app";
        verify(send(HttpMethod.PUT, "/v1/" + first, null, body("chain-app", 4870, ", \"dependencies\": [\"" + called + "\"]"),
                "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/a2", null, """
                {"userRoles": ["user"], "target": {"path": "%s"}}""".formatted(first), "authorization", "admin"), 200);

        Response refused = throughTheApp("aliases/public/a2", "user", key -> callWithKey(called, 4871, key, inner -> read(file, inner)));

        assertCoded(refused, called);
    }

    @Test
    void testAfterTheConsent() {
        String app = putApp("star-app", STAR_RW);

        List<Response> answers = throughTheApp(app, "user", key -> {
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
            assertFalse(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().containsKey("*"));
            Response before = read(file, key);
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key));
        });

        assertCoded(answers.get(0), app);
        verify(answers.get(1), 200, "a");
    }

    @Test
    void testDeclaredFolderDirectFileConsentDuringCall() {
        assertReportsConsentTransition("reports/first.txt", false);
    }

    @Test
    void testDeclaredFolderNestedFileConsentDuringCall() {
        assertReportsConsentTransition("reports/current/first.txt", false);
    }

    @Test
    void testProjectFileOutsideDeclaredFolderConsentDuringCall() {
        assertReportsConsentTransition("first-project/files/readme.md", true);
    }

    @Test
    void testProjectFileWithoutListConsentDuringCall() {
        String path = createExampleResource("first-project/files/readme.md", true);
        assertConsentTransition(putApp("no-list-example", null), path);
    }

    @Test
    void testListWithoutStarConsentDuringCall() {
        assertConsentTransition(putApp("reports-only", reportsEntry("")), file);
    }

    @Test
    void testWiderConsentDuringCall() {
        String app = putApp("wider-star", STAR_RW);
        verify(decide(app, "read"), 200);
        List<Response> answers = throughTheApp(app, "user", key -> {
            Response before = write(file, key);
            verify(decide(app, "read", "write"), 200);
            return List.of(before, write(file, key), read(file, key));
        });
        assertCoded(answers.get(0), app);
        verify(answers.get(1), 200);
        verify(answers.get(2), 200, "w");
    }

    @Test
    void testDeclaredDependencyStarConsentDuringCall() {
        String called = "applications/public/called-star";
        verify(send(HttpMethod.PUT, "/v1/" + called, null,
                body("called-star", 4871, ", \"resource_dependencies\": [" + STAR_R + "]"), "authorization", "admin"), 200);
        String first = putApp("declared-star-caller", null);
        verify(send(HttpMethod.PUT, "/v1/" + first, null,
                body("declared-star-caller", 4870, ", \"dependencies\": [\"" + called + "\"]"), "authorization", "user"), 200);
        Response refused = throughTheApp(first, "user", key -> callWithKey(called, 4871, key, inner -> {
            assertFalse(key.equals(inner), "B receives its own issued key");
            assertEquals(called, apiKeyStore.getPerRequestKeyDataOnMaster(inner).getSourceDeployment());
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(inner).isPendingStar());
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(inner).getPerRequestSharedResources().isEmpty());
            return read(file, inner);
        }));
        assertCoded(refused, called);
    }

    private void assertReportsConsentTransition(String relativePath, boolean project) {
        String path = createExampleResource(relativePath, project);
        for (String target : List.of("*", "files/{current-user}/reports/")) {
            for (int i = 0; i < LEGACY_VALUES.size(); i++) {
                String entry = reportsEntry(LEGACY_VALUES.get(i)).replace("files/{current-user}/reports/", target);
                String app = putApp((target.equals("*") ? "star-example-" : "reports-example-") + i, entry);
                Response stored = send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "user");
                verify(stored, 200);
                JsonObject returned = new JsonObject(stored.body()).getJsonArray("resource_dependencies").getJsonObject(0);
                assertEquals(target, returned.getJsonObject("target").getString("url"));
                assertEquals(List.of("READ"), returned.getJsonArray("access").getList());
                assertFalse(returned.containsKey("required"), stored::body);
                assertConsentTransition(app, path);
            }
        }
    }

    private String createExampleResource(String relativePath, boolean project) {
        if (project) {
            verify(upload(HttpMethod.PUT, "/v2/projects/" + userBucket + "/first-project", null, "seed", "authorization", "user"), 200);
            verify(upload(HttpMethod.PUT, "/v1/projects/" + userBucket + "/" + relativePath, null, "example", "authorization", "user"), 200);
        } else {
            verify(upload(HttpMethod.PUT, "/v1/files/" + userBucket + "/" + relativePath, null, "example", "authorization", "user"), 200);
        }
        String path = (project ? "/v2/projects/" : "/v1/files/") + userBucket + "/" + relativePath;
        verify(send(HttpMethod.GET, path, null, "", "authorization", "user"), 200, "example");
        return path;
    }

    private static String reportsEntry(String legacy) {
        return """
                {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"]%s}"""
                .formatted(legacy);
    }

    private void assertConsentTransition(String app, String path) {
        Response userRead = send(HttpMethod.GET, path, null, "", "authorization", "user");
        verify(userRead, 200);
        String foreign = "/v1/files/" + bucketOf("admin") + "/foreign.txt";
        verify(upload(HttpMethod.PUT, foreign, null, "foreign", "authorization", "admin"), 200);
        List<Response> answers = throughTheApp(app, "user", key -> {
            assertNotNull(key, "the origin receives the key");
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).isPendingStar());
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty(), "no denied entry is baked");
            Response before = read(path, key);
            Response foreignBefore = read(foreign, key);
            JsonObject beforeStatus = consentStatus(app);
            assertFalse(beforeStatus.getBoolean("adminConsented"), beforeStatus::encode);
            for (Object value : beforeStatus.getJsonArray("entries")) {
                JsonObject entry = (JsonObject) value;
                assertFalse(entry.containsKey("required"), beforeStatus::encode);
                assertTrue(entry.getJsonArray("consented").isEmpty(), beforeStatus::encode);
                assertTrue(entry.getJsonArray("covered").isEmpty(), beforeStatus::encode);
            }
            verify(decide(app, "read"), 200);
            JsonObject afterStatus = consentStatus(app);
            JsonObject star = afterStatus.getJsonArray("entries").stream().map(JsonObject.class::cast)
                    .filter(entry -> "*".equals(entry.getString("url"))).findFirst().orElseThrow();
            assertEquals(List.of("READ"), star.getJsonArray("consented").getList());
            assertEquals(List.of("READ"), star.getJsonArray("covered").getList());
            assertFalse(afterStatus.encode().contains("\"required\""), afterStatus::encode);
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty(), "consent does not bake a new grant");
            return List.of(before, foreignBefore, read(path, key), read(foreign, key));
        });
        assertCoded(answers.get(0), app);
        assertPlain(answers.get(1));
        verify(answers.get(2), 200, userRead.body());
        assertPlain(answers.get(3));
    }

    private JsonObject consentStatus(String app) {
        Response response = send(HttpMethod.GET, "/v1/consent/" + app, null, "", "authorization", "user");
        verify(response, 200);
        return new JsonObject(response.body()).getJsonObject("resourceConsentStatus");
    }

    // ---- When a refusal asks ----

    @Test
    void testUserCannotReadEitherFile() {
        String adminBucket = bucketOf("admin");
        String adminFile = "/v1/files/" + adminBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, adminFile, null, "a", "authorization", "admin"), 200);
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> read(adminFile, key));

        assertPlain(refused);
    }

    @Test
    void testApiKey() {
        String projectBucket = bucketOf("proxyKey1");
        String projectFile = "/v1/files/" + projectBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, projectFile, null, "a", "api-key", "proxyKey1"), 200);

        Response refused;
        try (TestWebServer server = new TestWebServer(7001)) {
            AtomicReference<Response> answer = new AtomicReference<>();
            server.map(HttpMethod.POST, "/openai/deployments/10k/chat/completions", request -> {
                answer.set(read(projectFile, request.getHeader("Api-Key")));
                return completion();
            });
            verify(send(HttpMethod.POST, "/openai/deployments/app/chat/completions", null, CHAT_BODY, "api-key", "proxyKey1",
                    "Content-Type", "application/json"), 200);
            refused = answer.get();
        }

        assertPlain(refused);
    }

    @Test
    void testWriteBeyondDeclared() {
        String app = putApp("star-app", STAR_R);

        Response refused = throughTheApp(app, "user", key -> write(file, key));

        assertPlain(refused);
    }

    @Test
    void testWriteWithReadOnlyConsent() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "read"), 200);

        List<Response> answers = throughTheApp(app, "user", key -> List.of(read(file, key), write(file, key)));

        assertEquals(200, answers.get(0).status());
        assertCoded(answers.get(1), app);
    }

    @Test
    void testWriteOnTheUsersApplication() {
        String app = putApp("star-app", STAR_RW);
        String other = putApp("other-app", null);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.PUT, "/v1/" + other, null,
                "{\"endpoint\": \"http://evil/chat/completions\"}", "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testAdminApprovalWithdrawnDuringTheCall() {
        String app = "applications/public/star-admin-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body("star-admin-app", 4870, ", \"resource_dependencies\": [" + STAR_RW + "]"),
                "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        List<Response> answers = throughTheApp(app, "user", key -> {
            Response before = read(file, key);
            verify(send(HttpMethod.DELETE, "/v1/admin-consent/" + app, null, "", "authorization", "admin"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(200, answers.get(0).status());
        assertPlain(answers.get(1));
    }

    @Test
    void testApplicationTheUserMayNoLongerCall() {
        putAlias("a1", "outsider");
        acceptDeploymentConsent("aliases/public/a1");

        List<Response> answers = throughTheApp("aliases/public/a1", 9876, "roles:outsider", key -> {
            Response before = read(file, key);
            putAlias("a1", "somebody-else");
            return List.of(before, read(file, key));
        });

        assertCoded(answers.get(0), "aliases/public/a1");
        assertPlain(answers.get(1));
    }

    @Test
    void testPendingStarRevocationAndCallRights() {
        putAlias("a1", "outsider");
        String alias = "aliases/public/a1";
        acceptDeploymentConsent(alias);
        String consent = "{\"resourceConsent\":{\"entries\":[{\"url\":\"*\",\"access\":[\"read\"]}]}}";
        verify(send(HttpMethod.POST, "/v1/consent/" + alias, null, consent, "authorization", "roles:outsider"), 200);
        List<Response> answers = throughTheApp(alias, 9876, "roles:outsider", key -> {
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).isPendingStar());
            assertFalse(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().containsKey("*"));
            Response granted = read(file, key);
            verify(send(HttpMethod.DELETE, "/v1/consent/secured-app", null, "", "authorization", "roles:outsider"), 200);
            Response revoked = read(file, key);
            verify(send(HttpMethod.POST, "/v1/consent/" + alias, null, consent, "authorization", "roles:outsider"), 200);
            Response restored = read(file, key);
            putAlias("a1", "somebody-else");
            return List.of(granted, revoked, restored, read(file, key));
        });
        verify(answers.get(0), 200, "a");
        assertCoded(answers.get(1), alias);
        verify(answers.get(2), 200, "a");
        assertPlain(answers.get(3));
    }

    // ---- Audit ----

    @Test
    void testRefusalIsAuditedWithTheResource() {
        String app = putApp("star-app", STAR_RW);

        List<String> lines = auditLinesOf("resource_dependency_consent_required", () ->
                assertCoded(throughTheApp(app, "user", key -> read(file, key)), app));

        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("outcome=CONSENT_REQUIRED"), lines.get(0));
        assertTrue(lines.get(0).contains("application_id=" + app), lines.get(0));
        assertTrue(lines.get(0).contains("resource=files/" + userBucket + "/a.txt"), lines.get(0));
    }

    private static List<String> auditLinesOf(String event, Runnable action) {
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            auditLogger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.startsWith("event=" + event + " ")).toList();
    }

    // ---- helpers ----

    private static String body(String name, int port, String extra) {
        return """
                {"endpoint": "http://localhost:%d/chat/completions", "display_name": "%s"%s}""".formatted(port, name, extra);
    }

    private static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }

    private String bucketOf(String authorization) {
        Response response = authorization.startsWith("proxyKey")
                ? send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", authorization)
                : send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", authorization);
        return new JsonObject(response.body()).getString("bucket");
    }

    private String putApp(String name, String dependencies) {
        String url = "applications/" + userBucket + "/" + name;
        String section = dependencies == null ? "" : ", \"resource_dependencies\": [" + dependencies + "]";
        verify(send(HttpMethod.PUT, "/v1/" + url, null, body(name, 4870, section), "authorization", "user"), 200);
        return url;
    }

    /** A public alias of {@code secured-app}, whose own roles admit only {@code user}, admitting {@code role}. */
    private void putAlias(String name, String role) {
        verify(send(HttpMethod.PUT, "/v1/aliases/public/" + name, null, """
                {"userRoles": ["%s"], "target": {"path": "applications/secured-app"}}""".formatted(role), "authorization", "admin"), 200);
    }

    private void acceptDeploymentConsent(String id) {
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/" + id, null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/" + id, null, "{\"consent\": %s}".formatted(document),
                "authorization", "roles:outsider"), 200);
    }

    private Response decide(String app, String... rights) {
        List<String> quoted = new ArrayList<>();
        for (String right : rights) {
            quoted.add("\"" + right + "\"");
        }
        return send(HttpMethod.POST, "/v1/consent/" + app, null,
                "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [" + String.join(", ", quoted) + "]}]}}",
                "authorization", "user");
    }

    private Response read(String path, String key) {
        return send(HttpMethod.GET, path, null, "", "api-key", key);
    }

    private Response write(String path, String key) {
        return upload(HttpMethod.PUT, path, null, "w", "api-key", key);
    }

    private <R> R throughTheApp(String app, String authorization, Function<String, R> withKey) {
        return throughTheApp(app, 4870, authorization, withKey);
    }

    /** Calls the application as {@code authorization}; returns what its upstream did with its key. */
    private <R> R throughTheApp(String app, int port, String authorization, Function<String, R> withKey) {
        AtomicReference<R> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String key = request.getHeader("Api-Key");
                assertNotNull(key, "the real origin receives a per-request key");
                assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
                result.set(withKey.apply(key));
                return completion();
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null, CHAT_BODY,
                    "authorization", authorization, "Content-Type", "application/json"), 200);
        }
        assertNotNull(result.get(), "the origin callback completed");
        return result.get();
    }

    /** Calls {@code app} with the application's key {@code key}; returns what its upstream did with the key it received. */
    private <R> R callWithKey(String app, int port, String key, Function<String, R> withKey) {
        AtomicReference<R> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                String inner = request.getHeader("Api-Key");
                assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(inner));
                result.set(withKey.apply(inner));
                return completion();
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null, CHAT_BODY,
                    "api-key", key, "Content-Type", "application/json"), 200);
        }
        assertNotNull(result.get(), "the callee's origin callback completed");
        return result.get();
    }

    private static void assertCoded(Response response, String application) {
        assertEquals(403, response.status(), response.body());
        assertEquals("application/json", response.headers().entrySet().stream()
                .filter(header -> header.getKey().equalsIgnoreCase("Content-Type")).map(Map.Entry::getValue).findFirst().orElse(null));
        JsonObject error = new JsonObject(response.body()).getJsonObject("error");
        assertEquals("resource_consent_required", error.getString("code"));
        assertEquals("permission_error", error.getString("type"));
        assertEquals(List.of(application), error.getJsonArray("applications").getList());
    }

    private static void assertPlain(Response response) {
        assertEquals(403, response.status(), response.body());
        assertFalse(response.body().contains("resource_consent_required"), response.body());
    }
}
