package com.epam.aidial.core.server;

import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * A token with neither a subject nor a project owns no bucket and holds no share, so an application it calls
 * is denied another user's file with a plain 403.
 */
public class SubjectLessReadApiTest extends ResourceBaseTest {

    @Test
    @DialConfigLocation("dial-config/ignored-required.json")
    void testApplicationReadOfAnotherUsersFileIsForbidden() {
        String bucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
        String file = "/v1/files/" + bucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
        AtomicReference<Response> read = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            read.set(send(HttpMethod.GET, file, null, "", "api-key", request.getHeader("Api-Key")));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "authorization", "no-subject", "Content-Type", "application/json"), 200);
        }

        assertNotNull(read.get(), "the application is called");
        verify(read.get(), 403);
    }
}
