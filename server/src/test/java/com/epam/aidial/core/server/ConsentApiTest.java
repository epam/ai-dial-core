package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ConsentApiTest extends ResourceBaseTest {

    private static final String APP_REQUEST = """
            {
               "model": "secured-app",
               "stream": false,
               "messages": [
                 {
                   "content": "what do you do?",
                   "role": "user"
                 }
               ]
             }
            """;

    private static final String REQUIRED_STAR = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"], "required": true}""";
    private static final String B = "applications/public/b";

    private String userBucket;

    @BeforeEach
    void userBucket() {
        userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
    }

    @Test
    public void testUserConsentWorkflow() throws Exception {
        String appResponse = """
                {
                  "id": "eb69ae53-055b-4182-af8f-47f5f3ce810c",
                  "object": "chat.completion",
                  "created": 1687222196,
                  "model": "secured-app",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": "some content",
                        "refusal": null
                      },
                      "finish_reason": "stop"
                    }
                  ]
                }
                """;
        TestWebServer.Handler handler = request -> {
            assertNotNull(request.getHeader(Proxy.HEADER_API_KEY));
            return new MockResponse().setBody(appResponse);
        };
        try (TestWebServer ignored = new TestWebServer(9876, handler)) {
            // user has not accepted the consent yet
            Response resp = send(HttpMethod.POST, "/openai/deployments/secured-app/chat/completions",
                    null, APP_REQUEST, "Authorization", "user", "content-type", "application/json");
            verify(resp, 403);
            // request consent
            resp = send(HttpMethod.GET, "/v1/consent/secured-app", null, null, "Authorization", "user");
            verify(resp, 200);
            ObjectNode node = (ObjectNode) ProxyUtil.MAPPER.readTree(resp.body());
            // consent is not accepted yet
            assertFalse(node.get("accepted").asBoolean());
            // accept consent
            node.remove("accepted");
            resp = send(HttpMethod.POST, "/v1/consent/secured-app", null, node.toString(), "Authorization", "user");
            verify(resp, 200);
            // user is permitted to call the deployment
            resp = send(HttpMethod.POST, "/openai/deployments/secured-app/chat/completions",
                    null, APP_REQUEST, "Authorization", "user", "content-type", "application/json");
            verify(resp, 200);
        }
    }

    @Test
    public void testRequestConsent_WhenDeploymentNotFound() {
        var resp = send(HttpMethod.GET, "/v1/consent/unknown-app", null, null, "Authorization", "user");
        verify(resp, 404);
    }

    @Test
    public void testRequestConsent_WhenDeploymentIsForbidden() {
        var resp = send(HttpMethod.GET, "/v1/consent/secured-app", null, null, "api-key", "proxyKey1");
        verify(resp, 403);
    }

    @Test
    public void testRequestConsent_WhenNoDeploymentsHaveConsentRequired() {
        var resp = send(HttpMethod.GET, "/v1/consent/app", null, null, "api-key", "proxyKey1");
        verify(resp, 200, """
                {"consent":{"deployments":{"app":{"consentRequired":false}}},"accepted":true,"resourceConsentStatus":{"adminConsented":false,"entries":[]}}""");
    }

    @Test
    public void testAcceptConsent_WhenConsentIsInvalid() {
        var resp = send(HttpMethod.POST, "/v1/consent/secured-app", null, "", "Authorization", "user");
        verify(resp, 400);

        resp = send(HttpMethod.POST, "/v1/consent/secured-app", null, """
                {"foo": {}}
                """, "Authorization", "user");
        verify(resp, 400);

        resp = send(HttpMethod.POST, "/v1/consent/secured-app", null, """
                {}
                """, "Authorization", "user");
        verify(resp, 400);
    }

    @Test
    public void testAcceptConsent_RefusedToPerRequestKey() throws Exception {
        Response resp = send(HttpMethod.GET, "/v1/consent/secured-app", null, null, "Authorization", "user");
        verify(resp, 200);
        ObjectNode consent = (ObjectNode) ProxyUtil.MAPPER.readTree(resp.body());
        consent.remove("accepted");

        ApiKeyData appKey = createAppKey("user", Map.of());
        apiKeyStore.assignPerRequestApiKey(appKey);
        resp = send(HttpMethod.POST, "/v1/consent/secured-app", null, consent.toString(),
                "api-key", appKey.getPerRequestKey());
        verify(resp, 403, "User consent is not allowed for per-request keys");

        // nothing was stored for the user
        resp = send(HttpMethod.GET, "/v1/consent/secured-app", null, null, "Authorization", "user");
        verify(resp, 200);
        assertFalse(ProxyUtil.MAPPER.readTree(resp.body()).get("accepted").asBoolean());
    }

    @Test
    public void testChainResourceConsentStatus() {
        putPublicApp("b", REQUIRED_STAR);
        String a = putApp("a", "\"dependencies\": [\"" + B + "\", \"chat-gpt-35-turbo\"]");

        JsonObject answer = consentOf(a);

        JsonObject chain = answer.getJsonObject("dependencyResourceConsentStatus");
        assertEquals(Set.of(B), chain.fieldNames(), answer::encode);
        assertEquals(new JsonObject("""
                {"adminConsented": false, "application": "%s",
                 "entries": [{"url": "*", "access": ["READ"], "consented": [], "covered": [], "required": true}]}""".formatted(B)),
                chain.getJsonObject(B));
        assertFalse(answer.getJsonObject("resourceConsentStatus").containsKey("application"), answer::encode);
        assertEquals(Set.of(a, B, "chat-gpt-35-turbo"), answer.getJsonObject("consent").getJsonObject("deployments").fieldNames());
    }

    @Test
    public void testDependencyThroughAnAlias() {
        putPublicApp("b", REQUIRED_STAR);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}",
                "authorization", "admin"), 200);
        String a = putApp("a", "\"dependencies\": [\"aliases/public/bx\"]");

        JsonObject chain = consentOf(a).getJsonObject("dependencyResourceConsentStatus");

        assertEquals(Set.of("aliases/public/bx"), chain.fieldNames(), chain::encode);
        assertEquals(B, chain.getJsonObject("aliases/public/bx").getString("application"));
    }

    @Test
    public void testDependencyDeclaredByItsNameAndThroughAnAlias() {
        putPublicApp("b", REQUIRED_STAR);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}",
                "authorization", "admin"), 200);
        String a = putApp("a", "\"dependencies\": [\"aliases/public/bx\", \"" + B + "\"]");

        JsonObject chain = consentOf(a).getJsonObject("dependencyResourceConsentStatus");

        assertEquals(Set.of("aliases/public/bx"), chain.fieldNames(), chain::encode);
    }

    @Test
    public void testDependencyDeclaredByItsNameThenThroughAnAlias() {
        putPublicApp("b", REQUIRED_STAR);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}",
                "authorization", "admin"), 200);
        String a = putApp("a", "\"dependencies\": [\"" + B + "\", \"aliases/public/bx\"]");

        JsonObject chain = consentOf(a).getJsonObject("dependencyResourceConsentStatus");

        assertEquals(Set.of(B), chain.fieldNames(), chain::encode);
    }

    @Test
    public void testDeletedDependency() {
        putPublicApp("b", REQUIRED_STAR);
        String a = putApp("a", "\"dependencies\": [\"" + B + "\"]");
        verify(send(HttpMethod.DELETE, "/v1/" + B, null, "", "authorization", "admin"), 200);

        Response response = send(HttpMethod.GET, "/v1/consent/" + a, null, null, "authorization", "user");

        verify(response, 404, "Application is not found: " + B);
    }

    @Test
    @DialConfigLocation("dial-config/consent-before-start.json")
    public void testDependencyTheCallerCannotSee() {
        Response response = send(HttpMethod.GET, "/v1/consent/holder", null, null, "authorization", "roles:default-user");

        verify(response, 403, "Forbidden deployment: hidden-star-app");
    }

    @Test
    public void testDependencyAliasWithoutTarget() {
        putPublicApp("b", REQUIRED_STAR);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}", "authorization", "admin"), 200);
        String a = putApp("a", "\"dependencies\": [\"aliases/public/bx\"]");
        verify(send(HttpMethod.DELETE, "/v1/" + B, null, "", "authorization", "admin"), 200);

        Response response = send(HttpMethod.GET, "/v1/consent/" + a, null, null, "authorization", "user");

        verify(response, 503, "The target of alias aliases/public/bx is not available");
    }

    @Test
    public void testAliasWithoutTarget() {
        putPublicApp("b", REQUIRED_STAR);
        verify(send(HttpMethod.PUT, "/v1/aliases/public/bx", null, "{\"target\": {\"path\": \"" + B + "\"}}", "authorization", "admin"), 200);
        verify(send(HttpMethod.DELETE, "/v1/" + B, null, "", "authorization", "admin"), 200);

        Response response = send(HttpMethod.GET, "/v1/consent/aliases/public/bx", null, null, "authorization", "user");

        verify(response, 503, "The target of alias aliases/public/bx is not available");
    }

    private JsonObject consentOf(String id) {
        Response response = send(HttpMethod.GET, "/v1/consent/" + id, null, null, "authorization", "user");
        verify(response, 200);
        return new JsonObject(response.body());
    }

    private String putApp(String name, String... members) {
        String url = "applications/" + userBucket + "/" + name;
        verify(send(HttpMethod.PUT, "/v1/" + url, null, body(name, members), "authorization", "user"), 200);
        return url;
    }

    private void putPublicApp(String name, String... resources) {
        verify(send(HttpMethod.PUT, "/v1/applications/public/" + name, null,
                body(name, "\"resource_dependencies\": [" + String.join(", ", resources) + "]"), "authorization", "admin"), 200);
    }

    private static String body(String name, String... members) {
        return "{\"endpoint\": \"http://localhost:4860/chat/completions\", \"display_name\": \"%s\", %s}".formatted(name, String.join(", ", members));
    }

    /** An application of the chain that the caller reads as a global reader, and may not call. */
    public static class GlobalReader extends ResourceBaseTest {

        @Override
        protected JsonObject additionalSettingsOverrides() {
            return new JsonObject().put("access", new JsonObject()
                    .put("globalReader", new JsonObject().put("rules", new JsonArray()
                            .add(new JsonObject().put("source", "roles").put("function", "EQUAL").put("targets", new JsonArray().add("global-reader"))))));
        }

        @Test
        public void testChainStatusLeavesOutAnApplicationTheCallerMayNotCall() {
            String other = "applications/" + bucket + "/private-app";
            verify(send(HttpMethod.PUT, "/v1/" + other, null, "{\"endpoint\": \"http://localhost:4860/chat/completions\"}"), 200);
            verify(send(HttpMethod.GET, "/v1/" + other, null, "", "authorization", "roles:global-reader"), 200);
            String readerBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "roles:global-reader").body())
                    .getString("bucket");
            String a = "applications/" + readerBucket + "/a";
            verify(send(HttpMethod.PUT, "/v1/" + a, null, "{\"endpoint\": \"http://localhost:4860/chat/completions\", \"dependencies\": [\""
                    + other + "\"]}", "authorization", "roles:global-reader"), 200);

            Response response = send(HttpMethod.GET, "/v1/consent/" + a, null, null, "authorization", "roles:global-reader");

            verify(response, 200);
            JsonObject answer = new JsonObject(response.body());
            assertFalse(answer.containsKey("dependencyResourceConsentStatus"), answer::encode);
            assertTrue(answer.getJsonObject("consent").getJsonObject("deployments").containsKey(other), answer::encode);
        }
    }
}
