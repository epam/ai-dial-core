package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import com.epam.aidial.core.server.DependencyListApiSupport.Logs;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.InvitationLink;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser;
import com.epam.aidial.core.server.service.dependency.RouterTestBodies;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import org.apache.hc.client5.http.classic.methods.HttpUriRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.InputStreamEntity;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code POST /v1/ops/resource/list-dependencies} end to end through the real server: the route, the shape of the answer for an explicit admin, a root
 * that is not usable, and the findings that never fail the request. The walk itself is tested in {@code DependencyWalkerTest}.
 */
public class DependencyListApiTest extends ResourceBaseTest {

    private static final String PATH = DependencyListApiSupport.PATH;

    private Response list(String token, String body) {
        return send(HttpMethod.POST, PATH, null, body, "authorization", token);
    }

    /** The client does not know the length of a stream, so it sends the body in chunks and no Content-Length: the size is known once it is read. */
    private Response listChunked(String token, String body) throws Exception {
        HttpUriRequest request = new HttpUriRequestBase("POST", URI.create("http://127.0.0.1:" + serverPort + PATH));
        request.setHeader("authorization", token);
        request.setEntity(new InputStreamEntity(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)), -1, ContentType.APPLICATION_JSON));
        return client.execute(request, ResourceBaseTest::toResponse);
    }

    private void store(String blobPath, String json) {
        DependencyListApiSupport.storeJson(dial, blobPath, json);
    }

    /** A blob stored as it is reaches the merged configuration, which finds a short name and the target of a link, at the next rebuild. */
    private void rebuildConfig() {
        ((MergedConfigStore) dial.getProxy().getConfigStore()).rebuildNow();
    }

    @Test
    void testRouteAnswersWithTheGraphOfTheRoots() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/dep\"]}");
        store("platform/applications/dep", "{\"endpoint\":\"http://dep.invalid\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("roots", "nodes", "edges"), DependencyListApiSupport.fieldsOf(graph));
        assertEquals("[0]", graph.get("roots").toString());
        assertEquals(2, graph.get("nodes").size());
        assertEquals(List.of("id", "type", "url", "name", "origin"), DependencyListApiSupport.fieldsOf(graph.get("nodes").get(0)));
        assertEquals("{\"id\":0,\"type\":\"application\",\"url\":\"applications/platform/root\",\"name\":\"root\",\"origin\":\"platform\"}",
                graph.get("nodes").get(0).toString());
        assertEquals(1, graph.get("edges").size());
        assertEquals(List.of("from", "to", "pointers"), DependencyListApiSupport.fieldsOf(graph.get("edges").get(0)));
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
        assertEquals(List.of("applications/platform/dep"), DependencyListApiSupport.describeDependencies(graph));
    }

    @Test
    void testTwoRootsThatShareDependenciesAreOneGraphWithEveryPointer() throws Exception {
        store("platform/applications/support-bot", "{\"endpoint\":\"http://bot.invalid\",\"interceptors\":[\"interceptor1\"],"
                + "\"dependencies\":[\"applications/platform/summarizer\"]}");
        store("platform/applications/summarizer", "{\"endpoint\":\"http://sum.invalid\",\"interceptors\":[\"interceptor1\"],"
                + "\"dependencies\":[\"models/platform/gpt-4o\",\"models/platform/gpt-4o\"]}");
        store("platform/models/gpt-4o", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/support-bot",
                "applications/platform/summarizer"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("[0,1]", graph.get("roots").toString());
        assertEquals(4, graph.get("nodes").size(), "the shared interceptor and model are one node each");
        assertEquals("{\"id\":2,\"type\":\"interceptor\",\"url\":null,\"name\":\"interceptor1\",\"origin\":\"file\"}",
                graph.get("nodes").get(2).toString());
        assertEquals("{\"id\":3,\"type\":\"model\",\"url\":\"models/platform/gpt-4o\",\"name\":\"gpt-4o\",\"origin\":\"platform\"}",
                graph.get("nodes").get(3).toString());
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/interceptors/0]", "1->2 [/interceptors/0]",
                "1->3 [/dependencies/0, /dependencies/1]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testEntityOfTheFileConfigurationHasNoUrlAndIsIdentifiedByTypeNameAndOrigin() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"interceptors\":[\"interceptor1\"],"
                + "\"dependencies\":[\"chat-gpt-35-turbo\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode nodes = ProxyUtil.MAPPER.readTree(response.body()).get("nodes");
        assertEquals(3, nodes.size(), response.body());
        List<String> found = new ArrayList<>();
        for (int i = 1; i < nodes.size(); i++) {
            JsonNode node = nodes.get(i);
            assertEquals(List.of("id", "type", "url", "name", "origin"), DependencyListApiSupport.fieldsOf(node));
            assertTrue(node.get("url").isNull());
            assertEquals("file", node.get("origin").asText());
            found.add(node.get("type").asText() + ":" + node.get("name").asText());
        }
        assertEquals(Set.of("interceptor:interceptor1", "model:chat-gpt-35-turbo"), Set.copyOf(found));
    }

    @Test
    void testModelInFolderOfPlatformIsListedByItsBlobPathAndFollowed() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"foldered\"]}");
        store("platform/models/team/foldered", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\","
                + "\"dependencies\":[\"applications/platform/leaf\"]}");
        store("platform/applications/leaf", "{\"endpoint\":\"http://leaf.invalid\"}");
        ((MergedConfigStore) dial.getProxy().getConfigStore()).rebuildNow();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        assertEquals(List.of("models/platform/team/foldered", "applications/platform/leaf"),
                DependencyListApiSupport.describeDependencies(ProxyUtil.MAPPER.readTree(response.body())),
                "the model is listed at the blob in its folder, and what it refers to is followed");
    }

    @Test
    void testToolSetOfThePlatformIsListedWithItsReferences() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"toolsets/platform/search\"]}");
        store("platform/toolsets/search", "{\"endpoint\":\"http://search.invalid/mcp\",\"dependencies\":[\"applications/platform/helper\"]}");
        store("platform/applications/helper", "{\"endpoint\":\"http://helper.invalid\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        assertEquals(List.of("toolsets/platform/search", "applications/platform/helper"),
                DependencyListApiSupport.describeDependencies(ProxyUtil.MAPPER.readTree(response.body())));
    }

    @Test
    void testUrlOfListedResourceIsAcceptedAsRootOfTheNextRequest() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/dep\"]}");
        store("platform/applications/dep", "{\"endpoint\":\"http://dep.invalid\",\"dependencies\":[\"applications/platform/leaf\"]}");
        store("platform/applications/leaf", "{\"endpoint\":\"http://leaf.invalid\"}");
        Response first = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
        String url = ProxyUtil.MAPPER.readTree(first.body()).get("nodes").get(1).get("url").asText();

        Response second = list("admin", DependencyListApiSupport.rootsRequest(url));

        verify(second, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(second.body());
        assertEquals(url, graph.get("nodes").get(0).get("url").asText());
        assertEquals(List.of("applications/platform/leaf"), DependencyListApiSupport.describeDependencies(graph));
    }

    @Test
    void testMissingFileIsNotListedAndDoesNotFailTheRequest() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"icon_url\":\"files/public/a/gone.png\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(0, graph.get("edges").size());
    }

    @Test
    void testRequestOfTheMostRootsIsAnsweredAndOneMoreIsRefusedBeforeAnyWalk() {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\"}");
        String[] most = new String[DependencyRequestParser.MAX_ROOTS];
        Arrays.fill(most, "applications/platform/root");
        String[] oneMore = Arrays.copyOf(most, most.length + 1);
        oneMore[most.length] = "applications/platform/root";

        verify(list("admin", DependencyListApiSupport.rootsRequest(most)), 200);

        Response refused = list("admin", DependencyListApiSupport.rootsRequest(oneMore));
        assertEquals(400, refused.status());
        assertTrue(refused.body().contains("resources must hold at most " + DependencyRequestParser.MAX_ROOTS), refused.body());
        assertEquals(400, list("user", DependencyListApiSupport.rootsRequest(oneMore)).status(), "the caller's standing does not matter");
    }

    @Test
    void testBodyOverTheLimitIsRefusedBeforeItIsParsedWhateverItHolds() throws Exception {
        // a field other than resources is a 400 for a body of the right size: the size is judged first
        String oversized = "{\"resources\":[{\"url\":\"applications/platform/root\"}],\"pad\":\""
                + "x".repeat(DependencyRequestParser.MAX_BODY_BYTES) + "\"}";

        for (Response refused : List.of(list("admin", oversized), listChunked("admin", oversized))) {
            assertEquals(413, refused.status(), refused.body());
            assertTrue(refused.body().contains(String.valueOf(DependencyRequestParser.MAX_BODY_BYTES)), refused.body());
            assertFalse(refused.body().contains("xxxx"), "the answer does not repeat the body");
        }
        assertEquals(413, list("user", oversized).status(), "the caller's standing does not matter");
    }

    @Test
    void testChunkedBodyOverTheLimitIsRefusedAsItArrivesAndTheConnectionIsClosed() throws Exception {
        // far over the limit, so that a server that waited for the end of the body would hold all of it
        String oversized = "x".repeat(3 * 1024 * 1024);

        Response refused = listChunked("admin", oversized);

        assertEquals(413, refused.status(), refused.body());
        assertTrue(refused.body().contains(String.valueOf(DependencyRequestParser.MAX_BODY_BYTES)), refused.body());
        assertTrue(refused.headers().entrySet().stream()
                        .anyMatch(header -> header.getKey().equalsIgnoreCase("connection") && header.getValue().equalsIgnoreCase("close")),
                "the connection is closed after the answer: " + refused.headers());
        assertEquals(400, list("admin", "").status(), "the server answers the next request");
    }

    @Test
    void testBodyOfExactlyTheLimitIsAnswered() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\"}");
        String request = DependencyListApiSupport.rootsRequest("applications/platform/root");
        String atLimit = request + " ".repeat(DependencyRequestParser.MAX_BODY_BYTES - request.length()); // ASCII only, so bytes are chars

        verify(list("admin", atLimit), 200);
        verify(listChunked("admin", atLimit), 200);
    }

    @Test
    void testFindingsDoNotFailTheRequestAndTheLogHoldsNoValue() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/gone\","
                + "\"models/public/not-supported\",\"https://user:secret@example.com/x?token=abc\",\"sk-abc123\"]}");
        Response response;
        String log;
        List<String> infos;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
            log = logs.text();
            infos = logs.lines(Level.INFO, "Dependency list: a reference is not followed");
        }

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph), "what is not followed is not a node");
        assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph), "and has no edge");
        assertEquals(1, infos.size(), "an external URL is the one finding at INFO: " + infos);
        assertTrue(infos.get(0).contains("pointer=/dependencies/2 reason=external"), infos.toString());
        assertTrue(log.contains("pointer=/dependencies/0 reason=missing"), log);
        assertTrue(log.contains("pointer=/dependencies/1 reason=unsupported"), log);
        assertTrue(log.contains("pointer=/dependencies/3 reason=missing"), log);
        assertFalse(log.contains("secret@") || log.contains("token=abc") || log.contains("sk-abc123"), "the log holds no value of a reference");
    }

    private String bucketOf(String role) throws Exception {
        Response response = send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", role);
        verify(response, 200);
        return ProxyUtil.MAPPER.readTree(response.body()).get("bucket").asText();
    }

    /** Shares {@code url}, which "user" owns, with "admin" through an accepted invitation link. */
    private void shareWithAdmin(String url) {
        Response response = send(HttpMethod.POST, "/v1/ops/resource/share/create", null, """
                {"invitationType": "link", "resources": [{"url": "%s", "permissions": ["READ"]}]}
                """.formatted(url), "authorization", "user");
        verify(response, 200);
        InvitationLink link = ProxyUtil.convertToObject(response.body(), InvitationLink.class);
        verify(send(HttpMethod.GET, link.invitationLink(), "accept=true", null, "authorization", "admin"), 200);
    }

    @Test
    void testRootInAnotherUsersBucketIsRefusedForExplicitAdminWhetherOrNotItExists() throws Exception {
        store("Users/user/applications/own", "{\"endpoint\":\"http://own.invalid\"}");
        String existing = userApplicationUrl("user", "own");
        String missing = userApplicationUrl("user", "nothing");

        Response present = list("admin", DependencyListApiSupport.rootsRequest(existing));
        Response absent = list("admin", DependencyListApiSupport.rootsRequest(missing));

        assertEquals(400, present.status());
        assertEquals(400, absent.status());
        assertEquals(present.body(), absent.body(), "the answer does not depend on whether the Application exists");
        assertFalse(present.body().contains(existing), "the answer does not repeat the URL");
        assertTrue(present.body().contains("resources[0] must be in public/, platform/ or a bucket you may read"), present.body());
    }

    @Test
    void testExplicitAdminListsApplicationInTheirOwnBucketWithItsFileAndPlatformModelTheirRolesDoNotAdmit() throws Exception {
        String bucket = bucketOf("admin");
        verify(upload(HttpMethod.PUT, "/v1/files/" + bucket + "/icon.png", null, "content", "authorization", "admin"), 200);
        store("platform/models/restricted", "{\"type\":\"chat\",\"endpoint\":\"http://m.invalid/v1\",\"user_roles\":[\"nobody-has-this\"]}");
        store("Users/admin/applications/mine", "{\"endpoint\":\"http://mine.invalid\",\"dependencies\":[\"files/" + bucket
                + "/icon.png\",\"models/platform/restricted\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/" + bucket + "/mine"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("applications/" + bucket + "/mine", graph.get("nodes").get(0).get("url").asText());
        assertEquals(List.of("files/" + bucket + "/icon.png", "models/platform/restricted"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/dependencies/1]"), DependencyListApiSupport.edgeLines(graph));
        assertFalse(response.body().contains("Users/"), "the answer holds no decrypted bucket");
    }

    @Test
    void testExplicitAdminListsSharedApplicationAndLeavesOutWhatTheyMayNotRead() throws Exception {
        String owner = bucketOf("user");
        verify(upload(HttpMethod.PUT, "/v1/files/" + owner + "/private.png", null, "content", "authorization", "user"), 200);
        store("public/applications/open", "{\"endpoint\":\"http://open.invalid\"}");
        store("Users/user/applications/shared", "{\"endpoint\":\"http://shared.invalid\",\"dependencies\":[\"files/" + owner
                + "/private.png\",\"applications/public/open\"]}");
        String shared = "applications/" + owner + "/shared";
        shareWithAdmin(shared);

        Response response = list("admin", DependencyListApiSupport.rootsRequest(shared));

        verify(response, 200);
        assertEquals(List.of("applications/public/open"), DependencyListApiSupport.describeDependencies(ProxyUtil.MAPPER.readTree(response.body())),
                "the file is in a bucket that is not shared with the admin: admin standing does not widen the list");
    }

    @Test
    void testRootInReviewBucketIsRefusedForExplicitAdminWhoseverItIsAndWhetherOrNotItExists() throws Exception {
        for (String owner : List.of("admin", "user")) {
            String bucket = encryptionService.encrypt("Users/" + owner + "/publications/p1/");
            store("Users/" + owner + "/publications/p1/applications/reviewed", "{\"endpoint\":\"http://reviewed.invalid\"}");
            String existing = "applications/" + bucket + "/reviewed";
            String missing = "applications/" + bucket + "/nothing";

            Response present = list("admin", DependencyListApiSupport.rootsRequest(existing));
            Response absent = list("admin", DependencyListApiSupport.rootsRequest(missing));

            assertEquals(400, present.status(), owner + ": a review copy is not a user bucket, whoever owns it");
            assertEquals(400, absent.status(), owner);
            assertEquals(present.body(), absent.body(), owner + ": the answer does not depend on whether the Application exists");
        }
    }

    @Test
    void testRootInBucketOfUserWhoseIdContainsPublicationsIsRefusedForExplicitAdmin() throws Exception {
        store("Users/team-publications-admin/applications/own", "{\"endpoint\":\"http://own.invalid\"}");
        String url = "applications/" + encryptionService.encrypt("Users/team-publications-admin/") + "/own";

        Response response = list("admin", DependencyListApiSupport.rootsRequest(url));

        assertEquals(400, response.status(), "the rule that grants an admin READ on review copies takes this bucket for one, so admin standing must not reach it");
    }

    @Test
    void testMissingRootInTheAdminsOwnBucketIsNotFound() throws Exception {
        verify(list("admin", DependencyListApiSupport.rootsRequest(userApplicationUrl("admin", "gone"))), 404);
    }

    @Test
    void testFolderBecomesNodeAndIsNotRoot() throws Exception {
        String bucket = bucketOf("admin");
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"files/public/dir/\",\"files/" + bucket
                + "/mine/\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("files/public/dir/", "files/" + bucket + "/mine/"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/dependencies/1]"), DependencyListApiSupport.edgeLines(graph));
        assertEquals("{\"id\":1,\"type\":\"file\",\"url\":\"files/public/dir/\",\"name\":\"dir\",\"origin\":\"public\"}",
                graph.get("nodes").get(1).toString());
        assertFalse(response.body().contains("Users/"), "the bucket of a folder is encrypted");

        verify(list("admin", DependencyListApiSupport.rootsRequest("files/public/dir/")), 400);
    }

    @Test
    void testModelOfThePlatformIsRootForAnAdmin() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\",\"interceptors\":[\"interceptor1\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("models/platform/m"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("[0]", graph.get("roots").toString());
        assertEquals("{\"id\":0,\"type\":\"model\",\"url\":\"models/platform/m\",\"name\":\"m\",\"origin\":\"platform\"}", graph.get("nodes").get(0).toString());
        assertEquals(List.of("interceptor:interceptor1:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/interceptors/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testInterceptorOfThePlatformIsRootForAnAdmin() throws Exception {
        store("platform/interceptors/i", "{\"endpoint\":\"http://i.invalid\",\"dependencies\":[\"models/platform/m\"]}");
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("interceptors/platform/i"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("interceptor", graph.get("nodes").get(0).get("type").asText());
        assertEquals(List.of("models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testRouterOfThePlatformIsRootForAnAdmin() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/routers/r", RouterTestBodies.routerBody("models/platform/m"));
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("routers/platform/r"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("[0]", graph.get("roots").toString());
        assertEquals("{\"id\":0,\"type\":\"router\",\"url\":\"routers/platform/r\",\"name\":\"r\",\"origin\":\"platform\"}", graph.get("nodes").get(0).toString());
        assertEquals(List.of("models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/resource_dependencies/0/target/url]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testRouterLinkedToFileModelAndToAliasListsBoth() throws Exception {
        store("public/aliases/a", "{\"target\":{\"path\":\"models/chat-gpt-35-turbo\"}}");
        store("platform/routers/r", RouterTestBodies.routerBody("models/platform/chat-gpt-35-turbo", "aliases/public/a"));
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("routers/platform/r"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("model:chat-gpt-35-turbo:file", "aliases/public/a"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/resource_dependencies/0/target/url]", "0->2 [/resource_dependencies/1/target/url]", "2->1 [/target/path]"),
                DependencyListApiSupport.edgeLines(graph), "the alias reaches the Model that the Router links, so the Model is one node");
    }

    @Test
    void testRouterLinkWithShortNameOrMalformedUrlIsLoggedAsUnsupported() throws Exception {
        store("platform/routers/r", RouterTestBodies.routerBody("gpt", "models/platform/%ZZ"));
        Response response;
        List<String> warnings;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("routers/platform/r"));
            warnings = logs.lines(Level.WARN, "Dependency list: a reference is not followed");
        }

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph));
        assertEquals(2, warnings.size(), warnings.toString());
        for (int i = 0; i < warnings.size(); i++) {
            assertTrue(warnings.get(i).contains("pointer=/resource_dependencies/" + i + "/target/url reason=unsupported"), warnings.toString());
        }
    }

    @Test
    void testAliasOfThePlatformIsListedWithItsTarget() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/aliases/fast", "{\"target\":{\"path\":\"models/m\"}}");
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"fast\"]}");
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("{\"id\":1,\"type\":\"alias\",\"url\":\"aliases/platform/fast\",\"name\":\"fast\",\"origin\":\"platform\"}", graph.get("nodes").get(1).toString());
        assertEquals(List.of("aliases/platform/fast", "models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasIsListedByUrlWithItsTarget() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("public/aliases/b", "{\"target\":{\"path\":\"models/m\"}}");
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"aliases/public/b\"]}");
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("public", graph.get("nodes").get(1).get("origin").asText());
        assertEquals(List.of("aliases/public/b", "models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPlatformAliasAsRootIsListedWithItsTarget() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/aliases/fast", "{\"target\":{\"path\":\"models/m\"}}");
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("aliases/platform/fast"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("[0]", graph.get("roots").toString());
        assertEquals("{\"id\":0,\"type\":\"alias\",\"url\":\"aliases/platform/fast\",\"name\":\"fast\",\"origin\":\"platform\"}", graph.get("nodes").get(0).toString());
        assertEquals(List.of("models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testPublicAliasAsRootIsListedWithItsTarget() throws Exception {
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("public/aliases/b", "{\"target\":{\"path\":\"models/m\"}}");
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("aliases/public/b"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("public", graph.get("nodes").get(0).get("origin").asText());
        assertEquals(List.of("models/platform/m"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/target/path]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testAliasThatDoesNotExistAsRootIsNotFound() throws Exception {
        rebuildConfig();

        Response platformAlias = list("admin", DependencyListApiSupport.rootsRequest("aliases/platform/gone"));
        Response publicAlias = list("admin", DependencyListApiSupport.rootsRequest("aliases/public/gone"));

        assertEquals(404, platformAlias.status());
        assertEquals(404, publicAlias.status());
    }

    @Test
    void testPublicAliasThatTheRuntimeIgnoresAsRootIsNotFound() throws Exception {
        store("platform/routers/r", RouterTestBodies.routerBody());
        store("public/aliases/bad", "{\"target\":{\"path\":\"routers/r\"}}");
        rebuildConfig();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("aliases/public/bad"));

        assertEquals(404, response.status());
    }

    @Test
    void testPublicAliasWithAnUnboundBodyIsMissingAsDependencyAndRoot() throws Exception {
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"aliases/public/bad\"]}");
        for (String body : List.of("{ sk-private-marker not json", "[]", "{\"target\":true}")) {
            store("public/aliases/bad", body);
            Response dependency;
            Response root;
            String log;
            List<String> warnings;
            try (Logs logs = new Logs()) {
                dependency = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a"));
                root = list("admin", DependencyListApiSupport.rootsRequest("aliases/public/bad"));
                warnings = logs.lines(Level.WARN, "Dependency list: a reference is not followed");
                log = logs.text();
            }

            verify(dependency, 200);
            JsonNode graph = ProxyUtil.MAPPER.readTree(dependency.body());
            assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph));
            assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph));
            assertEquals(1, warnings.size(), warnings.toString());
            assertTrue(warnings.get(0).contains("pointer=/dependencies/0 reason=missing"), warnings.toString());
            assertEquals(404, root.status());
            assertEquals("A selected resource does not exist", root.body());
            assertFalse(log.contains("sk-private-marker"), "the dependency-list log holds nothing of the Alias body");
        }
    }

    @Test
    void testAliasInFolderAsRootIsRefusedForAnAdminWithTheMessageOfTheLocation() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a", "aliases/public/team/x"));

        assertEquals(400, response.status());
        assertEquals("resources[1] is in a location that does not hold its type", response.body());
    }

    @Test
    void testRouterInPublicIsRefusedForAnAdminWithTheMessageOfTheLocation() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("routers/public/r"));

        assertEquals(400, response.status());
        assertEquals("resources[0] is in a location that does not hold its type", response.body());
    }

    @Test
    @DialConfigLocation("dial-config/router-decision.json")
    void testRouterThatOnlyTheFileDefinesCannotBeRoot() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("routers/platform/r1"));

        assertEquals(404, response.status(), "the Router is defined by aidial.config.json only, so no stored resource lies at the URL");
        assertEquals("A selected resource does not exist", response.body());
    }

    @Test
    @DialConfigLocation("dial-config/router-decision.json")
    void testRouterOfTheFileConfigurationIsListedByItsShortName() throws Exception {
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"r1\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("router:r1:file"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testToolSetIsRootForAnAdmin() throws Exception {
        store("public/toolsets/t", "{\"endpoint\":\"http://t.invalid/mcp\",\"icon_url\":\"files/public/a/t.png\"}");
        verify(upload(HttpMethod.PUT, "/v1/files/public/a/t.png", null, "x", "authorization", "admin"), 200);

        Response response = list("admin", DependencyListApiSupport.rootsRequest("toolsets/public/t"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("{\"id\":0,\"type\":\"toolset\",\"url\":\"toolsets/public/t\",\"name\":\"t\",\"origin\":\"public\"}", graph.get("nodes").get(0).toString());
        assertEquals(List.of("files/public/a/t.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/icon_url]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testRootsOfEveryTypeForAnAdmin() throws Exception {
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\"}");
        store("platform/models/m", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/v1\"}");
        store("platform/interceptors/i", "{\"endpoint\":\"http://i.invalid\"}");
        store("platform/routers/r", RouterTestBodies.routerBody());
        store("public/toolsets/t", "{\"endpoint\":\"http://t.invalid/mcp\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a", "models/platform/m",
                "interceptors/platform/i", "routers/platform/r", "toolsets/public/t"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("[0,1,2,3,4]", graph.get("roots").toString());
        List<String> types = new ArrayList<>();
        graph.get("nodes").forEach(node -> types.add(node.get("type").asText()));
        assertEquals(List.of("application", "model", "interceptor", "router", "toolset"), types);
    }

    @Test
    void testModelThatOnlyTheFileDefinesCannotBeRoot() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("models/platform/chat-gpt-35-turbo"));

        assertEquals(404, response.status(), "the Model is defined by aidial.config.json only, so no stored resource lies at the URL");
        assertEquals("A selected resource does not exist", response.body());
    }

    @Test
    void testToolSetInUserBucketIsRefusedForExplicitAdmin() throws Exception {
        String userToolSet = userApplicationUrl("user", "t").replaceFirst("^applications/", "toolsets/");

        Response response = list("admin", DependencyListApiSupport.rootsRequest(userToolSet));

        assertEquals(400, response.status());
        assertTrue(response.body().contains("resources[0] must be in public/, platform/ or a bucket you may read"), response.body());
        assertFalse(response.body().contains(userToolSet), "the answer does not repeat the URL");
    }

    @Test
    void testModelAndInterceptorInPublicAreRefusedForAnAdminWithTheMessageOfTheLocation() {
        Response model = list("admin", DependencyListApiSupport.rootsRequest("models/public/m"));
        Response interceptor = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/a", "interceptors/public/i"));

        assertEquals(400, model.status());
        assertEquals("resources[0] is in a location that does not hold its type", model.body());
        assertEquals(400, interceptor.status());
        assertEquals("resources[1] is in a location that does not hold its type", interceptor.body());
    }

    @Test
    void testPromptAsRootIsBadRequest() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("prompts/public/p"));

        assertEquals(400, response.status());
        assertEquals("resources[0] must be an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet", response.body());
    }

    @Test
    void testRefusedRootIsReportedWithItsIndexInTheRequestWhateverTheDuplicatesBeforeIt() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\"}");
        String root = "applications/platform/root";

        Response response = list("admin", DependencyListApiSupport.rootsRequest(root, root, userApplicationUrl("user", "own")));

        assertEquals(400, response.status());
        assertTrue(response.body().contains("resources[2]"), response.body());
    }

    @Test
    void testWalkDoesNotWaitForAnAdminWriteThatHoldsTheBucketLocks() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/dep\"]}");
        store("platform/applications/dep", "{\"endpoint\":\"http://dep.invalid\"}");
        String body = DependencyListApiSupport.rootsRequest("applications/platform/root");

        // the locks that every admin write holds are held here for the whole request, so a walk that took one would time out
        Response response = dial.getProxy().getLockService().underBucketLocks(MergedConfigStore.ADMIN_BUCKET_LOCATIONS,
                () -> assertTimeoutPreemptively(Duration.ofSeconds(20), () -> list("admin", body)));

        verify(response, 200);
        assertEquals(List.of("applications/platform/dep"), DependencyListApiSupport.describeDependencies(ProxyUtil.MAPPER.readTree(response.body())));
    }

    @Test
    void testRootThatCannotBeBoundIsAnsweredWith500AndTheLogNamesItButHoldsNoValueOfIt() throws Exception {
        store("platform/applications/broken", "[\"BODY-VALUE-MARKER\"]");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/broken"));
            log = logs.text();
        }

        assertEquals(500, response.status());
        assertFalse(response.body().contains("BODY-VALUE-MARKER"), "the answer holds no value of the body");
        assertTrue(log.contains("cannot be bound") && log.contains("broken"), "the operator is told which resource failed and why: " + log);
        assertFalse(log.contains("BODY-VALUE-MARKER"), "the log holds no value of the body");
    }

    @Test
    void testFormerPathIsGone() {
        Response response = send(HttpMethod.POST, "/v1/ops/dependency/list", null,
                DependencyListApiSupport.rootsRequest("applications/platform/root"), "authorization", "admin");

        assertEquals(404, response.status());
    }

    @Test
    void testCallerThatHoldsPerRequestKeyIsForbiddenAndNothingAboutTheRootsIsDisclosed() {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\"}");
        ApiKeyData appKey = createAppKey("admin", Map.of());
        apiKeyStore.assignPerRequestApiKey(appKey);

        Response response = send(HttpMethod.POST, PATH, null, DependencyListApiSupport.rootsRequest("applications/platform/root"),
                "api-key", appKey.getPerRequestKey());

        assertEquals(403, response.status(), "an application, not a person, is refused whoever the key stands for");
        assertFalse(response.body().contains("root"), response.body());
    }

    @Test
    void testBodyThatIsEmptyOrOnlyWhitespaceIsBadRequest() {
        assertEquals(400, list("admin", "").status());
        assertEquals(400, list("admin", " \n\t ").status());
    }

    @Test
    void testContentAfterTheJsonIsBadRequestAndEchoesNothing() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root") + " TRAILING-VALUE-MARKER");

        assertEquals(400, response.status());
        assertFalse(response.body().contains("TRAILING-VALUE-MARKER"));
    }

    @Test
    void testSchemaWhoseRunnerDoesNotAnswerIsListedAndDoesNotFailTheRequest() throws Exception {
        store("platform/app_type_schemas/runner-type", "{\"$schema\":\"https://dial.epam.com/application_type_schemas/schema#\","
                + "\"$id\":\"https://dial.test/runner-type\",\"dial:applicationTypeDisplayName\":\"Runner type\","
                + "\"dial:applicationTypeSchemaEndpoint\":\"http://127.0.0.1:1/runner-host-marker\"}");
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"application_type_schema_id\":\"https://dial.test/runner-type\","
                + "\"application_properties\":{\"tier\":\"medium\"}}");
        ((MergedConfigStore) dial.getProxy().getConfigStore()).rebuildNow();
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
            log = logs.text();
        }

        verify(response, 200);
        assertEquals(List.of("schemas/platform/runner-type"), DependencyListApiSupport.describeDependencies(ProxyUtil.MAPPER.readTree(response.body())));
        assertTrue(log.contains("may be incomplete"), "the operator is told that references may be missing: " + log);
        assertFalse(log.contains("runner-host-marker") || log.contains("127.0.0.1:1"), "the log holds no endpoint of the Runner");
    }

    @Test
    void testPointerOfMarkedValueHoldsThePropertyNameAndNotTheValue() throws Exception {
        store("platform/app_type_schemas/marker-type", "{\"$schema\":\"https://dial.epam.com/application_type_schemas/schema#\","
                + "\"$id\":\"https://dial.test/marker-type\",\"dial:applicationTypeDisplayName\":\"Marker type\","
                + "\"dial:applicationTypeEditorUrl\":\"https://editor.invalid\",\"dial:applicationTypeViewerUrl\":\"https://viewer.invalid\","
                + "\"dial:applicationTypeCompletionEndpoint\":\"http://completion.invalid\",\"type\":\"object\","
                + "\"properties\":{\"logo\":{\"type\":\"string\",\"dial:file\":true}}}");
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"application_type_schema_id\":\"https://dial.test/marker-type\","
                + "\"application_properties\":{\"logo\":\"files/public/a/logo.svg\"}}");
        verify(upload(HttpMethod.PUT, "/v1/files/public/a/logo.svg", null, "<svg/>", "authorization", "admin"), 200);
        ((MergedConfigStore) dial.getProxy().getConfigStore()).rebuildNow();

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("schemas/platform/marker-type", "files/public/a/logo.svg"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/application_type_schema_id]", "0->2 [/application_properties/logo]"),
                DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testWalkIsLimitedToOneThousandResourcesUnlessTheSettingSaysOtherwise() {
        assertEquals(1000, dial.getProxy().getDependencyListSettings().maxResources());
    }

    @Test
    void testRootThatDoesNotExistIsNotFoundAndTheMessageIsPlainText() {
        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/gone"));

        assertEquals(404, response.status());
        assertEquals("A selected resource does not exist", response.body());
    }

    @Test
    void testInvalidBodyIsBadRequestThatEchoesNothing() {
        Response response = list("admin", "not json SUBMITTED-VALUE-MARKER");

        assertEquals(400, response.status());
        assertFalse(response.body().contains("SUBMITTED-VALUE-MARKER"));
    }
}
