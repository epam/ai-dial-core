package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.DependencyListApiSupport.Logs;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.service.dependency.RouterTestBodies;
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
    void testFolderTheCallerMayNotReadBecomesNodeWhileFileInItDoesNot() throws Exception {
        String own = bucketOf("user");
        String other = bucketOf("admin");
        uploadFile("admin", "private/theirs.png");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"files/" + other + "/private/\",\"files/"
                + other + "/private/theirs.png\",\"files/" + own + "/mine/\"]}");
        Response response = list("user", "applications/" + own + "/app");

        assertEquals(List.of("files/" + other + "/private/", "files/" + own + "/mine/"), DependencyListApiSupport.describeDependencies(graphOf(response)),
                "a folder is a node without a check of the right on it, a file in it is not");
        assertFalse(response.body().contains("Users/"), "the bucket of a folder is encrypted");
    }

    @Test
    void testFolderInReviewBucketIsLeftOutWhoeverOwnsIt() throws Exception {
        String own = bucketOf("user");
        String review = encryptionService.encrypt("Users/admin/publications/p1/");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"files/" + review + "/dir/\",\"files/" + own
                + "/mine/\"]}");
        Response response = list("user", "applications/" + own + "/app");

        assertEquals(List.of("files/" + own + "/mine/"), DependencyListApiSupport.describeDependencies(graphOf(response)),
                "a folder is not asked for the right to read, so a review copy is never named by one");
        assertFalse(response.body().contains(review));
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
    void testOwnToolSetIsRootWithItsFile() throws Exception {
        String bucket = bucketOf("user");
        uploadFile("user", "icon.png");
        store("Users/user/toolsets/own", "{\"endpoint\":\"http://own.invalid/mcp\",\"dependencies\":[\"files/" + bucket + "/icon.png\"]}");

        JsonNode graph = graphOf(list("user", "toolsets/" + bucket + "/own"));

        assertEquals("toolset", graph.get("nodes").get(0).get("type").asText());
        assertEquals("private", graph.get("nodes").get(0).get("origin").asText());
        assertEquals(List.of("files/" + bucket + "/icon.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicToolSetIsRootWhenTheCallerMayReadItWhateverItsRoles() throws Exception {
        openPublicFolder("public/");
        store("public/toolsets/open", "{\"endpoint\":\"http://open.invalid/mcp\",\"user_roles\":[\"a-role-that-the-user-lacks\"]}");

        JsonNode graph = graphOf(list("user", "toolsets/public/open"));

        assertEquals("{\"id\":0,\"type\":\"toolset\",\"url\":\"toolsets/public/open\",\"name\":\"open\",\"origin\":\"public\"}",
                graph.get("nodes").get(0).toString());
    }

    @Test
    void testPlatformModelAndInterceptorRootsAreForbiddenWhetherOrNotTheyExist() {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/interceptors/i", "{\"endpoint\":\"http://i.invalid\"}");

        Response model = list("user", "models/platform/m");
        Response missingModel = list("user", "models/platform/gone");
        Response interceptor = list("user", "interceptors/platform/i");
        Response missingInterceptor = list("user", "interceptors/platform/gone");

        for (Response response : List.of(model, missingModel, interceptor, missingInterceptor)) {
            assertEquals(403, response.status());
        }
        assertEquals(model.body(), missingModel.body(), "the answer does not depend on whether the Model exists");
        assertEquals(interceptor.body(), missingInterceptor.body(), "the answer does not depend on whether the Interceptor exists");
    }

    @Test
    void testPlatformRouterRootIsForbiddenWhetherOrNotItExists() {
        store("platform/routers/r", RouterTestBodies.routerBody());

        Response existing = list("user", "routers/platform/r");
        Response missing = list("user", "routers/platform/gone");

        assertEquals(403, existing.status());
        assertEquals(403, missing.status());
        assertEquals(existing.body(), missing.body(), "the answer does not depend on whether the Router exists");
    }

    @Test
    void testRouterNamedByUserApplicationIsListedWhenItsRolesAdmitTheUser() throws Exception {
        store("platform/routers/open", "{\"baseUrl\":\"http://router.invalid\"}");
        store("platform/routers/hidden", "{\"baseUrl\":\"http://router.invalid\",\"user_roles\":[\"power-user\"]}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"routers/platform/open\",\"routers/platform/hidden\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("routers/platform/open"), DependencyListApiSupport.describeDependencies(graph), "the Router that the roles do not admit is left out");
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPlatformAliasIsListedWhenItsRolesAdmitTheUser() throws Exception {
        store("platform/aliases/open", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        store("platform/aliases/hidden", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"},\"user_roles\":[\"power-user\"]}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"aliases/platform/open\",\"aliases/platform/hidden\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("aliases/platform/open", "model:chat-gpt-35-turbo:file"), DependencyListApiSupport.describeDependencies(graph),
                "the alias that the roles do not admit is left out");
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testAliasWithoutRolesIsListedAndTargetOfOtherRolesIsNot() throws Exception {
        store("platform/models/restricted", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\",\"user_roles\":[\"power-user\"]}");
        store("platform/aliases/open", "{\"target\":{\"path\":\"models/restricted\"}}");
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"aliases/platform/open\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("aliases/platform/open"), DependencyListApiSupport.describeDependencies(graph), "the target is decided on its own, by its own roles");
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasIsListedWhenTheCallerMayReadItWhateverItsRoles() throws Exception {
        store("public/aliases/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"},\"userRoles\":[\"power-user\"]}");
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"aliases/public/fast\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("aliases/public/fast", "model:chat-gpt-35-turbo:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasInFolderIsNotAnAlias() throws Exception {
        store("public/aliases/team/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"aliases/public/team/fast\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph), "an alias lies directly in aliases/public/");
        assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasIsNotFoundByShortName() throws Exception {
        openPublicFolder("public/");
        store("public/aliases/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"fast\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph), "the merged configuration does not hold a public alias");
    }

    @Test
    void testLinksOfRouterAreDecidedTargetByTargetForUser() throws Exception {
        store("platform/models/m1", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/models/m2", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\",\"user_roles\":[\"power-user\"]}");
        store("platform/routers/r", RouterTestBodies.routerBody("models/platform/m1", "models/platform/m2"));
        rebuildConfig();
        String own = bucketOf("user");
        store("Users/user/applications/app", "{\"endpoint\":\"http://app.invalid\",\"dependencies\":[\"routers/platform/r\"]}");

        JsonNode graph = graphOf(list("user", "applications/" + own + "/app"));

        assertEquals(List.of("routers/platform/r", "models/platform/m1"), DependencyListApiSupport.describeDependencies(graph),
                "the Model that the roles do not admit is not disclosed by the Router that links it");
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/resource_dependencies/0/target/url]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPlatformAliasRootIsForbiddenWhetherOrNotItExists() {
        store("platform/aliases/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        rebuildConfig();

        Response existing = list("user", "aliases/platform/fast");
        Response missing = list("user", "aliases/platform/gone");

        assertEquals(403, existing.status());
        assertEquals(403, missing.status());
        assertEquals(existing.body(), missing.body(), "the answer does not depend on whether the Alias exists");
    }

    @Test
    void testPublicAliasRootIsListedWhenTheCallerMayReadItWhateverItsRoles() throws Exception {
        store("public/aliases/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"},\"userRoles\":[\"power-user\"]}");

        JsonNode graph = graphOf(list("user", "aliases/public/fast"));

        assertEquals("[0]", graph.get("roots").toString());
        assertEquals("public", graph.get("nodes").get(0).get("origin").asText());
        assertEquals(List.of("model:chat-gpt-35-turbo:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasRootThatDoesNotExistIsNotFound() {
        verify(list("user", "aliases/public/gone"), 404);
    }

    @Test
    void testAliasRootInFolderAndInUserBucketIsForbidden() throws Exception {
        store("public/aliases/team/fast", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        String bucket = bucketOf("user");

        verify(list("user", "aliases/public/team/fast"), 403);
        verify(list("user", "aliases/" + bucket + "/mine"), 403);
    }

    @Test
    void testAliasRootInUserBucketIsBadRequestForAnAdmin() throws Exception {
        String bucket = bucketOf("user");

        Response response = list("admin", "aliases/" + bucket + "/mine");

        assertEquals(400, response.status());
        assertEquals("resources[0] is in a location that does not hold its type", response.body(), "no user bucket holds an Alias");
    }

    @Test
    void testTypeThatNoUserBucketHoldsIsBadRequestForAnAdminWithTheMessageOfTheLocation() throws Exception {
        String bucket = bucketOf("user");

        for (String type : List.of("models", "interceptors", "routers")) {
            Response response = list("admin", type + "/" + bucket + "/x");

            assertEquals(400, response.status(), type);
            assertEquals("resources[0] is in a location that does not hold its type", response.body(), type);
        }
    }

    @Test
    void testModelInUserBucketIsForbidden() throws Exception {
        String bucket = bucketOf("user");

        verify(list("user", "models/" + bucket + "/m"), 403);
    }

    @Test
    void testModelInPublicIsForbiddenWhetherOrNotItExists() {
        store("public/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        openPublicFolder("public/");

        Response existing = list("user", "models/public/m");
        Response missing = list("user", "models/public/gone");

        assertEquals(403, existing.status());
        assertEquals(403, missing.status());
        assertEquals(existing.body(), missing.body(), "the answer does not depend on whether the Model exists");
    }

    @Test
    void testMissingPublicToolSetIsNotFoundWithResourceText() {
        openPublicFolder("public/");

        Response response = list("user", "toolsets/public/gone");

        assertEquals(404, response.status());
        assertEquals("A selected resource does not exist", response.body());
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
}
