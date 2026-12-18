package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.DependencyListApiSupport.Logs;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * {@code POST /v1/ops/resource/list-dependencies} for a caller who is not an explicit admin, through the real server: what the caller reaches in
 * their own bucket, in a shared bucket and in {@code public/}, the deployments their roles admit, the order of the statuses of a root,
 * and what the answer and the log never hold. The policy itself is tested in {@code DependencyAccessPolicyTest}.
 */
public class DependencyListAccessApiTest extends ResourceBaseTest {

    private static final String PATH = DependencyListApiSupport.PATH;

    private Response list(String token, String... roots) {
        return send(HttpMethod.POST, PATH, null, DependencyListApiSupport.rootsRequest(roots), "authorization", token);
    }

    private String bucketOf(String role) throws Exception {
        Response response = send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", role);
        verify(response, 200);
        return ProxyUtil.MAPPER.readTree(response.body()).get("bucket").asText();
    }

    private void store(String blobPath, String json) {
        DependencyListApiSupport.storeJson(dial, blobPath, json);
    }

    private void uploadFile(String role, String path) throws Exception {
        verify(upload(HttpMethod.PUT, "/v1/files/" + bucketOf(role) + "/" + path, null, "content", "authorization", role), 200);
    }

    /** Everyone who is signed in reads {@code folder}, as an approved publication would allow. */
    private void openPublicFolder(String folder) {
        Rule everyone = new Rule();
        everyone.setSource("roles");
        everyone.setFunction(Rule.Function.TRUE);
        dial.getProxy().getRuleService().storeRules(folder, List.of(everyone));
    }

    private void rebuildConfig() {
        ((MergedConfigStore) dial.getProxy().getConfigStore()).rebuildNow();
    }

    private static JsonNode graphOf(Response response) throws Exception {
        verify(response, 200);
        return ProxyUtil.MAPPER.readTree(response.body());
    }

    @Test
    void testOwnApplicationAndItsFileAreListedAsPrivateWithoutTheDecryptedBucket() throws Exception {
        String bucket = bucketOf("user");
        uploadFile("user", "icon.png");
        store("Users/user/applications/own", "{\"endpoint\":\"http://own.invalid\",\"dependencies\":[\"files/" + bucket + "/icon.png\"]}");

        Response response = list("user", "applications/" + bucket + "/own");

        JsonNode graph = graphOf(response);
        assertEquals(List.of("roots", "nodes", "edges"), DependencyListApiSupport.fieldsOf(graph));
        assertEquals("applications/" + bucket + "/own", graph.get("nodes").get(0).get("url").asText());
        assertEquals("private", graph.get("nodes").get(0).get("origin").asText());
        assertEquals("private", graph.get("nodes").get(1).get("origin").asText());
        assertEquals(List.of("files/" + bucket + "/icon.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph), "an edge joins the two");
        assertFalse(response.body().contains("Users/"), "the answer holds no decrypted bucket");
    }

    @Test
    void testSharedApplicationIsListedWithItsPublicDependency() throws Exception {
        openPublicFolder("public/");
        store("public/applications/open", "{\"endpoint\":\"http://open.invalid\"}");
        String shared = userApplicationUrl("admin", "shared");
        store("Users/admin/applications/shared", "{\"endpoint\":\"http://shared.invalid\",\"dependencies\":[\"applications/public/open\"]}");
        shareWithUser(shared, "[\"READ\"]");

        assertEquals(List.of("applications/public/open"), DependencyListApiSupport.describeDependencies(graphOf(list("user", shared))));
    }

    @Test
    void testDependencyTheCallerMayNotReadIsLeftOutWithoutTrace() throws Exception {
        String own = bucketOf("user");
        String other = bucketOf("admin");
        uploadFile("user", "mine.png");
        uploadFile("admin", "theirs.png");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"files/" + other + "/theirs.png\",\"files/"
                + own + "/mine.png\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("user", "applications/" + own + "/app");
            log = logs.text();
        }

        JsonNode graph = graphOf(response);
        assertEquals(List.of("files/" + own + "/mine.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/1]"), DependencyListApiSupport.edgeLines(graph), "no edge to the file that the caller may not read");
        assertFalse(log.contains("pointer=/dependencies/0"), "a hidden dependency leaves no record: " + log);
        assertFalse(response.body().contains("theirs.png"));
    }

    @Test
    void testPublicFolderThatDoesNotAllowTheCallerIsLeftOut() throws Exception {
        openPublicFolder("public/open/");
        Rule adminsOnly = new Rule();
        adminsOnly.setSource("roles");
        adminsOnly.setFunction(Rule.Function.EQUAL);
        adminsOnly.setTargets(List.of("admin"));
        dial.getProxy().getRuleService().storeRules("public/closed/", List.of(adminsOnly));
        verify(upload(HttpMethod.PUT, "/v1/files/public/open/a.txt", null, "a", "authorization", "admin"), 200);
        verify(upload(HttpMethod.PUT, "/v1/files/public/closed/b.txt", null, "b", "authorization", "admin"), 200);
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"files/public/closed/b.txt\","
                + "\"files/public/open/a.txt\"]}");

        assertEquals(List.of("files/public/open/a.txt"), DependencyListApiSupport.describeDependencies(graphOf(list("user", "applications/" + own + "/app"))));
    }

    @Test
    void testDeploymentOfTheConfigurationIsListedOnlyWhenRoleAdmitsTheCaller() throws Exception {
        String own = bucketOf("user");
        // secured-app admits the role "user", gpt-4 only "power-user", and chat-gpt-35-turbo has no roles
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"secured-app\",\"gpt-4\","
                + "\"chat-gpt-35-turbo\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("application:secured-app:file", "model:chat-gpt-35-turbo:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/dependencies/2]"), DependencyListApiSupport.edgeLines(graph),
                "no edge to the Model that the roles do not admit");
    }

    @Test
    void testPlatformModelThatTheRolesAdmitIsListedByItsUrlAndFollowedToItsFile() throws Exception {
        openPublicFolder("public/open/");
        verify(upload(HttpMethod.PUT, "/v1/files/public/open/icon.png", null, "i", "authorization", "admin"), 200);
        store("platform/models/viaplatform", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/chat\",\"icon_url\":\"files/public/open/icon.png\"}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"models/platform/viaplatform\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("models/platform/viaplatform", "files/public/open/icon.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/icon_url]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testEdgeShowsWhichPlatformModelNamesTheInterceptor() throws Exception {
        store("platform/models/guarded", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/chat\",\"interceptors\":[\"interceptor1\"]}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"models/platform/guarded\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("models/platform/guarded", "interceptor:interceptor1:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/interceptors/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testInterceptorIsListed() throws Exception {
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"interceptors\":[\"interceptor1\"]}");

        assertEquals(List.of("interceptor:interceptor1:file"), DependencyListApiSupport.describeDependencies(graphOf(list("user", "applications/" + own + "/app"))));
    }

    @Test
    void testAnotherUsersApplicationIsForbiddenWhetherOrNotItExists() throws Exception {
        String other = bucketOf("admin");
        store("Users/admin/applications/theirs", "{\"endpoint\":\"http://theirs.invalid\"}");

        Response existing = list("user", "applications/" + other + "/theirs");
        Response missing = list("user", "applications/" + other + "/nothing");

        assertEquals(403, existing.status());
        assertEquals(403, missing.status());
        assertEquals(existing.body(), missing.body(), "the answer does not depend on whether the Application exists");
    }

    @Test
    void testMissingRootThatTheCallerMayReadIsNotFound() {
        openPublicFolder("public/");

        verify(list("user", "applications/public/gone"), 404);
    }

    @Test
    void testPlatformRootIsForbidden() {
        store("platform/applications/platform-root", "{\"endpoint\":\"http://root.invalid\"}");
        rebuildConfig();

        verify(list("user", "applications/platform/platform-root"), 403);
        verify(list("user", "applications/platform/gone"), 403);
    }

    @Test
    void testBodyOfListedApplicationNeverReachesAnswerOrLog() throws Exception {
        String own = bucketOf("user");
        store("Users/user/applications/inner", """
                {"endpoint": "http://ENDPOINT-MARKER.invalid", "user_roles": ["ROLE-MARKER"],
                 "routes": {"r": {"paths": ["/a"], "upstreams": [{"endpoint": "http://UPSTREAM-MARKER.invalid", "key": "KEY-MARKER"}]}}}
                """);
        store("Users/user/applications/outer", "{\"endpoint\":\"http://outer.invalid\",\"dependencies\":[\"applications/" + own + "/inner\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("user", "applications/" + own + "/outer");
            log = logs.text();
        }

        assertEquals(List.of("applications/" + own + "/inner"), DependencyListApiSupport.describeDependencies(graphOf(response)));
        for (String marker : List.of("ENDPOINT-MARKER", "ROLE-MARKER", "UPSTREAM-MARKER", "KEY-MARKER")) {
            assertFalse(response.body().contains(marker), marker);
            assertFalse(log.contains(marker), marker);
        }
    }

    @Test
    void testFolderUnderMarkerOfOwnApplicationIsFolderNodeWithEncryptedUrl() throws Exception {
        store("platform/app_type_schemas/kb-type", "{\"$schema\":\"https://dial.epam.com/application_type_schemas/schema#\","
                + "\"$id\":\"https://dial.test/kb-type\",\"dial:applicationTypeDisplayName\":\"KB type\","
                + "\"dial:applicationTypeEditorUrl\":\"https://editor.invalid\",\"dial:applicationTypeViewerUrl\":\"https://viewer.invalid\","
                + "\"dial:applicationTypeCompletionEndpoint\":\"http://completion.invalid\",\"type\":\"object\","
                + "\"properties\":{\"kb\":{\"type\":\"string\",\"dial:file\":true}}}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"application_type_schema_id\":\"https://dial.test/kb-type\","
                + "\"application_properties\":{\"kb\":\"files/" + own + "/docs/\"}}");

        Response response = list("user", "applications/" + own + "/app");

        JsonNode graph = graphOf(response);
        assertEquals(List.of("schemas/platform/kb-type", "files/" + own + "/docs/"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals("{\"id\":2,\"type\":\"folder\",\"url\":\"files/" + own + "/docs/\",\"name\":\"docs\",\"origin\":\"private\"}",
                graph.get("nodes").get(2).toString());
        assertEquals(List.of("0->1 [/application_type_schema_id]", "0->2 [/application_properties/kb]"), DependencyListApiSupport.edgeLines(graph));
        assertFalse(response.body().contains("Users/"), "the answer holds no decrypted bucket");
    }

    @Test
    void testFolderTheCallerMayNotReadIsFolderNode() throws Exception {
        Rule adminsOnly = new Rule();
        adminsOnly.setSource("roles");
        adminsOnly.setFunction(Rule.Function.EQUAL);
        adminsOnly.setTargets(List.of("admin"));
        dial.getProxy().getRuleService().storeRules("public/closed/", List.of(adminsOnly));
        String own = bucketOf("user");
        String other = bucketOf("admin");
        uploadFile("admin", "private/theirs.png");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"files/" + other + "/private/\","
                + "\"files/public/closed/\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("files/" + other + "/private/", "files/public/closed/"), DependencyListApiSupport.describeDependencies(graph),
                "a folder in another user's bucket that is not shared, and a public folder that the rules close, are reported");
        assertEquals("private", graph.get("nodes").get(1).get("origin").asText());
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/dependencies/1]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testFolderNamedByPlatformModelIsHeldBackForTheCaller() throws Exception {
        store("platform/models/withfolder", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/chat\",\"dependencies\":[\"files/public/docs/\"]}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"models/platform/withfolder\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("user", "applications/" + own + "/app");
            log = logs.text();
        }

        JsonNode graph = graphOf(response);
        assertEquals(List.of("models/platform/withfolder"), DependencyListApiSupport.describeDependencies(graph),
                "the user sees the Model by its roles but may not read its body");
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
        assertFalse(log.contains("model:platform:withfolder"), "a folder held back leaves no record: " + log);
    }

    /** A caller whose only standing is a global reader gets nothing more than their own reach. */
    public static class GlobalReader extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject()
                    .put("admin", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("admin")))))
                    .put("globalReader", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("user"))))));
        }

        @Test
        void testGlobalReaderDoesNotSeeModelTheirRolesDoNotAdmit() throws Exception {
            Response bucket = send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user");
            String own = ProxyUtil.MAPPER.readTree(bucket.body()).get("bucket").asText();
            DependencyListApiSupport.storeJson(dial, "Users/user/applications/app",
                    "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"gpt-4\",\"chat-gpt-35-turbo\"]}");

            Response response = send(HttpMethod.POST, PATH, null, DependencyListApiSupport.rootsRequest("applications/" + own + "/app"),
                    "authorization", "user");

            verify(response, 200);
            JsonNode nodes = ProxyUtil.MAPPER.readTree(response.body()).get("nodes");
            assertEquals(2, nodes.size(), response.body());
            assertEquals("chat-gpt-35-turbo", nodes.get(1).get("name").asText());
        }
    }
}
