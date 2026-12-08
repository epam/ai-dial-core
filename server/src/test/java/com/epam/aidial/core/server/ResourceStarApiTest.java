package com.epam.aidial.core.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * What a per-request key with a covered star does: the initiator's reach, within the star's rights and what the record
 * that covered it still covers.
 */
public class ResourceStarApiTest extends ResourceBaseTest {

    private static final String STAR_RW = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";
    private static final String STAR_R = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]}""";
    private static final String PROMPT = "{\"id\":\"p\",\"folderId\":\"\",\"name\":\"p\",\"content\":\"c\"}";

    private String userBucket;
    private String file;

    @BeforeEach
    void userFile() {
        userBucket = bucketOf("user");
        file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
    }

    @Test
    void testReadOnlyStar() {
        String app = consentedApp("star-app", "read");

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(read(file, key), write(file, key)));

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testNoShare() {
        String app = consentedApp("star-app", "read", "write");

        List<String> permissions = throughTheApp(app, "user", key -> new JsonObject(send(HttpMethod.GET,
                "/v1/metadata/files/" + userBucket + "/a.txt", "permissions=true", "", "api-key", key).body())
                .getJsonArray("permissions").getList());

        assertEquals(Set.of("READ", "WRITE"), Set.copyOf(permissions));
    }

    @Test
    void testApplicationsAndToolsetsReadOnly() {
        String app = consentedApp("star-app", "read", "write");
        String other = "/v1/applications/" + userBucket + "/other-app";
        verify(send(HttpMethod.PUT, other, null, "{\"endpoint\": \"http://localhost:4870/chat/completions\"}", "authorization", "user"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(
                send(HttpMethod.PUT, other, null, "{\"endpoint\": \"http://evil/chat/completions\"}", "api-key", key).status(),
                send(HttpMethod.GET, other, null, "", "api-key", key).status()));

        assertEquals(List.of(403, 200), statuses);
    }

    @Test
    void testRevocationReachesTheNextRequest() {
        String app = consentedApp("star-app", "read");

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key);
            verify(send(HttpMethod.DELETE, "/v1/consent/" + app, null, "", "authorization", "user"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testNarrowedConsent() {
        String app = consentedApp("star-app", "read", "write");

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = write(file, key);
            verify(decide(app, "read"), 200);
            return List.of(before, write(file, key), read(file, key));
        });

        assertEquals(List.of(200, 403, 200), statuses);
    }

    @Test
    void testWithdrawnApproval() {
        String app = "applications/public/star-admin-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, appBody(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key);
            verify(send(HttpMethod.DELETE, "/v1/admin-consent/" + app, null, "", "authorization", "admin"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testStarNotCovered() {
        String app = putApp("star-app", STAR_RW);

        assertEquals(403, (int) throughTheApp(app, "user", key -> read(file, key)));
    }

    @Test
    void testStarOfCalledApplication() {
        String first = consentedApp("first-app", "read");
        String second = consentedAppOn("second-app", 4871, "read");

        assertEquals(200, (int) throughTheApp(first, "user", key -> callWithKey(second, 4871, key, inner -> read(file, inner))));
    }

    @Test
    void testStarOfTheCallingApplicationOnly() {
        String first = consentedApp("first-app", "read");
        String second = putApp("second-app", null, 4871);

        List<Integer> statuses = throughTheApp(first, "user", key -> List.of(read(file, key),
                callWithKey(second, 4871, key, inner -> read(file, inner))));

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testOwnSpaceEveryType() {
        String app = consentedApp("star-app", "read", "write");
        String plain = putApp("plain-app", null, 4871);
        String prompt = "/v1/prompts/" + userBucket + "/p";
        verify(send(HttpMethod.PUT, prompt, null, PROMPT, "authorization", "user"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(write(file, key),
                upload(HttpMethod.PUT, "/v2/projects/" + userBucket + "/p", null, "seed", "api-key", key).status(),
                send(HttpMethod.GET, prompt, null, "", "api-key", key).status()));
        int withoutConsent = throughTheApp(plain, 4871, "user", key -> read(file, key));

        assertEquals(List.of(200, 200, 200), statuses);
        assertEquals(403, withoutConsent);
    }

    @Test
    void testFileInsideTheUsersProject() {
        String app = consentedApp("star-app", "read", "write");
        verify(upload(HttpMethod.PUT, "/v2/projects/" + userBucket + "/p", null, "seed", "authorization", "user"), 200);

        int written = throughTheApp(app, "user", key ->
                upload(HttpMethod.PUT, "/v1/projects/" + userBucket + "/p/files/refs/a.txt", null, "a", "api-key", key).status());

        assertEquals(200, written);
    }

    @Test
    void testShareNotWidened() {
        String adminBucket = bucketOf("admin");
        String shared = "files/" + adminBucket + "/doc.txt";
        verify(upload(HttpMethod.PUT, "/v1/" + shared, null, "d", "authorization", "admin"), 200);
        shareWithUser(shared, "[\"READ\"]");
        String app = consentedApp("star-app", "read", "write");

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(read("/v1/" + shared, key), write("/v1/" + shared, key)));

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testAdministratorsRightsReadOnly() {
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"targetFolder": "public/star-admin/", "resources": [], "rules": [{"source": "roles", "function": "EQUAL", "targets": ["team-x"]}]}
                """, "authorization", "admin");
        verify(created, 200);
        verify(send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode(), "authorization", "admin"), 200);
        String prompt = "/v1/prompts/public/star-admin/p";
        verify(send(HttpMethod.PUT, prompt, null, PROMPT, "authorization", "admin"), 200);
        String app = "applications/public/star-public-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, appBody(STAR_RW), "authorization", "admin"), 200);
        for (String caller : List.of("admin", "user")) {
            verify(send(HttpMethod.POST, "/v1/consent/" + app, null, decision("read", "write"), "authorization", caller), 200);
        }

        AtomicReference<String> listing = new AtomicReference<>();
        List<Integer> admin = throughTheApp(app, "admin", key -> {
            listing.set(send(HttpMethod.GET, "/v1/metadata/prompts/public/", null, "", "api-key", key).body());
            return List.of(send(HttpMethod.GET, prompt, null, "", "api-key", key).status(),
                    send(HttpMethod.PUT, prompt, null, PROMPT, "api-key", key).status());
        });
        int user = throughTheApp(app, "user", key -> send(HttpMethod.GET, prompt, null, "", "api-key", key).status());

        assertEquals(List.of(200, 403), admin);
        assertEquals(403, user);
        assertFalse(listing.get().contains("star-admin"), "the key lists the public bucket as the folder rules show it: " + listing.get());
    }

    @Test
    void testAdministratorsStarKeyCannotApprove() {
        String app = "applications/public/star-public-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, appBody(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, decision("read", "write"), "authorization", "admin"), 200);
        String other = "applications/public/other-app";
        verify(send(HttpMethod.PUT, "/v1/" + other, null, appBody(STAR_RW), "authorization", "admin"), 200);

        int approval = throughTheApp(app, "admin", key ->
                send(HttpMethod.POST, "/v1/admin-consent/" + other, null, reviewedResources(other), "api-key", key).status());

        assertEquals(403, approval);
    }

    @Test
    void testInterceptorInFrontOfStarApplication() {
        String app = "applications/public/star-intercepted-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4870/chat/completions", "display_name": "Star", "resource_dependencies": [%s],
                 "interceptors": ["interceptor1"]}""".formatted(STAR_RW), "authorization", "admin"), 200);
        verify(decide(app, "read"), 200);

        AtomicReference<Integer> byApp = new AtomicReference<>();
        AtomicReference<Integer> byInterceptor = new AtomicReference<>();
        try (TestWebServer appServer = new TestWebServer(4870); TestWebServer interceptorServer = new TestWebServer(4088)) {
            appServer.map(HttpMethod.POST, "/chat/completions", request -> {
                byApp.set(read(file, request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            interceptorServer.map(HttpMethod.POST, "/api/v1/interceptor/handle", request -> {
                String key = request.getHeader("Api-Key");
                byInterceptor.set(read(file, key));
                Response completion = send(HttpMethod.POST, "/openai/deployments/interceptor/chat/completions", null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "api-key", key, "Content-Type", "application/json");
                return TestWebServer.createResponse(completion.status(), completion.body(), "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(200, byApp.get());
        assertEquals(403, byInterceptor.get());
    }

    @Test
    void testStarOnMcpKey() {
        String app = "applications/" + userBucket + "/star-mcp-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"display_name": "Star MCP", "mcp": {"endpoint": "http://localhost:4872/mcp", "transport": "HTTP", "forwardPerRequestKey": true},
                 "resource_dependencies": [%s]}""".formatted(STAR_RW), "authorization", "user"), 200);
        verify(decide(app, "read"), 200);

        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4872)) {
            server.map(HttpMethod.POST, "/mcp", request -> {
                status.set(read(file, request.getHeader(Proxy.HEADER_API_KEY)));
                return TestWebServer.createResponse(200, "{\"result\":\"ok\"}", "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/v1/deployments/" + app + "/mcp", null, "{\"payload\":\"foo\"}",
                    "authorization", "user", "Content-type", "application/json"), 200);
        }

        assertEquals(200, status.get());
    }

    @Test
    void testPassOnThroughPerRequestGrant() {
        String first = consentedApp("first-app", "read", "write");
        String second = putApp("second-app", null, 4871);
        String docs = "files/" + userBucket + "/docs/";

        List<Integer> statuses = throughTheApp(first, "user", key -> {
            verify(send(HttpMethod.POST, "/v1/ops/resource/per-request-permissions/grant", null, """
                    {"receiver": "%s", "resourcePermissions": [{"url": "%s", "permissions": ["READ", "WRITE"]}]}"""
                    .formatted(second, docs), "api-key", key), 200);
            int byReceiver = callWithKey(second, 4871, key, inner -> {
                verify(send(HttpMethod.DELETE, "/v1/consent/" + first, null, "", "authorization", "user"), 200);
                return write("/v1/" + docs + "x.txt", inner);
            });
            return List.of(byReceiver, write("/v1/" + docs + "y.txt", key));
        });

        assertEquals(List.of(200, 403), statuses, "the receiver keeps the grant until its call ends; the star key loses its reach");
    }

    @Test
    void testAdministratorsStarKeyReadsReviewCopy() {
        String adminBucket = bucketOf("admin");
        String source = "files/" + adminBucket + "/review.txt";
        verify(upload(HttpMethod.PUT, "/v1/" + source, null, "r", "authorization", "admin"), 200);
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "r", "targetFolder": "public/reviewed/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/reviewed/review.txt"}]}
                """.formatted(source), "authorization", "admin");
        verify(created, 200);
        String reviewUrl = "/v1/" + new JsonObject(created.body()).getJsonArray("resources").getJsonObject(0).getString("reviewUrl");
        String app = "applications/public/star-public-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, appBody(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, decision("read", "write"), "authorization", "admin"), 200);

        List<Integer> statuses = throughTheApp(app, "admin", key -> List.of(read(reviewUrl, key), write(reviewUrl, key)));

        assertEquals(List.of(200, 403), statuses);
    }

    /** A star key writes in an org unit through its user's role, and still never approves there. */
    public static class OrgUnits extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("orgUnits", new JsonObject().put("enabled", true));
        }

        @Test
        void testStarKeyWritesThroughTheUnitRole() {
            Response rules = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                    {"targetFolder": "public/Acme/", "resources": [], "rules": [{"source": "title", "function": "EQUAL", "targets": ["Manager"]}]}
                    """, "authorization", "admin");
            verify(rules, 200);
            verify(send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                    new JsonObject().put("url", new JsonObject(rules.body()).getString("url")).encode(), "authorization", "admin"), 200);
            verify(send(HttpMethod.POST, "/v1/org-units/public", null, "{\"name\": \"Acme\"}", "authorization", "admin"), 200);
            verify(send(HttpMethod.POST, "/v1/org-units/public/Acme/role-assignments", null,
                    "{\"roleName\": \"admin\", \"subject\": {\"type\": \"claimsPredicate\", \"source\": \"azp\", \"function\": \"EQUAL\", \"targets\": [\"ed\"]}}",
                    "authorization", "admin"), 200);
            String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
            String source = "files/" + adminBucket + "/p.txt";
            verify(upload(HttpMethod.PUT, "/v1/" + source, null, "p", "authorization", "admin"), 200);
            Response pending = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                    {"name": "p", "targetFolder": "public/Acme/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/Acme/p.txt"}]}
                    """.formatted(source), "authorization", "admin");
            verify(pending, 200);
            String publication = new JsonObject().put("url", new JsonObject(pending.body()).getString("url")).encode();
            String edBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "azp:ed").body()).getString("bucket");
            String app = "applications/" + edBucket + "/star-app";
            verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                    {"endpoint": "http://localhost:4870/chat/completions", "display_name": "Star", "resource_dependencies": [%s]}"""
                    .formatted(STAR_RW), "authorization", "azp:ed"), 200);
            verify(send(HttpMethod.POST, "/v1/consent/" + app, null,
                    "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\", \"write\"]}]}}", "authorization", "azp:ed"), 200);

            String plain = "applications/" + edBucket + "/plain-app";
            verify(send(HttpMethod.PUT, "/v1/" + plain, null, """
                    {"endpoint": "http://localhost:4870/chat/completions", "display_name": "Plain"}""", "authorization", "azp:ed"), 200);
            AtomicReference<Integer> withoutConsent = new AtomicReference<>();
            try (TestWebServer server = new TestWebServer(4870)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    withoutConsent.set(upload(HttpMethod.PUT, "/v1/files/public/Acme/c.txt", null, "c", "api-key", request.getHeader("Api-Key")).status());
                    return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(plain), null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "azp:ed", "Content-Type", "application/json"), 200);
            }

            AtomicReference<List<Integer>> statuses = new AtomicReference<>();
            try (TestWebServer server = new TestWebServer(4870)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    String key = request.getHeader("Api-Key");
                    statuses.set(List.of(upload(HttpMethod.PUT, "/v1/files/public/Acme/b.txt", null, "b", "api-key", key).status(),
                            send(HttpMethod.POST, "/v1/ops/publication/approve", null, publication, "api-key", key).status(),
                            send(HttpMethod.POST, "/v1/ops/publication/reject", null, publication, "api-key", key).status(),
                            send(HttpMethod.POST, "/v1/org-units/public/Acme/role-assignments", null,
                                    "{\"roleName\": \"viewer\", \"subject\": {\"type\": \"claimsPredicate\", \"source\": \"azp\", \"function\": \"EQUAL\", \"targets\": [\"x\"]}}",
                                    "api-key", key).status()));
                    String units = send(HttpMethod.GET, "/v1/user/role-assignments", null, "", "api-key", key).body();
                    assertFalse(units.contains("Acme"), "the key lists no units: " + units);
                    return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "azp:ed", "Content-Type", "application/json"), 200);
            }

            assertEquals(403, withoutConsent.get(), "without the consent the key only reads in the unit");
            assertEquals(List.of(200, 403, 403, 403), statuses.get());
            verify(send(HttpMethod.POST, "/v1/ops/publication/approve", null, publication, "authorization", "azp:ed"), 200);
        }
    }

    @Test
    void testStarKeyCannotSignOutOfToolset() {
        String toolset = "toolsets/" + userBucket + "/tools";
        verify(send(HttpMethod.PUT, "/v1/" + toolset, null, TOOLSET_CREATE_REQEUST_BODY, "authorization", "user"), 200);
        String signIn = """
                {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY", "api_key": "Bearer user-secret"}""".formatted(toolset);
        verify(send(HttpMethod.POST, "/v1/ops/toolset/signin", null, signIn, "authorization", "user"), 200);
        String app = consentedApp("star-app", "read", "write");

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(
                send(HttpMethod.POST, "/v1/ops/toolset/signout", null, """
                        {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY"}""".formatted(toolset), "api-key", key).status(),
                send(HttpMethod.POST, "/v1/ops/toolset/signin", null, signIn.replace("user-secret", "app-secret"), "api-key", key).status()));

        assertEquals(List.of(403, 403), statuses);
        verify(send(HttpMethod.POST, "/v1/ops/toolset/signout", null, """
                {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY"}""".formatted(toolset), "authorization", "user"),
                200, "true");
    }

    /** A star key reaches no other user's data through a global reader's rights. */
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
        void testStarKeyOfGlobalReader() {
            String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
            String readerBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "roles:global-reader").body())
                    .getString("bucket");
            String others = "/v1/files/" + adminBucket + "/a.txt";
            String own = "/v1/files/" + readerBucket + "/a.txt";
            verify(upload(HttpMethod.PUT, others, null, "a", "authorization", "admin"), 200);
            verify(upload(HttpMethod.PUT, own, null, "a", "authorization", "roles:global-reader"), 200);
            String app = "applications/" + readerBucket + "/star-app";
            verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                    {"endpoint": "http://localhost:4870/chat/completions", "display_name": "Star", "resource_dependencies": [%s]}"""
                    .formatted(STAR_RW), "authorization", "roles:global-reader"), 200);
            verify(send(HttpMethod.POST, "/v1/consent/" + app, null,
                    "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}", "authorization", "roles:global-reader"), 200);

            AtomicReference<List<Integer>> statuses = new AtomicReference<>();
            try (TestWebServer server = new TestWebServer(4870)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    String key = request.getHeader("Api-Key");
                    statuses.set(List.of(send(HttpMethod.GET, others, null, "", "api-key", key).status(),
                            send(HttpMethod.GET, own, null, "", "api-key", key).status()));
                    return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                            "Content-Type", "application/json");
                });
                verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "roles:global-reader",
                        "Content-Type", "application/json"), 200);
            }

            assertEquals(List.of(403, 200), statuses.get());
        }
    }

    // ---- an application without a list: its star is decided when the key is used ----

    @Test
    void testStarOfApplicationWithoutListReadsAndWrites() {
        String app = putApp("plain-app", null);
        verify(decide(app, "read", "write"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(read(file, key), write(file, key)));

        assertEquals(List.of(200, 200), statuses);
    }

    @Test
    void testStarOfApplicationWithoutListNotConsented() {
        String app = putApp("plain-app", null);

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(read(file, key), write(file, key)));

        assertEquals(List.of(403, 403), statuses);
    }

    @Test
    void testCopyInTheUsersBucketThroughTheStarIsAudited() {
        String app = putApp("plain-app", null);
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            int status = throughTheApp(app, "user", key -> {
                verify(decide(app, "read", "write"), 200);
                return send(HttpMethod.POST, "/v1/ops/resource/copy", null, """
                        {"sourceUrl": "files/%s/a.txt", "destinationUrl": "files/%s/b.txt"}""".formatted(userBucket, userBucket),
                        "api-key", key, "Content-Type", "application/json").status();
            });
            assertEquals(200, status);
        } finally {
            auditLogger.detachAppender(appender);
        }

        List<String> lines = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.startsWith("event=resource_dependency_star_use")).toList();
        assertEquals(1, lines.size(), lines.toString());
    }

    @Test
    void testConsentAfterTheStartReachesTheKey() {
        String app = putApp("plain-app", null);

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key);
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(List.of(403, 200), statuses);
    }

    // ---- an application with a list whose star is not covered when the key is issued: decided when the key is used ----

    @Test
    void testConsentDuringTheCallOfApplicationWithList() {
        String app = putApp("star-app", STAR_RW);

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key);
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key), write(file, key));
        });

        assertEquals(List.of(403, 200, 403), statuses);
    }

    @Test
    void testConsentDuringTheCallOfApplicationWithListWithoutStar() {
        String app = putApp("star-app", """
                {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"]}""");

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = read(file, key);
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(List.of(403, 200), statuses);
    }

    @Test
    void testRequiredStarStillRefusedBeforeTheStart() {
        String app = putApp("star-app", STAR_RW.replace("\"access\"", "\"required\": true, \"access\""));
        AtomicReference<String> keyOfApp = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4870)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                keyOfApp.set(request.getHeader("Api-Key"));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user",
                    "Content-Type", "application/json"), 403);
        }

        assertNull(keyOfApp.get(), "the application is not called");
    }

    @Test
    void testWiderConsentDuringTheCall() {
        String app = consentedApp("star-app", "read");

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = write(file, key);
            verify(decide(app, "read", "write"), 200);
            return List.of(before, write(file, key), read(file, key));
        });

        assertEquals(List.of(403, 200, 200), statuses);
    }

    @Test
    void testListAddedAfterTheStart() {
        String app = putApp("plain-app", null);
        verify(decide(app, "read", "write"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> {
            int before = write(file, key);
            putApp("plain-app", STAR_R);
            return List.of(before, write(file, key), read(file, key));
        });

        assertEquals(List.of(200, 403, 200), statuses);
    }

    @Test
    void testUserMayNoLongerCallTheApplicationWithoutList() {
        // secured-app has no list; the alias a1 admits the user, and then stops doing so
        String outsider = bucketOf("roles:outsider");
        String outsiderFile = "/v1/files/" + outsider + "/a.txt";
        verify(upload(HttpMethod.PUT, outsiderFile, null, "a", "authorization", "roles:outsider"), 200);
        putAlias("a1", "outsider");
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/aliases/public/a1", null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/aliases/public/a1", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""".formatted(document),
                "authorization", "roles:outsider"), 200);

        List<Integer> statuses = throughTheApp("aliases/public/a1", 9876, "roles:outsider", key -> {
            int before = read(outsiderFile, key);
            putAlias("a1", "somebody-else");
            return List.of(before, read(outsiderFile, key));
        });

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testUserMayNoLongerCallTheApplicationWithFullyConsentedStar() {
        // the star is covered in full by the user's consent when the key is issued; the right to call it is read on each request
        verify(send(HttpMethod.PUT, "/v1/applications/public/star-public-app", null, appBody(STAR_RW), "authorization", "admin"), 200);
        putAlias("a1", "user", "applications/public/star-public-app");
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/aliases/public/a1", null, "", "authorization", "user")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/aliases/public/a1", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read", "write"]}]}}""".formatted(document),
                "authorization", "user"), 200);

        List<Integer> statuses = throughTheApp("aliases/public/a1", 4870, "user", key -> {
            int before = read(file, key);
            putAlias("a1", "somebody-else", "applications/public/star-public-app");
            return List.of(before, read(file, key));
        });

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testAliasTheKeyWasIssuedThroughIsDeleted() {
        String outsider = bucketOf("roles:outsider");
        String outsiderFile = "/v1/files/" + outsider + "/a.txt";
        verify(upload(HttpMethod.PUT, outsiderFile, null, "a", "authorization", "roles:outsider"), 200);
        putAlias("a1", "outsider");
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/aliases/public/a1", null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/aliases/public/a1", null, """
                {"consent": %s, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""".formatted(document),
                "authorization", "roles:outsider"), 200);

        List<Integer> statuses = throughTheApp("aliases/public/a1", 9876, "roles:outsider", key -> {
            int before = read(outsiderFile, key);
            verify(send(HttpMethod.DELETE, "/v1/aliases/public/a1", null, "", "authorization", "admin"), 204);
            return List.of(before, read(outsiderFile, key));
        });

        assertEquals(List.of(200, 403), statuses);
    }

    @Test
    void testOwnAttachedFileWithoutConsent() {
        String app = putApp("plain-app", null);
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4870)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                status.set(read(file, request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null, """
                    {"messages":[{"role":"user","content":"hi","custom_content":{"attachments":[{"url":"files/%s/a.txt"}]}}]}"""
                    .formatted(userBucket), "authorization", "user", "Content-Type", "application/json"), 200);
        }

        assertEquals(200, status.get());
    }

    @Test
    void testFullyConsentedStarWithMalformedBodyIsRefusedOnSignOut() {
        String app = consentedApp("star-app", "read", "write");

        Response response = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/toolset/signout", null, "not json", "api-key", key));

        verify(response, 403, "A key with the star cannot sign in to or out of a toolset");
    }

    @Test
    void testAdminApprovedStarWithMalformedBodyIsRefusedOnSignInAndSignOut() {
        String app = "applications/public/star-admin-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, appBody(STAR_RW), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        List<Response> responses = throughTheApp(app, "user", key -> List.of(
                send(HttpMethod.POST, "/v1/ops/toolset/signin", null, "not json", "api-key", key),
                send(HttpMethod.POST, "/v1/ops/toolset/signout", null, "not json", "api-key", key)));

        for (Response response : responses) {
            verify(response, 403, "A key with the star cannot sign in to or out of a toolset");
        }
    }

    @Test
    void testPendingStarWithMalformedBodyIsRefusedOnSignInAndSignOut() {
        String app = putApp("plain-app", null);
        verify(decide(app, "read", "write"), 200);

        List<Integer> statuses = throughTheApp(app, "user", key -> List.of(
                send(HttpMethod.POST, "/v1/ops/toolset/signin", null, "not json", "api-key", key).status(),
                send(HttpMethod.POST, "/v1/ops/toolset/signout", null, "not json", "api-key", key).status()));

        assertEquals(List.of(403, 403), statuses);
    }

    @Test
    void testToolsetSignOutOfApplicationWithoutList() {
        String toolset = "toolsets/" + userBucket + "/tools";
        verify(send(HttpMethod.PUT, "/v1/" + toolset, null, TOOLSET_CREATE_REQEUST_BODY, "authorization", "user"), 200);
        String signOut = """
                {"url": "%s", "credentialsLevel": "USER", "authenticationType": "API_KEY"}""".formatted(toolset);
        String app = putApp("plain-app", null);

        // the guard is for a key whose star gives something: without the consent the key is handled as one without a star
        Response uncovered = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/toolset/signout", null, signOut, "api-key", key));
        verify(decide(app, "read", "write"), 200);
        Response covered = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/toolset/signout", null, signOut, "api-key", key));

        assertFalse(uncovered.body().contains("A key with the star"), uncovered.body());
        verify(covered, 403, "A key with the star cannot sign in to or out of a toolset");
    }

    @Test
    void testSubscriptionWithApplicationKey() {
        String app = putApp("plain-app", null);

        Response refused = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/resource/subscribe", null, """
                {"resources": [{"url": "conversations/%s/c"}]}""".formatted(userBucket), "api-key", key));
        Response invalid = throughTheApp(app, "user", key -> send(HttpMethod.POST, "/v1/ops/resource/subscribe", null, "{}", "api-key", key));

        verify(refused, 403, "Resource is not allowed: conversations/%s/c".formatted(userBucket));
        verify(invalid, 400, "resources list must be provided");
    }

    private String bucketOf(String authorization) {
        return new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", authorization).body()).getString("bucket");
    }

    private String consentedApp(String name, String... rights) {
        return consentedAppOn(name, 4870, rights);
    }

    /** A user's application declaring the star, served on {@code port}, whose star the user consented to with {@code rights}. */
    private String consentedAppOn(String name, int port, String... rights) {
        String app = putApp(name, STAR_RW, port);
        verify(decide(app, rights), 200);
        return app;
    }

    private String putApp(String name, String dependencies) {
        return putApp(name, dependencies, 4870);
    }

    private String putApp(String name, String dependencies, int port) {
        String url = "applications/" + userBucket + "/" + name;
        String section = dependencies == null ? "" : ", \"resource_dependencies\": [" + dependencies + "]";
        verify(send(HttpMethod.PUT, "/v1/" + url, null, """
                {"endpoint": "http://localhost:%d/chat/completions", "display_name": "%s"%s}""".formatted(port, name, section),
                "authorization", "user"), 200);
        return url;
    }

    private static String appBody(String dependencies) {
        return """
                {"endpoint": "http://localhost:4870/chat/completions", "display_name": "Star", "resource_dependencies": [%s]}"""
                .formatted(dependencies);
    }

    private static String decision(String... rights) {
        List<String> quoted = new ArrayList<>();
        for (String right : rights) {
            quoted.add("\"" + right + "\"");
        }
        return "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [" + String.join(", ", quoted) + "]}]}}";
    }

    /** A public alias of {@code secured-app}, whose own roles admit only {@code user}, admitting {@code role}. */
    private void putAlias(String name, String role) {
        putAlias(name, role, "applications/secured-app");
    }

    private void putAlias(String name, String role, String target) {
        verify(send(HttpMethod.PUT, "/v1/aliases/public/" + name, null, """
                {"userRoles": ["%s"], "target": {"path": "%s"}}""".formatted(role, target), "authorization", "admin"), 200);
    }

    private Response decide(String app, String... rights) {
        return send(HttpMethod.POST, "/v1/consent/" + app, null, decision(rights), "authorization", "user");
    }

    private int read(String path, String key) {
        return send(HttpMethod.GET, path, null, "", "api-key", key).status();
    }

    private int write(String path, String key) {
        return upload(HttpMethod.PUT, path, null, "w", "api-key", key).status();
    }

    /** Calls the application as {@code authorization}; returns what its upstream did with the key it received. */
    private <R> R throughTheApp(String app, String authorization, Function<String, R> withKey) {
        return throughTheApp(app, 4870, authorization, withKey);
    }

    private <R> R throughTheApp(String app, int port, String authorization, Function<String, R> withKey) {
        AtomicReference<R> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                result.set(withKey.apply(request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", authorization, "Content-Type", "application/json"), 200);
        }
        return result.get();
    }

    /** Calls {@code app} with an application's key {@code key}; returns what its upstream did with the key it received. */
    private Integer callWithKey(String app, int port, String key, Function<String, Integer> withKey) {
        AtomicReference<Integer> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                result.set(withKey.apply(request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"c\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "api-key", key, "Content-Type", "application/json"), 200);
        }
        return result.get();
    }
}
