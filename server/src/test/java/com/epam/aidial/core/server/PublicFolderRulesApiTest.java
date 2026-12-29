package com.epam.aidial.core.server;

import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Org units off: the read rules decide every public folder.
 */
public class PublicFolderRulesApiTest extends BasePublicFolderRulesApiTest {

    private static final String ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"gpt-3-turbo\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";

    @Override
    boolean isOrgUnitsOn() {
        return false;
    }

    @Test
    @DialConfigLocation("dial-config/public-folder-rules-keys.json")
    void testPublicFolderIsDecidedTheSameForEveryKindOfCaller() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/rr/x.txt", null, "x", "authorization", "admin").status());
        dial.getProxy().getRuleService().storeRules("public/rr/", rolesRule("reader"));
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json"));

            assertEquals(200, chatWithAttachment("files/public/rr/", "roles:reader").status());
            assertEquals(403, chatWithAttachment("files/public/rr/", "roles:other").status());
            assertEquals(200, chatWithApiKey("files/public/rr/", "readerKey").status());
            assertEquals(403, chatWithApiKey("files/public/rr/", "otherKey").status());
        }
    }

    private Response chatWithApiKey(String url, String key) {
        String body = new JsonObject().put("messages", new JsonArray().add(new JsonObject()
                .put("role", "user").put("content", "hi")
                .put("custom_content", new JsonObject().put("attachments", new JsonArray()
                        .add(new JsonObject().put("type", "text/plain").put("url", url)))))).encode();
        return send(HttpMethod.POST, "/openai/deployments/gpt-3-turbo/chat/completions", null, body,
                "api-key", key, "content-type", "application/json");
    }
}
