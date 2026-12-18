package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import com.epam.aidial.core.server.DependencyListApiSupport.Logs;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser;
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

    /** A bucket of review copies of the admin, as a publication request makes it: the walk never supports it for an admin. */
    private String reviewApplicationUrl(String appName) {
        return "applications/" + dial.getProxy().getEncryptionService().encrypt("Users/admin/publications/p1/") + "/" + appName;
    }

    /** The bucket of {@code role}, from the URL of an Application in it. */
    private String bucketOf(String role) throws Exception {
        return userApplicationUrl(role, "x").split("/")[1];
    }

    @Test
    void testAnotherUsersApplicationIsForbiddenForAdminWhetherOrNotItExists() throws Exception {
        store("Users/user/applications/own", "{\"endpoint\":\"http://own.invalid\"}");
        String existing = userApplicationUrl("user", "own");
        String missing = userApplicationUrl("user", "gone");

        Response forExisting = list("admin", DependencyListApiSupport.rootsRequest(existing));
        Response forMissing = list("admin", DependencyListApiSupport.rootsRequest(missing));

        verify(forExisting, 403, "Forbidden");
        verify(forMissing, 403, "Forbidden");
    }

    @Test
    void testAdminListsApplicationInTheirOwnBucketWithItsFile() throws Exception {
        String bucket = bucketOf("admin");
        verify(upload(HttpMethod.PUT, "/v1/files/" + bucket + "/icon.png", null, "content", "authorization", "admin"), 200);
        store("Users/admin/applications/own", "{\"endpoint\":\"http://own.invalid\",\"dependencies\":[\"files/" + bucket + "/icon.png\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/" + bucket + "/own"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("{\"id\":0,\"type\":\"application\",\"url\":\"applications/" + bucket + "/own\",\"name\":\"own\",\"origin\":\"private\"}",
                graph.get("nodes").get(0).toString());
        assertEquals(List.of("files/" + bucket + "/icon.png"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals("private", graph.get("nodes").get(1).get("origin").asText());
        assertEquals(List.of("0->1 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
        assertFalse(response.body().contains("Users/"), "the answer holds no decrypted bucket");
    }

    @Test
    void testAdminListsApplicationSharedWithThem() throws Exception {
        store("Users/user/applications/shared", "{\"endpoint\":\"http://shared.invalid\"}");
        String shared = userApplicationUrl("user", "shared");
        Response created = send(HttpMethod.POST, "/v1/ops/resource/share/create", null, """
                {"invitationType": "link", "resources": [{"url": "%s", "permissions": ["READ"]}]}
                """.formatted(shared), "authorization", "user");
        verify(created, 200);
        String link = ProxyUtil.MAPPER.readTree(created.body()).get("invitationLink").asText();
        verify(send(HttpMethod.GET, link, "accept=true", null, "authorization", "admin"), 200);

        Response response = list("admin", DependencyListApiSupport.rootsRequest(shared));

        verify(response, 200);
        assertEquals(shared, ProxyUtil.MAPPER.readTree(response.body()).get("nodes").get(0).get("url").asText());
    }

    @Test
    void testAdminDependencyInAnotherUsersBucketIsLeftOutWithoutTraceAndInReviewBucketIsNotFollowed() throws Exception {
        String other = bucketOf("user");
        verify(upload(HttpMethod.PUT, "/v1/files/" + other + "/theirs.png", null, "content", "authorization", "user"), 200);
        store("public/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"files/" + other + "/theirs.png\",\""
                + reviewApplicationUrl("reviewed") + "\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/public/root"));
            log = logs.text();
        }

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph));
        assertFalse(log.contains("pointer=/dependencies/0"), "a file the admin may not read leaves no record: " + log);
        assertTrue(log.contains("pointer=/dependencies/1 reason=unsupported"), "a review bucket is not supported: " + log);
    }

    @Test
    void testMissingRootInAdminsOwnBucketIsNotFound() throws Exception {
        Response response = list("admin", DependencyListApiSupport.rootsRequest(userApplicationUrl("admin", "gone")));

        verify(response, 404, "A selected Application does not exist");
    }

    @Test
    void testRootInReviewBucketIsRefusedForExplicitAdmin() {
        String reviewRoot = reviewApplicationUrl("reviewed");

        Response response = list("admin", DependencyListApiSupport.rootsRequest(reviewRoot));

        assertEquals(400, response.status());
        assertFalse(response.body().contains(reviewRoot), "the answer does not repeat the URL");
        assertTrue(response.body().contains("resources[0] must be in public/, platform/ or a user bucket"),
                "the Application is a valid one, so the message says what is wrong with its location: " + response.body());
    }

    @Test
    void testRefusedRootIsReportedWithItsIndexInTheRequestWhateverTheDuplicatesBeforeIt() {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\"}");
        String root = "applications/platform/root";

        Response response = list("admin", DependencyListApiSupport.rootsRequest(root, root, reviewApplicationUrl("reviewed")));

        assertEquals(400, response.status());
        assertTrue(response.body().contains("resources[2]"), response.body());
    }

    @Test
    void testFolderInDependenciesIsOneFolderNodeThatIsNeverReadOrLogged() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/a\","
                + "\"files/public/team/docs/\"]}");
        store("platform/applications/a", "{\"endpoint\":\"http://a.invalid\",\"dependencies\":[\"files/public/team/docs/\",\"files/public/team/docs/\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
            log = logs.text();
        }

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("{\"id\":2,\"type\":\"folder\",\"url\":\"files/public/team/docs/\",\"name\":\"docs\",\"origin\":\"public\"}",
                graph.get("nodes").get(2).toString(), "a folder that holds nothing is reported, as it is never listed");
        assertEquals(3, graph.get("nodes").size(), "the folder named in three places is one node");
        assertEquals(List.of("0->1 [/dependencies/0]", "0->2 [/dependencies/1]", "1->2 [/dependencies/0, /dependencies/1]"),
                DependencyListApiSupport.edgeLines(graph));
        assertFalse(log.contains("reason=unsupported"), "a reported folder leaves no record: " + log);
    }

    @Test
    void testFolderOfAnotherTypeOrLocationAndFolderInIconUrlGiveNoElement() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"conversations/public/team/\","
                + "\"skills/public/team/\",\"models/platform/team/\"],\"icon_url\":\"files/public/icons/\"}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
            log = logs.text();
        }

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of(), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of(), DependencyListApiSupport.edgeLines(graph));
        for (String pointer : List.of("/dependencies/0", "/dependencies/1", "/dependencies/2", "/icon_url")) {
            assertTrue(log.contains("pointer=" + pointer + " reason=unsupported"), pointer + ": " + log);
        }
    }

    @Test
    void testFolderNamedByPlatformModelIsReportedForAdmin() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"models/platform/withfolder\"]}");
        store("platform/models/withfolder", "{\"type\":\"chat\",\"endpoint\":\"http://model.invalid/chat\",\"dependencies\":[\"files/public/docs/\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("models/platform/withfolder", "files/public/docs/"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/0]", "1->2 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
    }

    @Test
    void testFoldersComeAfterTheResourcesInTheOrderOfTheirUrls() throws Exception {
        verify(upload(HttpMethod.PUT, "/v1/files/public/x.png", null, "x", "authorization", "admin"), 200);
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"files/public/b/\",\"files/public/x.png\","
                + "\"files/public/a/\"]}");
        store("platform/applications/plain", "{\"endpoint\":\"http://plain.invalid\",\"dependencies\":[\"files/public/x.png\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
        Response withoutFolders = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/plain"));

        verify(response, 200);
        JsonNode graph = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("files/public/x.png", "files/public/a/", "files/public/b/"), DependencyListApiSupport.describeDependencies(graph));
        assertEquals(List.of("0->1 [/dependencies/1]", "0->2 [/dependencies/2]", "0->3 [/dependencies/0]"), DependencyListApiSupport.edgeLines(graph));
        assertEquals(ProxyUtil.MAPPER.readTree(withoutFolders.body()).get("nodes").get(1), graph.get("nodes").get(1),
                "the file has the id it has when the root names no folder");
    }

    @Test
    void testRootFolderOfBucketIsFolderNodeWithEmptyName() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"files/public/\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        assertEquals("{\"id\":1,\"type\":\"folder\",\"url\":\"files/public/\",\"name\":\"\",\"origin\":\"public\"}",
                ProxyUtil.MAPPER.readTree(response.body()).get("nodes").get(1).toString());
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
        assertEquals("A selected Application does not exist", response.body());
    }

    @Test
    void testInvalidBodyIsBadRequestThatEchoesNothing() {
        Response response = list("admin", "not json SUBMITTED-VALUE-MARKER");

        assertEquals(400, response.status());
        assertFalse(response.body().contains("SUBMITTED-VALUE-MARKER"));
    }
}
