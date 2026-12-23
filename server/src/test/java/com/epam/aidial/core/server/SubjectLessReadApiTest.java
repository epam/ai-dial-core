package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
        AtomicReference<ApiKeyData> key = new AtomicReference<>();

        try (TestWebServer server = new TestWebServer(4848, request -> {
            String issued = request.getHeader("Api-Key");
            key.set(apiKeyStore.getPerRequestKeyDataOnMaster(issued));
            read.set(send(HttpMethod.GET, file, null, "", "api-key", issued));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                    "authorization", "no-subject", "Content-Type", "application/json"), 200);
        }

        assertNotNull(read.get(), "the application is called");
        ResourceDependencyTestSupport.assertPlain(read.get());
        assertFalse(key.get().isPendingStar(), "a token without a subject cannot decide a star on use");
    }
}
