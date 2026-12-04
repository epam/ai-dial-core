package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Rule;
import com.epam.aidial.core.server.data.ApiKeyData;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Handing a public folder on hands on everything below it, so the caller must pass the read rules of every folder below
 * it, not only of the folder itself: {@code public/pf/hidden/} is for admins only, {@code public/pf/open/} for everyone.
 */
public class PublicFolderRulesApiTest extends ResourceBaseTest {

    private static final String ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-3-turbo\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";

    @BeforeEach
    void folders() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf/open/o.txt", null, "o", "authorization", "admin").status());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/pf/hidden/h.txt", null, "h", "authorization", "admin").status());
        dial.getProxy().getRuleService().storeRules("public/pf/hidden/", adminsOnly());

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
    void testRuleKeyNamingNoFolderHidesNothing() {
        // a rule-only publication may leave a key no folder can have
        dial.getProxy().getRuleService().storeRules("public/pf/open/a%7Bb%7D/", adminsOnly());
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));

            assertEquals(200, chatWithAttachment("files/public/pf/open/", "user").status());
        }
    }

    @Test
    void testGrantedFolderNeedsTheRulesOfEveryFolderBelow() {
        String key = perRequestKeyFor("user");
        assertEquals(403, grant(key, "files/public/pf/").status());
        assertEquals(200, grant(key, "files/public/pf/open/").status());
    }

    private static List<Rule> adminsOnly() {
        Rule rule = new Rule();
        rule.setSource("roles");
        rule.setFunction(Rule.Function.EQUAL);
        rule.setTargets(List.of("admin"));
        return List.of(rule);
    }

    private Response chatWithAttachment(String url, String authorization) {
        String body = new JsonObject().put("messages", new JsonArray().add(new JsonObject()
                .put("role", "user").put("content", "hi")
                .put("custom_content", new JsonObject().put("attachments", new JsonArray()
                        .add(new JsonObject().put("type", "text/plain").put("url", url)))))).encode();
        return send(HttpMethod.POST, "/openai/deployments/gpt-3-turbo/chat/completions", null, body,
                "authorization", authorization, "content-type", "application/json");
    }

    private Response grant(String key, String url) {
        return send(HttpMethod.POST, "/v1/ops/resource/per-request-permissions/grant", null,
                new JsonObject().put("receiver", "app2").put("resourcePermissions", new JsonArray()
                        .add(new JsonObject().put("url", url).put("permissions", new JsonArray().add("READ")))).encode(),
                "api-key", key);
    }

    private String perRequestKeyFor(String role) {
        ApiKeyData key = new ApiKeyData();
        key.setExtractedClaims(createClaims(role));
        key.setSourceDeployment("testapp");
        key.setTraceId("trace-id");
        apiKeyStore.assignPerRequestApiKey(key);
        return key.getPerRequestKey();
    }
}
