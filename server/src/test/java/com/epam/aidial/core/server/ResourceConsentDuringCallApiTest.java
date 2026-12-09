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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an application's key does when a resource access needs the user's consent: the refusal tells the application to ask. */
public class ResourceConsentDuringCallApiTest extends ResourceBaseTest {

    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String STAR_RW = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";
    private static final String STAR_R = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]}""";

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
    void testAfterTheConsent() {
        String app = putApp("star-app", STAR_RW);

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key).status();
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key).status());
        });

        assertEquals(List.of(403, 200), statuses);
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
    void testRequestWithoutChannelHeader() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", key -> read(file, key));

        assertCoded(refused, app);
    }

    @Test
    void testChannelHeaderChangesNothing() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, 4870, "user", "c1", key -> read(file, key));

        assertCoded(refused, app);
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

    // ---- Audit ----

    @Test
    void testRefusalIsAuditedWithTheResource() {
        String app = putApp("star-app", STAR_RW);

        List<String> lines = auditLinesOf("resource_dependency_consent_required", () ->
                assertCoded(throughTheApp(app, "user", key -> read(file, key)), app));

        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("outcome=CONSENT_REQUIRED"), lines.get(0));
        assertTrue(lines.get(0).contains("application_id=" + app), lines.get(0));
        assertTrue(lines.get(0).contains("resource=") && lines.get(0).contains("a.txt"), lines.get(0));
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
        return throughTheApp(app, 4870, authorization, null, withKey);
    }

    private <R> R throughTheApp(String app, int port, String authorization, Function<String, R> withKey) {
        return throughTheApp(app, port, authorization, null, withKey);
    }

    /** Calls the application as {@code authorization}, with the client channel header when {@code channel} is given; returns what its upstream did with its key. */
    private <R> R throughTheApp(String app, int port, String authorization, String channel, Function<String, R> withKey) {
        AtomicReference<R> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                result.set(withKey.apply(request.getHeader("Api-Key")));
                return completion();
            });
            String[] headers = channel == null
                    ? new String[] {"authorization", authorization, "Content-Type", "application/json"}
                    : new String[] {"authorization", authorization, Proxy.HEADER_CLIENT_CHANNEL_ID, channel, "Content-Type", "application/json"};
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null, CHAT_BODY, headers), 200);
        }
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
