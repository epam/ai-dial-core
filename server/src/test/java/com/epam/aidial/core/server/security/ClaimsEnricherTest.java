package com.epam.aidial.core.server.security;

import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientRequest;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClaimsEnricherTest {

    private static final List<String[]> IDENTITY_PATHS = List.of(new String[] {"sub"}, new String[] {"email"});

    @Mock
    private Vertx vertx;

    @Mock
    private HttpClient client;

    @Test
    void testMissingEndpointRefused() {
        assertRefused(new JsonObject().put("type", "http"), "claimsEnrichment.endpoint");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://enrich/claims", "file:///tmp/claims", "http:///claims", "not a url", "http://enrich:99999/claims", "http://enrich:65536/claims",
        "http://enrich:-1/claims", "http://enrich:/claims", "http:/claims", "http://-enrich-/claims", "http://%20/claims", "http://enrich..svc/claims"})
    void testUnusableEndpointRefused(String endpoint) {
        assertRefused(block().put("endpoint", endpoint), "claimsEnrichment.endpoint");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://claims_svc:8080/claims", "https://enrich.example.com./claims", "http://10.0.0.1/claims", "http://[::1]:8080/claims"})
    void testUsableEndpointAccepted(String endpoint) {
        assertDoesNotThrow(() -> enricher(block().put("endpoint", endpoint)));
    }

    @Test
    void testUnknownTypeRefused() {
        assertRefused(block().put("type", "grpc"), "claimsEnrichment.type");
    }

    @Test
    void testUnknownOnFailureRefused() {
        assertRefused(block().put("onFailure", "ignore"), "claimsEnrichment.onFailure");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"allowedClaims\": \"groups\"}", "{\"allowedClaims\": [\"\"]}", "{\"allowedClaims\": [1]}"})
    void testAllowedClaimsOtherThanNamesRefused(String settings) {
        assertRefused(block().mergeIn(new JsonObject(settings)), "claimsEnrichment.allowedClaims");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"timeoutMs\": 0}", "{\"timeoutMs\": -1}", "{\"timeoutMs\": \"1000\"}", "{\"cacheTtlMs\": 0}"})
    void testNonPositiveDurationRefused(String settings) {
        String key = new JsonObject(settings).fieldNames().iterator().next();
        assertRefused(block().mergeIn(new JsonObject(settings)), "claimsEnrichment." + key);
    }

    @Test
    void testRequestThatCannotStartContinues() {
        when(client.request(any(RequestOptions.class))).thenThrow(new IllegalArgumentException("cannot start"));

        Future<Map<String, Object>> claims = enricher(block()).enrich(Map.of("sub", "u1"), "u1", "token");

        assertEquals(Map.of("sub", "u1"), claims.result());
    }

    @Test
    void testCallerWithoutUserIdNotCached() {
        answer(200, "{\"groups\": [\"G1\"]}");
        ClaimsEnricher enricher = enricher(block());

        enricher.enrich(Map.of(), null, "token").result();
        enricher.enrich(Map.of(), null, "token").result();

        verify(client, times(2)).request(any(RequestOptions.class));
    }

    @Test
    void testReservedClaimsDroppedEvenWhenListed() {
        answer(200, "{\"sub\": \"other\", \"iss\": \"other\", \"email\": \"other@example.com\", \"groups\": [\"G1\"]}");
        ClaimsEnricher enricher = enricher(block().put("allowedClaims", List.of("sub", "iss", "email", "groups")));

        Map<String, Object> claims = enricher.enrich(Map.of(), "u1", "token").result();

        assertEquals(Map.of("groups", List.of("G1")), claims);
    }

    @Test
    void testCallerWithBlankUserIdNotCached() {
        answer(200, "{\"groups\": [\"G1\"]}");
        ClaimsEnricher enricher = enricher(block());

        enricher.enrich(Map.of("sub", ""), "", "token-of-user-a").result();
        enricher.enrich(Map.of("sub", ""), "", "token-of-user-b").result();

        verify(client, times(2)).request(any(RequestOptions.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"endpoint\": 5}", "{\"endpoint\": null}", "{\"endpoint\": \" \"}"})
    void testEndpointOtherThanUrlRefused(String settings) {
        assertRefused(new JsonObject(settings).put("type", "http"), "claimsEnrichment.endpoint");
    }

    @Test
    void testTokenValueOfAnotherTypeKept() {
        answer(200, "{\"groups\": [\"G1\"]}");

        Map<String, Object> claims = enricher(block()).enrich(Map.of("groups", 7), "u1", "token").result();

        assertEquals(Map.of("groups", 7), claims);
    }

    @Test
    void testAnswerNotJsonContinues() {
        answer(200, "groups");

        Future<Map<String, Object>> claims = enricher(block()).enrich(Map.of("sub", "u1"), "u1", "token");

        assertEquals(Map.of("sub", "u1"), claims.result());
    }

    @Test
    void testAnswerNotJsonRejects() {
        answer(200, "groups");

        Future<Map<String, Object>> claims = enricher(block().put("onFailure", "reject")).enrich(Map.of("sub", "u1"), "u1", "token");

        assertTrue(claims.failed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ftp://cloudidentity", "http:///", "not a url"})
    void testGoogleUnusableEndpointRefused(String endpoint) {
        assertRefused(googleBlock().put("endpoint", endpoint), "claimsEnrichment.endpoint");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "email", "sub"})
    void testGoogleClaimBlankOrReservedRefused(String claim) {
        assertRefused(googleBlock().put("claim", claim), "claimsEnrichment.claim");
    }

    @Test
    void testGoogleGroupsFromMemberships() {
        List<RequestOptions> requests = answer(200, """
                {"memberships": [
                  {"groupKey": {"id": "team-a@example.com"}},
                  {"membership": "no group key"},
                  {"groupKey": {}},
                  {"groupKey": {"id": "team-b@example.com"}}
                ]}""");

        Map<String, Object> claims = enricher(googleBlock()).enrich(Map.of("email", "u1@example.com"), "u1", "token").result();

        assertEquals(List.of("team-a@example.com", "team-b@example.com"), claims.get("groups"));
        RequestOptions request = requests.getFirst();
        assertEquals("content-cloudidentity.googleapis.com", request.getHost());
        assertEquals("/v1/groups/-/memberships:searchDirectGroups?query=member_key_id=='u1@example.com'", request.getURI());
        assertEquals("Bearer token", request.getHeaders().get("Authorization"));
    }

    @Test
    void testBlankGroupIdSkipped() {
        answer(200, "{\"memberships\": [{\"groupKey\": {\"id\": \"\"}}, {\"groupKey\": {\"id\": \"team-b@example.com\"}}]}");

        Map<String, Object> claims = enricher(googleBlock()).enrich(Map.of("email", "u1@example.com"), "u1", "token").result();

        assertEquals(List.of("team-b@example.com"), claims.get("groups"));
    }

    @Test
    void testGoogleCustomClaim() {
        answer(200, "{\"memberships\": [{\"groupKey\": {\"id\": \"team-a@example.com\"}}]}");

        Map<String, Object> claims = enricher(googleBlock().put("claim", "teams")).enrich(Map.of("email", "u1@example.com"), "u1", "token").result();

        assertEquals(List.of("team-a@example.com"), claims.get("teams"));
        assertFalse(claims.containsKey("groups"));
    }

    @Test
    void testGoogleDefaultEndpoint() {
        List<RequestOptions> requests = answer(200, "{}");

        enricher(googleBlock()).enrich(Map.of("email", "u1@example.com"), "u1", "token").result();

        RequestOptions request = requests.getFirst();
        assertTrue(request.isSsl());
        assertEquals(443, request.getPort());
        assertEquals(HttpMethod.GET, request.getMethod());
    }

    @Test
    void testNullClaimRefusedWithMessage() {
        assertRefused(googleBlock().put("claim", (String) null), "claimsEnrichment.claim");
    }

    @Test
    void testNullEndpointRefusedWithMessage() {
        assertRefused(googleBlock().put("endpoint", (String) null), "claimsEnrichment.endpoint");
    }

    @Test
    void testGoogleNoMembershipsAddsNothing() {
        answer(200, "{}");

        Map<String, Object> claims = enricher(googleBlock()).enrich(Map.of("email", "u1@example.com"), "u1", "token").result();

        assertEquals(Map.of("email", "u1@example.com"), claims);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"memberships\": \"x\"}", "{\"memberships\": [\"x\"]}"})
    void testGoogleAnswerOfAnotherShapeFails(String body) {
        answer(200, body);

        Future<Map<String, Object>> claims = enricher(googleBlock().put("onFailure", "reject")).enrich(Map.of("email", "u1@example.com"), "u1", "token");

        assertTrue(claims.failed());
        assertTrue(claims.cause().getMessage().contains("Json"), claims.cause().getMessage());
    }

    @Test
    void testGoogleCallerWithoutEmailSendsNothing() {
        Future<Map<String, Object>> claims = enricher(googleBlock().put("onFailure", "reject")).enrich(Map.of("sub", "u1"), "u1", "token");

        assertTrue(claims.failed());
        verifyNoInteractions(client);
    }

    private static JsonObject googleBlock() {
        return new JsonObject().put("type", "googleWorkspaceGroups");
    }

    private static JsonObject block() {
        return new JsonObject().put("type", "http").put("endpoint", "http://enrich/claims");
    }

    private ClaimsEnricher enricher(JsonObject settings) {
        return new ClaimsEnricher(settings, IDENTITY_PATHS, List.of(), null, vertx, client);
    }

    private void assertRefused(JsonObject settings, String message) {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> enricher(settings));
        assertTrue(error.getMessage().contains(message), error.getMessage());
    }

    @SuppressWarnings("unchecked")
    private List<RequestOptions> answer(int status, String body) {
        List<RequestOptions> requests = new ArrayList<>();
        when(client.request(any(RequestOptions.class))).thenAnswer(invocation -> {
            requests.add(invocation.getArgument(0));
            HttpClientRequest request = mock(HttpClientRequest.class);
            HttpClientResponse response = mock(HttpClientResponse.class);
            when(request.send()).thenReturn(Future.succeededFuture(response));
            lenient().when(response.statusCode()).thenReturn(status);
            AtomicReference<Handler<Buffer>> chunks = new AtomicReference<>();
            when(response.handler(any())).thenAnswer(call -> {
                chunks.set(call.getArgument(0));
                return response;
            });
            when(response.endHandler(any())).thenAnswer(call -> {
                chunks.get().handle(Buffer.buffer(body));
                ((Handler<Void>) call.getArgument(0)).handle(null);
                return response;
            });
            return Future.succeededFuture(request);
        });
        return requests;
    }
}
