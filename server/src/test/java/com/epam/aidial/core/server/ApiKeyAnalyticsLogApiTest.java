package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The API key that started the chain in the analytics row, with spending limits off (spec: analytics-log, "API key in
 * the analytics row"). The file key {@code imf-file-secret} declares {@code keys/platform/imf-app};
 * {@code edu-file-secret} declares none.
 */
class ApiKeyAnalyticsLogApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/api-key-analytics.json";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"hello\"},\"finish_reason\":\"stop\"}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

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

    private Response chat(String deployment, String header, String value) {
        return send(HttpMethod.POST, "/openai/deployments/" + deployment + "/chat/completions", null, CHAT_BODY,
                "content-type", "application/json", header, value);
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
