package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code deploymentSecured} on a custom application or toolset is admin-managed (spec: config-store, "Admin-managed
 * application and toolset fields"): a user's write never sets it, an admin's write to {@code public} does, a copy
 * never carries it, and an admin's move keeps it.
 */
class DeploymentSecuredAdminFieldApiTest extends ResourceBaseTest {

    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String CHAT_ANSWER = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}]}";
    private static final String TOOLSET_BODY = """
            {"endpoint": "http://localhost:9876/mcp", "transport": "HTTP", "deploymentSecured": true}
            """;

    @Test
    void testUserSetsDeploymentSecuredOnOwnApplication() {
        String url = "applications/" + bucket + "/my-app";
        verify(send(HttpMethod.PUT, "/v1/" + url, null, """
                {"endpoint": "http://localhost:4848/openai/deployments/my-app/chat/completions", "deploymentSecured": true}
                """, "api-key", "proxyKey1"), 200);

        assertFalse(deploymentSecuredOf(url, "api-key", "proxyKey1"));

        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/openai/deployments/my-app/chat/completions", 200, CHAT_ANSWER, "Content-Type", "application/json");
            verify(send(HttpMethod.POST, "/openai/deployments/" + url + "/chat/completions", null, CHAT_BODY,
                    "content-type", "application/json", "api-key", "proxyKey1"), 200);
        }
        AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
        assertFalse(analyticsStore.isSecured(row));
        assertTrue(row.getRequestBody().toString().contains("\"messages\""));
    }

    @Test
    void testUserSetsDeploymentSecuredOnOwnToolset() {
        String url = "toolsets/" + bucket + "/my-tools";
        verify(send(HttpMethod.PUT, "/v1/" + url, null, TOOLSET_BODY, "api-key", "proxyKey1"), 200);

        assertFalse(deploymentSecuredOf(url, "api-key", "proxyKey1"));
    }

    @Test
    void testAdminSetsDeploymentSecuredOnPublicToolset() {
        verify(send(HttpMethod.PUT, "/v1/toolsets/public/conf-tools", null, TOOLSET_BODY, "authorization", "admin"), 200);

        assertTrue(deploymentSecuredOf("toolsets/public/conf-tools", "authorization", "admin"));
    }

    @Test
    void testAdminEditWithoutTheFieldKeepsIt() {
        verify(send(HttpMethod.PUT, "/v1/toolsets/public/conf-tools", null, TOOLSET_BODY, "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/toolsets/public/conf-tools", null, """
                {"endpoint": "http://localhost:9876/mcp", "transport": "HTTP", "display_name": "Tools"}
                """, "authorization", "admin"), 200);

        assertTrue(deploymentSecuredOf("toolsets/public/conf-tools", "authorization", "admin"));
    }

    @Test
    void testCopyOfSecuredToolsetDropsTheFlag() {
        verify(send(HttpMethod.PUT, "/v1/toolsets/public/conf-tools", null, TOOLSET_BODY, "authorization", "admin"), 200);
        String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
        String destination = "toolsets/" + adminBucket + "/copied-tools";

        verify(send(HttpMethod.POST, "/v1/ops/resource/copy", null, """
                {"sourceUrl": "toolsets/public/conf-tools", "destinationUrl": "%s"}
                """.formatted(destination), "authorization", "admin"), 200);

        assertFalse(deploymentSecuredOf(destination, "authorization", "admin"));
    }

    @Test
    void testAdminMoveKeepsDeploymentSecured() {
        verify(send(HttpMethod.PUT, "/v1/applications/public/conf-app", null, """
                {"endpoint": "http://localhost:4848/openai/deployments/conf-app/chat/completions", "deploymentSecured": true}
                """, "authorization", "admin"), 200);

        verify(send(HttpMethod.POST, "/v1/ops/resource/move", null, """
                {"sourceUrl": "applications/public/conf-app", "destinationUrl": "applications/public/conf-app-v2"}
                """, "authorization", "admin"), 200);

        assertTrue(deploymentSecuredOf("applications/public/conf-app-v2", "authorization", "admin"));
    }

    @Test
    void testAdminMoveOfSecuredToolsetKeepsTheFlag() {
        verify(send(HttpMethod.PUT, "/v1/toolsets/public/conf-tools", null, TOOLSET_BODY, "authorization", "admin"), 200);

        verify(send(HttpMethod.POST, "/v1/ops/resource/move", null, """
                {"sourceUrl": "toolsets/public/conf-tools", "destinationUrl": "toolsets/public/conf-tools-v2"}
                """, "authorization", "admin"), 200);

        assertTrue(deploymentSecuredOf("toolsets/public/conf-tools-v2", "authorization", "admin"));
    }

    private boolean deploymentSecuredOf(String url, String header, String value) {
        Response get = send(HttpMethod.GET, "/v1/" + url, null, "", header, value);
        verify(get, 200);
        // resources are written in snake case, and the field is left out when false
        return new JsonObject(get.body()).getBoolean("deployment_secured", false);
    }
}
