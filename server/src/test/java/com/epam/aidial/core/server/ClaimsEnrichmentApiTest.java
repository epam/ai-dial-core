package com.epam.aidial.core.server;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import com.epam.aidial.core.server.security.AccessTokenValidator;
import com.epam.aidial.core.server.security.ExtractedClaims;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class ClaimsEnrichmentApiTest extends ResourceBaseTest {

    private MockWebServer services;
    private final List<RecordedRequest> enrichmentRequests = new CopyOnWriteArrayList<>();
    private volatile MockResponse enrichmentAnswer = json("{}");
    private volatile MockResponse userInfoAnswer = json("{}");
    private AccessTokenValidator realValidator;

    @BeforeEach
    void startServices() throws Exception {
        services = new MockWebServer();
        services.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/userinfo".equals(request.getPath())) {
                    return userInfoAnswer;
                }
                enrichmentRequests.add(request);
                return enrichmentAnswer;
            }
        });
        services.start();
    }

    @AfterEach
    void stopServices() throws Exception {
        services.shutdown();
    }

    @Test
    void testSendsCallerAuthorization() {
        useJwtProvider(enrichment -> { });
        String token = token(jwt -> jwt.withClaim("sub", "u1"));

        assertEquals(200, userInfo(token).status());

        assertEquals(1, enrichmentRequests.size());
        assertEquals("GET", enrichmentRequests.getFirst().getMethod());
        assertEquals("/claims", enrichmentRequests.getFirst().getPath());
        assertEquals("Bearer " + token, enrichmentRequests.getFirst().getHeader("Authorization"));
    }

    @Test
    void testProviderWithoutEnrichment() {
        useValidator(new JsonObject().put("disableJwtVerification", true).put("rolePath", "groups"));
        String token = token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"}));

        JsonObject info = new JsonObject(userInfo(token).body());

        assertEquals(new JsonArray().add("G1"), info.getJsonArray("roles"));
        assertEquals(0, enrichmentRequests.size());
    }

    @Test
    void testDefaultAllowlist() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"department\": \"Sales\"}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1")));

        assertEquals(new JsonArray().add("OU_A"), claims.getJsonArray("groups"));
        assertFalse(claims.containsKey("department"));
    }

    @Test
    void testListedClaim() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("department")));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"department\": \"Sales\"}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1")));

        assertEquals(new JsonArray().add("OU_A"), claims.getJsonArray("groups"));
        assertEquals(new JsonArray().add("Sales"), claims.getJsonArray("department"));
    }

    @Test
    void testEmailNeverTaken() throws Exception {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("email")));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"email\": \"boss@example.com\"}");
        String token = token(jwt -> jwt.withClaim("sub", "u1"));

        JsonObject claims = userClaims(token);
        ExtractedClaims extracted = realValidator.extractClaims("Bearer " + token).toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS);

        assertFalse(claims.containsKey("email"));
        assertNull(extracted.userEmail());
        assertEquals(List.of("OU_A"), extracted.userRoles());
    }

    @Test
    void testUserIdNeverTaken() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("oid")),
                provider -> provider.put("userIdPath", "oid"));
        enrichmentAnswer = json("{\"oid\": \"other-user\"}");

        JsonObject info = new JsonObject(userInfo(token(jwt -> jwt.withClaim("oid", "u1"))).body());

        assertEquals("u1", info.getString("userId"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testUnionOfArrays() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"OU_A\", \"OU_B\"]}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1", "OU_A"})));

        assertEquals(new JsonArray().add("G1").add("OU_A").add("OU_B"), claims.getJsonArray("groups"));
    }

    @Test
    void testTokenStringAndServiceArray() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withClaim("groups", "G1")));

        assertEquals(new JsonArray().add("G1").add("OU_A"), claims.getJsonArray("groups"));
    }

    @Test
    void testTokenStringKept() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("title")));
        enrichmentAnswer = json("{\"title\": \"Director\"}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withClaim("title", "Manager")));

        assertEquals(new JsonArray().add("Manager"), claims.getJsonArray("title"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testValueOfAnotherTypeDropped() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("level")));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"level\": 3}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1")));

        assertEquals(new JsonArray().add("OU_A"), claims.getJsonArray("groups"));
        assertFalse(claims.containsKey("level"));
    }

    @Test
    void testRolesFromBothSources() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject info = new JsonObject(userInfo(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"}))).body());

        assertEquals(new JsonArray().add("G1").add("OU_A"), info.getJsonArray("roles"));
    }

    @Test
    void testNoContent() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = new MockResponse().setResponseCode(204);

        Response response = userInfo(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"})));

        assertEquals(200, response.status());
        assertEquals(new JsonArray().add("G1"), new JsonObject(response.body()).getJsonObject("userClaims").getJsonArray("groups"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testServiceRejectsToken() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = new MockResponse().setResponseCode(401);

        assertEquals(401, userInfo(token(jwt -> jwt.withClaim("sub", "u1"))).status());
    }

    @Test
    void testServiceErrorContinue() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = new MockResponse().setResponseCode(500);

        Response response = userInfo(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"})));

        assertEquals(200, response.status());
        JsonObject info = new JsonObject(response.body());
        assertEquals(new JsonArray().add("G1"), info.getJsonArray("roles"));
        assertEquals(new JsonArray().add("G1"), info.getJsonObject("userClaims").getJsonArray("groups"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testTimeoutContinue() {
        useJwtProvider(enrichment -> enrichment.put("timeoutMs", 300));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}").setHeadersDelay(2, TimeUnit.SECONDS);

        Response response = userInfo(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"})));

        assertEquals(200, response.status());
        assertEquals(new JsonArray().add("G1"), new JsonObject(response.body()).getJsonObject("userClaims").getJsonArray("groups"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testOversizedAnswerContinue() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"" + "x".repeat(70 * 1024) + "\"]}");

        Response response = userInfo(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1"})));

        assertEquals(200, response.status());
        assertEquals(new JsonArray().add("G1"), new JsonObject(response.body()).getJsonObject("userClaims").getJsonArray("groups"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testServiceErrorReject() {
        useJwtProvider(enrichment -> enrichment.put("onFailure", "reject"));
        enrichmentAnswer = new MockResponse().setResponseCode(500);

        assertEquals(401, userInfo(token(jwt -> jwt.withClaim("sub", "u1"))).status());
    }

    @Test
    void testSecondRequestWithinTtl() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        userInfo(token(jwt -> jwt.withClaim("sub", "u1").withClaim("n", 1)));
        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withClaim("n", 2)));

        assertEquals(1, enrichmentRequests.size());
        assertEquals(new JsonArray().add("OU_A"), claims.getJsonArray("groups"));
    }

    @Test
    void testRequestAfterTtl() throws Exception {
        useJwtProvider(enrichment -> enrichment.put("cacheTtlMs", 300));
        String token = token(jwt -> jwt.withClaim("sub", "u1"));

        userInfo(token);
        Thread.sleep(400);
        userInfo(token);

        assertEquals(2, enrichmentRequests.size());
    }

    @Test
    void testFailureNotKept() {
        useJwtProvider(enrichment -> { });
        enrichmentAnswer = new MockResponse().setResponseCode(500);
        String token = token(jwt -> jwt.withClaim("sub", "u1"));

        userInfo(token);
        userInfo(token);

        assertEquals(2, enrichmentRequests.size());
    }

    @Test
    void testOpaqueTokenEnriched() {
        useValidator(new JsonObject()
                .put("userInfoEndpoint", services.url("/userinfo").toString())
                .put("rolePath", "groups")
                .put("claimsEnrichment", enrichmentBlock()));
        userInfoAnswer = json("{\"sub\": \"u1\"}");
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject info = new JsonObject(userInfo("opaque-token").body());

        assertEquals("u1", info.getString("userId"));
        assertEquals(new JsonArray().add("OU_A"), info.getJsonObject("userClaims").getJsonArray("groups"));
        assertEquals("Bearer opaque-token", enrichmentRequests.getFirst().getHeader("Authorization"));
    }

    private void useJwtProvider(Consumer<JsonObject> enrichment) {
        useJwtProvider(enrichment, provider -> { });
    }

    private void useJwtProvider(Consumer<JsonObject> enrichment, Consumer<JsonObject> provider) {
        JsonObject block = enrichmentBlock();
        enrichment.accept(block);
        JsonObject settings = new JsonObject()
                .put("disableJwtVerification", true)
                .put("rolePath", "groups")
                .put("claimsEnrichment", block);
        provider.accept(settings);
        useValidator(settings);
    }

    private JsonObject enrichmentBlock() {
        return new JsonObject().put("type", "http").put("endpoint", services.url("/claims").toString());
    }

    private void useValidator(JsonObject provider) {
        realValidator = new AccessTokenValidator(new JsonObject().put("idp", provider), dial.getVertx(),
                new AsyncTaskExecutor(dial.getVertx(), new JsonObject()), dial.getClient(), "DEBUG");
        AccessTokenValidator real = realValidator;
        Mockito.doAnswer(invocation -> real.extractClaims(invocation.getArgument(0)))
                .when(validator).extractClaims(ArgumentMatchers.startsWith("Bearer "));
    }

    private static String token(Consumer<JWTCreator.Builder> claims) {
        JWTCreator.Builder builder = JWT.create();
        claims.accept(builder);
        return builder.sign(Algorithm.none());
    }

    private Response userInfo(String token) {
        return send(HttpMethod.GET, "/v1/user/info", null, null, "Authorization", "Bearer " + token);
    }

    private JsonObject userClaims(String token) {
        Response response = userInfo(token);
        assertEquals(200, response.status(), response.body());
        return new JsonObject(response.body()).getJsonObject("userClaims");
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }
}
