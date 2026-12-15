package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The API key that started the chain in the analytics row, with spending limits off (spec: analytics-log, "API key in
 * the analytics row"). The file key {@code imf-file-secret} declares {@code keys/platform/imf-app};
 * {@code edu-file-secret} declares none. Keys {@code k1} are managed through the API and carry a uid
 * ("Uid of an API-managed key in the analytics row").
 */
class ApiKeyAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/api-key-analytics.json";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"hello\"},\"finish_reason\":\"stop\"}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
    private static final String SUPPLIED_UID = "11111111-1111-1111-1111-111111111111";

    @Test
    @DialConfigLocation(CONFIG)
    void testDirectCallWithKey() {
        try (TestWebServer server = upstream()) {
            verify(chat("m", "api-key", "imf-file-secret"), 200);

            assertEquals("keys/platform/imf-app", awaitRow("m").getApiKeyId());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testModelCalledByAnApplication() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                Response callback = send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                        "api-key", request.getHeader("api-key"), "content-type", "application/json");
                return TestWebServer.createResponse(callback.status(), callback.body(), "content-type", "application/json");
            });
            verify(chat("app", "api-key", "imf-file-secret"), 200);

            assertEquals("keys/platform/imf-app", awaitRow("m").getApiKeyId());
            assertEquals("keys/platform/imf-app", awaitRow("app").getApiKeyId());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFileKeyWithoutAnId() {
        try (TestWebServer server = upstream()) {
            verify(chat("m", "api-key", "edu-file-secret"), 200);

            assertNull(awaitRow("m").getApiKeyId());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testTokenCaller() {
        try (TestWebServer server = upstream()) {
            verify(chat("m", "authorization", "user"), 200);

            assertNull(awaitRow("m").getApiKeyId());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testFileKeyHasNoUid() {
        try (TestWebServer server = upstream()) {
            verify(chat("m", "api-key", "imf-file-secret"), 200);

            assertNull(awaitRow("m").getApiKeyUid());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testKeyManagedThroughTheApi() {
        try (TestWebServer server = upstream()) {
            putKey("k1", "{\"key\":\"k1-secret\",\"project\":\"P\",\"role\":\"apps\"}");
            verify(chat("m", "api-key", "k1-secret"), 200);

            AnalyticsLogContext row = awaitRow("m");
            assertEquals("keys/platform/k1", row.getApiKeyId());
            assertNotNull(row.getApiKeyUid());
            assertEquals(row.getApiKeyUid(), UUID.fromString(row.getApiKeyUid()).toString());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testModelCalledByAnApplicationWithApiManagedKey() {
        try (TestWebServer server = upstream()) {
            server.map(HttpMethod.POST, "/openai/deployments/app/chat/completions", request -> {
                Response callback = send(HttpMethod.POST, "/openai/deployments/m/chat/completions", null, CHAT_BODY,
                        "api-key", request.getHeader("api-key"), "content-type", "application/json");
                return TestWebServer.createResponse(callback.status(), callback.body(), "content-type", "application/json");
            });
            putKey("k1", "{\"key\":\"k1-secret\",\"project\":\"P\",\"role\":\"apps\"}");
            verify(chat("app", "api-key", "k1-secret"), 200);

            String uid = awaitRow("app").getApiKeyUid();
            assertNotNull(uid);
            assertEquals(uid, awaitRow("m").getApiKeyUid());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testUpdateKeepsTheUid() {
        try (TestWebServer server = upstream()) {
            putKey("k1", "{\"key\":\"k1-secret\",\"project\":\"P\",\"role\":\"apps\"}");
            verify(chat("m", "api-key", "k1-secret"), 200);
            String first = awaitRow("m").getApiKeyUid();
            analyticsRows.clear();

            putKey("k1", "{\"key\":\"k1-rotated\",\"project\":\"P\",\"roles\":[\"default\"]}");
            verify(chat("m", "api-key", "k1-rotated"), 200);

            assertNotNull(first);
            assertEquals(first, awaitRow("m").getApiKeyUid());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testDeleteAndCreateAgainGivesAnotherUid() {
        try (TestWebServer server = upstream()) {
            String body = "{\"key\":\"k1-secret\",\"project\":\"P\",\"role\":\"apps\"}";
            putKey("k1", body);
            verify(chat("m", "api-key", "k1-secret"), 200);
            String first = awaitRow("m").getApiKeyUid();
            analyticsRows.clear();

            verify(send(HttpMethod.DELETE, "/v1/keys/platform/k1", null, null, "authorization", "admin"), 204);
            putKey("k1", body);
            verify(chat("m", "api-key", "k1-secret"), 200);

            AnalyticsLogContext row = awaitRow("m");
            assertEquals("keys/platform/k1", row.getApiKeyId());
            assertNotNull(first);
            assertNotNull(row.getApiKeyUid());
            assertNotEquals(first, row.getApiKeyUid());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testSuppliedUidIsIgnoredAndNotReturned() {
        try (TestWebServer server = upstream()) {
            putKey("k1", "{\"key\":\"k1-secret\",\"uid\":\"" + SUPPLIED_UID + "\",\"project\":\"P\",\"role\":\"apps\"}");
            Response read = send(HttpMethod.GET, "/v1/keys/platform/k1", null, null, "authorization", "admin");
            verify(read, 200);
            verify(chat("m", "api-key", "k1-secret"), 200);

            assertFalse(read.body().contains("uid"), read.body());
            String uid = awaitRow("m").getApiKeyUid();
            assertNotNull(uid);
            assertNotEquals(SUPPLIED_UID, uid);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testMigratedFileKeyGetsUid() {
        try (TestWebServer server = upstream()) {
            verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"keys\"]}", "authorization", "admin"), 200);
            verify(chat("m", "api-key", "imf-file-secret"), 200);

            AnalyticsLogContext row = awaitRow("m");
            assertEquals("keys/platform/imf-app", row.getApiKeyId());
            assertNotNull(row.getApiKeyUid());
        }
    }

    private Response chat(String deployment, String header, String value) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", header, value);
    }

    private void putKey(String name, String body) {
        verify(send(HttpMethod.PUT, "/v1/keys/platform/" + name, null, body, "authorization", "admin"), 200);
    }

    private AnalyticsLogContext awaitRow(String deployment) {
        awaitCondition(() -> findRow(deployment) != null);
        return findRow(deployment);
    }

    private AnalyticsLogContext findRow(String deployment) {
        return List.copyOf(analyticsRows).stream()
                .filter(row -> deployment.equals(row.getDeploymentName()))
                .findFirst()
                .orElse(null);
    }

    private static TestWebServer upstream() {
        TestWebServer server = new TestWebServer(4848, null);
        server.map(HttpMethod.POST, "/openai/deployments/m/chat/completions",
                request -> TestWebServer.createResponse(200, CHAT_ANSWER, "Content-Type", "application/json"));
        return server;
    }
}
