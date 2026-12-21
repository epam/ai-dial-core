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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClaimsEnrichmentApiTest extends ResourceBaseTest {

    private MockWebServer services;
    private final List<RecordedRequest> enrichmentRequests = new CopyOnWriteArrayList<>();
    private final List<RecordedRequest> groupsRequests = new CopyOnWriteArrayList<>();
    private volatile MockResponse groupsAnswer = json("{}");
    private volatile MockResponse enrichmentAnswer = json("{}");
    private volatile MockResponse userInfoAnswer = json("{}");

    @BeforeEach
    void startServices() throws Exception {
        services = new MockWebServer();
        services.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/userinfo".equals(request.getPath())) {
                    return userInfoAnswer;
                }
                if ("/jwks".equals(request.getPath())) {
                    return new MockResponse().setResponseCode(404);
                }
                if (request.getPath().startsWith("/v1/groups/")) {
                    groupsRequests.add(request);
                    return groupsAnswer;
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
        useJwtProvider();
        String token = token("u1");

        assertEquals(200, userInfo(token).status());

        assertEquals(1, enrichmentRequests.size());
        assertEquals("GET", enrichmentRequests.getFirst().getMethod());
        assertEquals("/claims", enrichmentRequests.getFirst().getPath());
        assertEquals("Bearer " + token, enrichmentRequests.getFirst().getHeader("Authorization"));
    }

    @Test
    void testProviderWithoutEnrichment() {
        useValidator(new JsonObject().put("disableJwtVerification", true).put("rolePath", "groups"));
        String token = token("u1", "G1");

        JsonObject info = userInfoJson(token);

        assertEquals(new JsonArray().add("G1"), info.getJsonArray("roles"));
        assertEquals(0, enrichmentRequests.size());
    }

    @Test
    void testDefaultAllowlist() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"department\": \"Sales\"}");

        JsonObject claims = userClaims(token("u1"));

        assertGroups(claims, "OU_A");
        assertFalse(claims.containsKey("department"));
    }

    @Test
    void testListedClaim() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("department")));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"department\": \"Sales\"}");

        JsonObject claims = userClaims(token("u1"));

        assertGroups(claims, "OU_A");
        assertEquals(new JsonArray().add("Sales"), claims.getJsonArray("department"));
    }

    @Test
    void testEmailNeverTaken() throws Exception {
        AccessTokenValidator real = useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("email")));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"], \"email\": \"boss@example.com\"}");
        String token = token("u1");

        JsonObject claims = userClaims(token);
        ExtractedClaims extracted = real.extractClaims("Bearer " + token).toCompletionStage().toCompletableFuture()
                .get(5, TimeUnit.SECONDS);

        assertFalse(claims.containsKey("email"));
        assertNull(extracted.userEmail());
        assertEquals(List.of("OU_A"), extracted.userRoles());
    }

    @Test
    void testUserIdNeverTaken() {
        useJwtProvider(enrichment -> enrichment.put("allowedClaims", new JsonArray().add("groups").add("oid")),
                provider -> provider.put("userIdPath", "oid"));
        enrichmentAnswer = json("{\"oid\": [\"other-user\"]}");

        JsonObject info = userInfoJson(token(jwt -> jwt.withClaim("oid", "u1")));

        assertEquals("u1", info.getString("userId"));
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testUnionOfArrays() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\", \"OU_B\"]}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withArrayClaim("groups", new String[] {"G1", "OU_A"})));

        assertGroups(claims, "G1", "OU_A", "OU_B");
    }

    @Test
    void testTokenStringAndServiceArray() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withClaim("groups", "G1")));

        assertGroups(claims, "G1", "OU_A");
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

        JsonObject claims = userClaims(token("u1"));

        assertGroups(claims, "OU_A");
        assertFalse(claims.containsKey("level"));
    }

    @Test
    void testRolesFromBothSources() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject info = userInfoJson(token("u1", "G1"));

        assertEquals(new JsonArray().add("G1").add("OU_A"), info.getJsonArray("roles"));
    }

    @Test
    void testDelimitedTokenRolesKept() {
        useJwtProvider(enrichment -> { }, provider -> provider.put("rolesDelimiter", ","));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        JsonObject info = userInfoJson(token(jwt -> jwt.withClaim("sub", "u1").withClaim("groups", "admin,G1")));

        assertEquals(new JsonArray().add("admin").add("G1").add("OU_A"), info.getJsonArray("roles"));
        assertGroups(info.getJsonObject("userClaims"), "admin", "G1", "OU_A");
    }

    @Test
    void testDelimitedTokenRolesKeptOnEmptyArray() {
        useJwtProvider(enrichment -> { }, provider -> provider.put("rolesDelimiter", ","));
        enrichmentAnswer = json("{\"groups\": []}");

        JsonObject info = userInfoJson(token(jwt -> jwt.withClaim("sub", "u1").withClaim("groups", "admin,G1")));

        assertEquals(new JsonArray().add("admin").add("G1"), info.getJsonArray("roles"));
    }

    @Test
    void testNoContent() {
        useJwtProvider();
        enrichmentAnswer = new MockResponse().setResponseCode(204);

        JsonObject claims = userClaims(token("u1", "G1"));

        assertGroups(claims, "G1");
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testServiceRejectsToken() {
        useJwtProvider();
        enrichmentAnswer = new MockResponse().setResponseCode(401);

        assertEquals(401, userInfo(token("u1")).status());
    }

    @Test
    void testServiceRejectsTokenWithOversizedBody() {
        useJwtProvider();
        enrichmentAnswer = json("x".repeat(70 * 1024)).setResponseCode(401);

        assertEquals(401, userInfo(token("u1")).status());
    }

    @Test
    void testServiceRejectsTokenWithBodyAfterTimeout() {
        useJwtProvider(enrichment -> enrichment.put("timeoutMs", 1000));
        enrichmentAnswer = json("{}").setResponseCode(401).setBodyDelay(3, TimeUnit.SECONDS);

        assertEquals(401, userInfo(token("u1")).status());
    }

    @Test
    void testServiceErrorContinue() {
        useJwtProvider();
        enrichmentAnswer = new MockResponse().setResponseCode(500);

        JsonObject info = userInfoJson(token("u1", "G1"));

        assertEquals(new JsonArray().add("G1"), info.getJsonArray("roles"));
        assertGroups(info.getJsonObject("userClaims"), "G1");
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testTimeoutContinue() {
        useJwtProvider(enrichment -> enrichment.put("timeoutMs", 300));
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}").setHeadersDelay(2, TimeUnit.SECONDS);

        JsonObject claims = userClaims(token("u1", "G1"));

        assertGroups(claims, "G1");
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testOversizedAnswerContinue() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"" + "x".repeat(70 * 1024) + "\"]}");

        JsonObject claims = userClaims(token("u1", "G1"));

        assertGroups(claims, "G1");
        assertEquals(1, enrichmentRequests.size());
    }

    @Test
    void testServiceErrorReject() {
        useJwtProvider(enrichment -> enrichment.put("onFailure", "reject"));
        enrichmentAnswer = new MockResponse().setResponseCode(500);

        assertEquals(401, userInfo(token("u1")).status());
    }

    @Test
    void testSecondRequestWithinTtl() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");

        userInfo(token(jwt -> jwt.withClaim("sub", "u1").withClaim("n", 1)));
        JsonObject claims = userClaims(token(jwt -> jwt.withClaim("sub", "u1").withClaim("n", 2)));

        assertEquals(1, enrichmentRequests.size());
        assertGroups(claims, "OU_A");
    }

    @Test
    void testRequestAfterTtl() throws Exception {
        useJwtProvider(enrichment -> enrichment.put("cacheTtlMs", 300));
        String token = token("u1");

        userInfo(token);
        Thread.sleep(400);
        userInfo(token);

        assertEquals(2, enrichmentRequests.size());
    }

    @Test
    void testAnswersKeptPerUser() {
        useJwtProvider();
        enrichmentAnswer = json("{\"groups\": [\"OU_A\"]}");
        userInfo(token("u1"));
        enrichmentAnswer = json("{\"groups\": [\"OU_B\"]}");

        JsonObject claims = userClaims(token("u2"));

        assertGroups(claims, "OU_B");
        assertEquals(2, enrichmentRequests.size());
    }

    @Test
    void testTokenThatFailsVerificationNotEnriched() {
        useValidator(new JsonObject()
                .put("jwksUrl", services.url("/jwks").toString())
                .put("rolePath", "groups")
                .put("claimsEnrichment", enrichmentBlock()));

        assertEquals(401, userInfo(token("u1")).status());
        assertEquals(0, enrichmentRequests.size());
    }

    @Test
    void testFailureNotKept() {
        useJwtProvider();
        enrichmentAnswer = new MockResponse().setResponseCode(500);
        String token = token("u1");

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

        JsonObject info = userInfoJson("opaque-token");

        assertEquals("u1", info.getString("userId"));
        assertGroups(info.getJsonObject("userClaims"), "OU_A");
        assertEquals("Bearer opaque-token", enrichmentRequests.getFirst().getHeader("Authorization"));
    }

    @Test
    void testGoogleGroupsAdded() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = json("{\"memberships\": [{\"groupKey\": {\"id\": \"team-a@example.com\"}}]}");

        JsonObject info = userInfoJson("opaque-token");

        assertEquals(new JsonArray().add("team-a@example.com"), info.getJsonArray("roles"));
        assertGroups(info.getJsonObject("userClaims"), "team-a@example.com");
        assertEquals(1, groupsRequests.size());
        assertEquals("/v1/groups/-/memberships:searchDirectGroups", groupsRequests.getFirst().getRequestUrl().encodedPath());
        assertEquals("member_key_id=='u1@example.com'", groupsRequests.getFirst().getRequestUrl().queryParameter("query"));
        assertEquals("Bearer opaque-token", groupsRequests.getFirst().getHeader("Authorization"));
    }

    @Test
    void testGoogleFullPageOfGroups() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = json(googleGroupsPage(200, 1000));

        JsonObject info = userInfoJson("opaque-token");

        assertEquals(200, info.getJsonArray("roles").size());
    }

    @Test
    void testGoogleAnswerOverLimitContinue() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = json(googleGroupsPage(200, 6000));

        assertFalse(userClaims("opaque-token").containsKey("groups"));
        assertEquals(1, groupsRequests.size());
    }

    @Test
    void testGoogleRejectsTokenUnderContinue() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = new MockResponse().setResponseCode(401);

        assertEquals(401, userInfo("opaque-token").status());
    }

    @Test
    void testGoogleAnswerKeptPerUser() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = json("{\"memberships\": [{\"groupKey\": {\"id\": \"team-a@example.com\"}}]}");

        userInfoJson("opaque-token-1");
        JsonObject info = userInfoJson("opaque-token-2");

        assertGroups(info.getJsonObject("userClaims"), "team-a@example.com");
        assertEquals(1, groupsRequests.size());
    }

    @Test
    void testGoogleCallerWithoutEmailContinue() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\"}");

        assertEquals("u1", userInfoJson("opaque-token").getString("userId"));
        assertEquals(0, groupsRequests.size());
    }

    @Test
    void testGoogleNoMemberships() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = json("{}");

        JsonObject info = userInfoJson("opaque-token");

        assertEquals(new JsonArray(), info.getJsonArray("roles"));
        assertFalse(info.getJsonObject("userClaims").containsKey("groups"));
    }

    @Test
    void testGoogleGroupsFailureContinue() {
        useGoogleProvider(block -> { });
        userInfoAnswer = json("{\"sub\": \"u1\", \"email\": \"u1@example.com\"}");
        groupsAnswer = new MockResponse().setResponseCode(403);

        assertFalse(userClaims("opaque-token").containsKey("groups"));
        assertEquals(1, groupsRequests.size());
    }

    @Test
    void testGoogleCallerWithoutEmail() {
        useGoogleProvider(block -> block.put("onFailure", "reject"));
        userInfoAnswer = json("{\"sub\": \"u1\"}");

        assertEquals(401, userInfo("opaque-token").status());
        assertEquals(0, groupsRequests.size());
    }

    /** A Cloud Identity searchDirectGroups page in its documented item shape, each group with a description of the given length. */
    private static String googleGroupsPage(int groups, int descriptionLength) {
        JsonArray memberships = new JsonArray();
        for (int i = 0; i < groups; i++) {
            memberships.add(new JsonObject()
                    .put("membership", "groups/g%03d/memberships/m%03d".formatted(i, i))
                    .put("roles", new JsonArray().add(new JsonObject().put("name", "MEMBER")))
                    .put("group", "groups/g%03d".formatted(i))
                    .put("groupKey", new JsonObject().put("id", "team-%03d@example.com".formatted(i)))
                    .put("displayName", "Team %03d".formatted(i))
                    .put("description", "d".repeat(descriptionLength)));
        }
        return new JsonObject().put("memberships", memberships).encodePrettily();
    }

    private void useGoogleProvider(Consumer<JsonObject> block) {
        JsonObject enrichment = new JsonObject().put("type", "googleWorkspaceGroups").put("endpoint", services.url("/").toString());
        block.accept(enrichment);
        useValidator(new JsonObject()
                .put("userInfoEndpoint", services.url("/userinfo").toString())
                .put("rolePath", "groups")
                .put("claimsEnrichment", enrichment));
    }

    @Test
    void testOpaqueTokenClaimsThatCannotBeReadFail() {
        AccessTokenValidator real = useValidator(new JsonObject()
                .put("userInfoEndpoint", services.url("/userinfo").toString())
                .put("rolePath", "roles")
                .put("rolesDelimiter", "+")
                .put("claimsEnrichment", enrichmentBlock()));
        userInfoAnswer = json("{\"sub\": \"u1\", \"roles\": \"admin\"}");

        ExecutionException error = assertThrows(ExecutionException.class, () -> real.extractClaims("Bearer opaque-token")
                .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS));

        assertInstanceOf(PatternSyntaxException.class, error.getCause());
    }

    @Test
    void testRejectionNotBypassedByAnotherUserInfoProvider() {
        userInfoAnswer = json("{\"sub\": \"u1\"}");
        enrichmentAnswer = new MockResponse().setResponseCode(401);
        String userInfoUrl = services.url("/userinfo").toString();
        JsonObject enriched = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups")
                .put("claimsEnrichment", enrichmentBlock());
        JsonObject plain = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups");
        useValidators(new JsonObject().put("a", enriched).put("b", plain));

        assertEquals(401, userInfo("opaque-token").status());
    }

    @Test
    void testRejectionUnderRejectNotBypassedByAnotherUserInfoProvider() {
        userInfoAnswer = json("{\"sub\": \"u1\"}");
        enrichmentAnswer = new MockResponse().setResponseCode(500);
        String userInfoUrl = services.url("/userinfo").toString();
        JsonObject enriched = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups")
                .put("claimsEnrichment", enrichmentBlock().put("onFailure", "reject"));
        JsonObject plain = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups");
        useValidators(new JsonObject().put("a", enriched).put("b", plain));

        assertEquals(401, userInfo("opaque-token").status());
    }

    @Test
    void testFailureUnderContinueWithAnotherUserInfoProvider() {
        userInfoAnswer = json("{\"sub\": \"u1\"}");
        enrichmentAnswer = new MockResponse().setResponseCode(500);
        String userInfoUrl = services.url("/userinfo").toString();
        JsonObject enriched = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups")
                .put("claimsEnrichment", enrichmentBlock());
        JsonObject plain = new JsonObject().put("userInfoEndpoint", userInfoUrl).put("rolePath", "groups");
        useValidators(new JsonObject().put("a", enriched).put("b", plain));

        assertEquals("u1", userInfoJson("opaque-token").getString("userId"));
    }

    private void useJwtProvider() {
        useJwtProvider(enrichment -> { });
    }

    private AccessTokenValidator useJwtProvider(Consumer<JsonObject> enrichment) {
        return useJwtProvider(enrichment, provider -> { });
    }

    private AccessTokenValidator useJwtProvider(Consumer<JsonObject> enrichment, Consumer<JsonObject> provider) {
        JsonObject block = enrichmentBlock();
        enrichment.accept(block);
        JsonObject settings = new JsonObject()
                .put("disableJwtVerification", true)
                .put("rolePath", "groups")
                .put("claimsEnrichment", block);
        provider.accept(settings);
        return useValidator(settings);
    }

    private JsonObject enrichmentBlock() {
        return new JsonObject().put("type", "http").put("endpoint", services.url("/claims").toString());
    }

    private AccessTokenValidator useValidator(JsonObject provider) {
        return useValidators(new JsonObject().put("idp", provider));
    }

    private AccessTokenValidator useValidators(JsonObject providers) {
        AccessTokenValidator real = new AccessTokenValidator(providers, dial.getVertx(),
                new AsyncTaskExecutor(dial.getVertx(), new JsonObject()), dial.getClient(), "DEBUG");
        Mockito.doAnswer(invocation -> real.extractClaims(invocation.getArgument(0)))
                .when(validator).extractClaims(ArgumentMatchers.startsWith("Bearer "));
        return real;
    }

    private static String token(String sub, String... groups) {
        return token(jwt -> {
            jwt.withClaim("sub", sub);
            if (groups.length > 0) {
                jwt.withArrayClaim("groups", groups);
            }
        });
    }

    private static String token(Consumer<JWTCreator.Builder> claims) {
        JWTCreator.Builder builder = JWT.create();
        claims.accept(builder);
        return builder.sign(Algorithm.none());
    }

    private Response userInfo(String token) {
        return send(HttpMethod.GET, "/v1/user/info", null, null, "Authorization", "Bearer " + token);
    }

    private JsonObject userInfoJson(String token) {
        Response response = userInfo(token);
        assertEquals(200, response.status(), response.body());
        return new JsonObject(response.body());
    }

    private JsonObject userClaims(String token) {
        return userInfoJson(token).getJsonObject("userClaims");
    }

    private static void assertGroups(JsonObject claims, String... groups) {
        assertEquals(new JsonArray(List.of(groups)), claims.getJsonArray("groups"));
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }
}
