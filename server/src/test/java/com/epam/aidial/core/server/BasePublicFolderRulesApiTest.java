package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.AutoSharedData;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Handing a public folder on hands on everything below it, so the caller must pass the read rules of every folder below
 * it, not only of the folder itself: {@code public/pf/hidden/} is for admins only, {@code public/pf/open/} for everyone.
 */
abstract class BasePublicFolderRulesApiTest extends ResourceBaseTest {

    private static final String ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-3-turbo\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";

    abstract boolean isOrgUnitsOn();

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return isOrgUnitsOn() ? new JsonObject().put("orgUnits", new JsonObject().put("enabled", true)) : new JsonObject();
    }

    @BeforeEach
    void folders() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf/open/o.txt", null, "o", "authorization", "admin").status());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf/hidden/h.txt", null, "h", "authorization", "admin").status());
        dial.getProxy().getRuleService().storeRules("public/pf/hidden/", rolesRule("admin"));

        assertEquals(200, send(HttpMethod.GET, "/v1/files/public/pf/open/o.txt", null, "", "authorization", "user").status());
        assertEquals(403, send(HttpMethod.GET, "/v1/files/public/pf/hidden/h.txt", null, "", "authorization", "user").status());
    }

    @Test
    void testFolderAttachmentNeedsTheRulesOfEveryFolderBelow() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));

            assertEquals(403, chatWithAttachment("files/public/pf/", "user").status());
            assertEquals(200, chatWithAttachment("files/public/pf/open/", "user").status());
            assertEquals(200, chatWithAttachment("files/public/pf/", "admin").status());
        }
    }

    @Test
    void testRuleKeyWithoutValidFolderStillCounts() {
        // a rule-only publication may leave a key no folder can have; it counts by its path like any other rule
        dial.getProxy().getRuleService().storeRules("public/pf/open/a%7Bb%7D/", rolesRule("admin"));
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));

            assertEquals(403, chatWithAttachment("files/public/pf/open/", "user").status());
            assertEquals(200, chatWithAttachment("files/public/pf/open/", "admin").status());
        }
    }

    @Test
    void testRuleWithNoContentBehindItStillCounts() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf2/open/o.txt", null, "o", "authorization", "admin").status());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf2/team/t.txt", null, "t", "authorization", "admin").status());
        dial.getProxy().getRuleService().storeRules("public/pf2/team/", rolesRule("admin"));
        assertEquals(200, send(HttpMethod.DELETE, "/v1/files/public/pf2/team/t.txt", null, "", "authorization", "admin").status());

        assertEquals(200, send(HttpMethod.GET, "/v1/files/public/pf2/open/o.txt", null, "", "authorization", "user").status());
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));

            assertEquals(403, chatWithAttachment("files/public/pf2/", "user").status());
        }
    }

    @Test
    void testGrantedFolderNeedsTheRulesOfEveryFolderBelow() {
        ApiKeyData key = createAppKey("user", Map.of());
        apiKeyStore.assignPerRequestApiKey(key);
        assertEquals(403, grant(key.getPerRequestKey(), "files/public/pf/").status());
        assertEquals(200, grant(key.getPerRequestKey(), "files/public/pf/open/").status());
    }

    @Test
    void testFolderInResponseNeedsTheRulesOfEveryFolderBelow() {
        ApiKeyData key = createAppKey("user", Map.of());
        key.setExecutionPath(List.of());
        apiKeyStore.assignPerRequestApiKey(key);
        String answer = new JsonObject(ANSWER).put("choices", new JsonArray().add(new JsonObject().put("index", 0).put("finish_reason", "stop")
                .put("message", new JsonObject().put("role", "assistant").put("content", "hi").put("custom_content", new JsonObject()
                        .put("attachments", new JsonArray().add(new JsonObject().put("type", "text/plain").put("url", "files/public/pf/"))))))).encode();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, answer, "Content-Type", "application/json"));

            Response chat = send(HttpMethod.POST, "/openai/deployments/gpt-3-turbo/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "api-key", key.getPerRequestKey(), "content-type", "application/json");
            assertEquals(200, chat.status(), chat.body());
        }

        assertEquals(403, send(HttpMethod.GET, "/v1/files/public/pf/hidden/h.txt", null, "", "api-key", key.getPerRequestKey()).status());
    }

    @Test
    void testFolderFilePropertyNeedsTheRulesOfEveryFolderBelow() {
        Response bucket = send(HttpMethod.GET, "/v1/bucket", null, null, "authorization", "user");
        String path = "/v1/applications/" + new JsonObject(bucket.body()).getString("bucket") + "/app";

        Response refused = putAppWithFiles(path, "files/public/pf/");
        assertEquals(403, refused.status(), refused.body());
        assertEquals("No read access to file: files/public/pf/", refused.body());
        Response saved = putAppWithFiles(path, "files/public/pf/open/");
        assertEquals(200, saved.status(), saved.body());
    }

    private Response putAppWithFiles(String path, String file) {
        return send(HttpMethod.PUT, path, null, """
                {"displayName": "App", "applicationTypeSchemaId": "https://mydial.somewhere.com/custom_application_schemas/specific_application_type",
                 "applicationProperties": {"property1": "p1", "property2": "p2", "property3": ["%s"]}}
                """.formatted(file), "authorization", "user");
    }

    @Test
    void testFolderTheKeyHoldsIsHandedOnAsAttached() {
        // it was checked when it was attached, so the rules below are not read again
        dial.getProxy().getRuleService().storeRules("public/pf/hidden/", rolesRule("legal"));
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));
            assertEquals(200, chatWithAttachment("files/public/pf/", "admin").status());
        }
        ApiKeyData holding = createAppKey("admin", Map.of());
        holding.getAttachedFolders().put("files/public/pf/", new AutoSharedData(ResourceAccessType.READ_ONLY));
        apiKeyStore.assignPerRequestApiKey(holding);
        ApiKeyData notHolding = createAppKey("admin", Map.of());
        apiKeyStore.assignPerRequestApiKey(notHolding);

        assertEquals(200, grant(holding.getPerRequestKey(), "files/public/pf/").status());
        assertEquals(403, grant(notHolding.getPerRequestKey(), "files/public/pf/").status());
    }

    private Response grant(String key, String url) {
        return send(HttpMethod.POST, "/v1/ops/resource/per-request-permissions/grant", null,
                new JsonObject().put("receiver", "app2").put("resourcePermissions", new JsonArray()
                        .add(new JsonObject().put("url", url).put("permissions", new JsonArray().add("READ")))).encode(),
                "api-key", key);
    }
}
