package com.epam.aidial.core.server;

import ch.qos.logback.classic.Level;
import com.epam.aidial.core.server.DependencyListApiSupport.Logs;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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

    private void store(String blobPath, String json) {
        DependencyListApiSupport.storeJson(dial, blobPath, json);
    }

    private static List<String> namesOf(JsonNode root) {
        List<String> urls = new ArrayList<>();
        root.get("dependencies").forEach(item -> urls.add(item.get("url").asText()));
        return urls;
    }

    private static List<String> fieldsOf(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void testRouteAnswersWithOneEntryPerRootAndItsDependencies() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/dep\"]}");
        store("platform/applications/dep", "{\"endpoint\":\"http://dep.invalid\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode tree = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(List.of("resources"), fieldsOf(tree));
        JsonNode resources = tree.get("resources");
        assertEquals(1, resources.size());
        assertEquals(List.of("url", "dependencies"), fieldsOf(resources.get(0)));
        assertEquals(List.of("url"), fieldsOf(resources.get(0).get("dependencies").get(0)));
        assertEquals("applications/platform/root", resources.get(0).get("url").asText());
        assertEquals(List.of("applications/platform/dep"), namesOf(resources.get(0)));
    }

    @Test
    void testEntityOfTheFileConfigurationHasNoUrlAndIsIdentifiedByTypeNameAndOrigin() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"interceptors\":[\"interceptor1\"],"
                + "\"dependencies\":[\"chat-gpt-35-turbo\"]}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode dependencies = ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0).get("dependencies");
        assertEquals(2, dependencies.size(), response.body());
        List<String> found = new ArrayList<>();
        for (JsonNode item : dependencies) {
            assertEquals(List.of("url", "type", "name", "origin"), fieldsOf(item));
            assertTrue(item.get("url").isNull());
            assertEquals("file", item.get("origin").asText());
            found.add(item.get("type").asText() + ":" + item.get("name").asText());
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
                namesOf(ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0)),
                "the model is listed at the blob in its folder, and what it refers to is followed");
    }

    @Test
    void testToolSetOfThePlatformIsListedWithItsReferences() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"toolsets/platform/search\"]}");
        store("platform/toolsets/search", "{\"endpoint\":\"http://search.invalid/mcp\",\"dependencies\":[\"applications/platform/helper\"]}");
        store("platform/applications/helper", "{\"endpoint\":\"http://helper.invalid\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        JsonNode root = ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0);
        assertEquals(List.of("toolsets/platform/search", "applications/platform/helper"), namesOf(root));
    }

    @Test
    void testUrlOfListedResourceIsAcceptedAsRootOfTheNextRequest() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/dep\"]}");
        store("platform/applications/dep", "{\"endpoint\":\"http://dep.invalid\",\"dependencies\":[\"applications/platform/leaf\"]}");
        store("platform/applications/leaf", "{\"endpoint\":\"http://leaf.invalid\"}");
        Response first = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
        String url = ProxyUtil.MAPPER.readTree(first.body()).get("resources").get(0).get("dependencies").get(0).get("url").asText();

        Response second = list("admin", DependencyListApiSupport.rootsRequest(url));

        verify(second, 200);
        JsonNode root = ProxyUtil.MAPPER.readTree(second.body()).get("resources").get(0);
        assertEquals(url, root.get("url").asText());
        assertEquals(List.of("applications/platform/leaf"), namesOf(root));
    }

    @Test
    void testMissingFileIsNotListedAndDoesNotFailTheRequest() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"icon_url\":\"files/public/a/gone.png\"}");

        Response response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));

        verify(response, 200);
        assertEquals(List.of(), namesOf(ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0)));
    }

    @Test
    void testFindingsDoNotFailTheRequestAndTheLogHoldsNoValue() throws Exception {
        store("platform/applications/root", "{\"endpoint\":\"http://root.invalid\",\"dependencies\":[\"applications/platform/gone\","
                + "\"models/public/not-supported\",\"https://user:secret@example.com/x?token=abc\",\"sk-abc123\"]}");
        Response response;
        String log;
        try (Logs logs = new Logs()) {
            response = list("admin", DependencyListApiSupport.rootsRequest("applications/platform/root"));
            log = logs.text();
        }

        verify(response, 200);
        assertEquals(List.of(), namesOf(ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0)));
        assertTrue(log.contains("pointer=/dependencies/0 reason=missing"), log);
        assertTrue(log.contains("pointer=/dependencies/1 reason=unsupported"), log);
        assertTrue(log.contains("pointer=/dependencies/3 reason=missing"), log);
        assertFalse(log.contains("secret@") || log.contains("token=abc") || log.contains("sk-abc123"), "the log holds no value of a reference");
    }

    @Test
    void testRootInUserBucketIsRefusedForExplicitAdmin() throws Exception {
        String userRoot = userApplicationUrl("user", "own");

        Response response = list("admin", DependencyListApiSupport.rootsRequest(userRoot));

        assertEquals(400, response.status());
        assertFalse(response.body().contains(userRoot), "the answer does not repeat the URL");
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
        assertEquals(List.of("applications/platform/dep"), namesOf(ProxyUtil.MAPPER.readTree(response.body()).get("resources").get(0)));
    }

    @Test
    void testRootThatDoesNotExistIsNotFound() {
        verify(list("admin", DependencyListApiSupport.rootsRequest("applications/platform/gone")), 404);
    }

    @Test
    void testInvalidBodyIsBadRequestThatEchoesNothing() {
        Response response = list("admin", "not json SUBMITTED-VALUE-MARKER");

        assertEquals(400, response.status());
        assertFalse(response.body().contains("SUBMITTED-VALUE-MARKER"));
    }
}
