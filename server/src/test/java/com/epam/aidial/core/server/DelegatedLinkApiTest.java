package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.consent.Consent;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.log.LogStore;
import com.epam.aidial.core.server.service.BackgroundJobService;
import com.epam.aidial.core.storage.util.UrlUtil;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.google.common.collect.MoreCollectors.onlyElement;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Delegated links of an application and of a router in proxy mode: the holder calls Core back with the per-request
 * key it received, and Core grants the deployment the request names when the holder has a link to it.
 */
class DelegatedLinkApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/delegated-links.json";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"model\":\"hidden-real\","
            + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":10,\"total_tokens\":15}}";
    private static final String MESSAGE = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
            + "\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
    private static final String RESPONSE = "{\"id\":\"resp_1\",\"object\":\"response\",\"model\":\"hidden-real\",\"status\":\"completed\","
            + "\"output\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
    private static final String QUEUED = "{\"id\":\"resp_1\",\"object\":\"response\",\"status\":\"queued\",\"output\":[]}";
    private static final String HIDDEN_MODEL_PATH = "/openai/deployments/hidden-model/chat/completions";
    private static final String LINK = "{\"kind\": \"dial.resourceLink\", \"link_id\": \"l1\", \"target\": {\"url\": \"models/platform/hidden-model\"},"
            + " \"delegate\": true, \"access\": [\"read\"]}";

    private final List<RecordedRequest> received = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> verdict = new AtomicReference<>("{\"candidates\": [\"hidden-model\"]}");
    // what an origin answers, by the path it is called on; the others answer as answer() does
    private final Map<String, TestWebServer.Handler> origins = new ConcurrentHashMap<>();

    // ---- resource-dependencies "Call through a delegated link" ----

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCallsHiddenModel() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("hidden-model", key)), 200);
        verify(chat("hidden-model", "default-key"), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void userWhoMayNoLongerCallGetsNoStarThroughLink() {
        // hidden-app admits nobody by its own roles; a consent the user gave it earlier covers no call through a link
        String bucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "roles:default-user").body()).getString("bucket");
        Consent.ResourceEntry star = new Consent.ResourceEntry();
        star.setUrl("*");
        star.setAccess(Set.of(ResourceAccessType.READ));
        dial.getProxy().getUserResourceConsentService().decide(encryptionService.decrypt(bucket), "hidden-app", null, List.of(star));
        AtomicReference<ApiKeyData> hiddenAppKey = new AtomicReference<>();
        origins.put(originOf("hidden-app"), request -> {
            hiddenAppKey.set(readKey(request.getHeader("api-key")));
            return json(COMPLETION);
        });
        onOrigin(originOf("linked-app"), key -> verify(chat("hidden-app", key), 200));

        try (TestWebServer ignored = server()) {
            verify(send(HttpMethod.POST, originOf("linked-app"), null, CHAT_BODY, "authorization", "roles:default-user",
                    "content-type", "application/json"), 200);
        }

        assertNotNull(hiddenAppKey.get(), "the link lets linked-app call hidden-app");
        assertNull(hiddenAppKey.get().getInitiatorAccess(), "the user's own right to call counts, never the link");
        verify(send(HttpMethod.POST, "/v1/consent/hidden-app", null,
                "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [\"read\"]}]}}", "authorization", "roles:default-user"), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationNamesTheModelInTheBody() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> send(HttpMethod.POST, "/anthropic/v1/messages", null,
                "{\"model\":\"hidden-model\",\"max_tokens\":16,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}",
                "api-key", key, "content-type", "application/json")), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationSendsFeatureRequestForLinkedDeployment() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> tokenize(key)), 200);
        assertTrue(received.stream().anyMatch(request -> request.getPath().equals("/hidden-model/tokenize")));
        try (TestWebServer server = server()) {
            verify(tokenize("default-key"), 403);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCallsHiddenAlias() {
        AtomicReference<ApiKeyData> modelKey = keepTheModelKey();
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("hidden-alias", key)), 200);
        assertEquals(List.of("linked-app", "hidden-alias", "hidden-model"), modelKey.get().getExecutionPath());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCallsDeploymentClosedToPerRequestKeys() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("closed-model", key)), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void deploymentWithoutLinkStillForbidden() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("private-model", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void candidateOfRouterTheApplicationCallsIsNotGranted() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("r-open", key)), 403);
        assertTrue(received.stream().noneMatch(request -> request.getPath().equals(HIDDEN_MODEL_PATH)));
        assertTrue(lastDecide().getHeader("X-DIAL-ROUTER-ATTEMPTS").contains("\"reason\":\"forbidden\""));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void keyOfAnotherApplicationGetsNothing() {
        verify(viaHolder("plain-app", "default-key", "plain-app", key -> chat("hidden-model", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void keyHandedDownGetsNothing() {
        AtomicReference<Response> handedDown = new AtomicReference<>();
        onOrigin(originOf("plain-app"), key -> handedDown.set(chat("hidden-model", key)));
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("plain-app", key)), 200);
        verify(handedDown.get(), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void holderBehindItsOwnInterceptor() {
        AtomicReference<Response> ofInterceptor = new AtomicReference<>();
        origins.put(originOf("i1"), request -> {
            received.add(request);
            String key = request.getHeader("api-key");
            ofInterceptor.set(chat("hidden-model", key));
            return forward("/openai/deployments/interceptor/chat/completions", request, key);
        });
        verify(viaHolder("guarded-app", "default-key", "guarded-app", key -> chat("hidden-model", key)), 200);
        verify(ofInterceptor.get(), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void routeWithTheNameOfHolderSwitchesItsLinksOff() {
        AtomicReference<String> routeKey = new AtomicReference<>();
        AtomicReference<Response> ofRoute = new AtomicReference<>();
        onOrigin("/shared-route", key -> {
            routeKey.set(key);
            ofRoute.set(chat("hidden-model", key));
        });
        try (TestWebServer server = server()) {
            verify(send(HttpMethod.POST, "/v1/shared-name", null, CHAT_BODY, "api-key", "default-key", "content-type", "application/json"), 200);
        }
        assertNotNull(routeKey.get());
        verify(ofRoute.get(), 403);
        verify(viaHolder("shared-name", "default-key", "shared-name", key -> chat("hidden-model", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorOfLinkedDeploymentCallsBack() {
        AtomicReference<Integer> callback = new AtomicReference<>();
        origins.put(originOf("i2"), request -> {
            received.add(request);
            MockResponse answer = forward("/openai/deployments/interceptor/chat/completions", request, request.getHeader("api-key"));
            callback.set(Integer.parseInt(answer.getStatus().split(" ")[1]));
            return answer;
        });
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("hidden-int", key)), 200);
        assertEquals(200, callback.get());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void removedLinkStopsGranting() {
        String app = "{\"endpoint\": \"http://localhost:4848/openai/deployments/linked-plt/chat/completions\", \"resource_dependencies\": [%s]}";
        verify(send(HttpMethod.PUT, "/v1/applications/platform/linked-plt", null, app.formatted(LINK), "authorization", "admin"), 200);
        verify(viaHolder("linked-plt", "default-key", "linked-plt", key -> chat("hidden-model", key)), 200);

        verify(send(HttpMethod.PUT, "/v1/applications/platform/linked-plt", null, app.formatted(""), "authorization", "admin"), 200);
        verify(viaHolder("linked-plt", "default-key", "linked-plt", key -> chat("hidden-model", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationReadsBackItsStoredResponse() {
        List<Integer> statuses = new CopyOnWriteArrayList<>();
        viaHolder("linked-app", "default-key", "linked-app", key -> {
            Response created = createResponse("hidden-model", key, false);
            statuses.add(created.status());
            String id = new JsonObject(created.body()).getString("id");
            statuses.add(send(HttpMethod.GET, "/openai/v1/responses/" + id, null, null, "api-key", key).status());
            statuses.add(send(HttpMethod.DELETE, "/openai/v1/responses/" + id, null, null, "api-key", key).status());
            return created;
        });
        assertEquals(List.of(200, 200, 200), statuses);
        assertTrue(received.stream().anyMatch(request -> "DELETE".equals(request.getMethod())));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void requestsLinkDoesNotCoverStayForbidden() {
        List<Integer> statuses = new CopyOnWriteArrayList<>();
        viaHolder("linked-app", "default-key", "linked-app", key -> {
            statuses.add(send(HttpMethod.POST, "/v1/deployments/hidden-app/mcp", null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}",
                    "api-key", key, "content-type", "application/json").status());
            Response route = send(HttpMethod.POST, "/v1/deployments/hidden-app/route/v1/search", null, "{}",
                    "api-key", key, "content-type", "application/json");
            statuses.add(route.status());
            return route;
        });
        assertEquals(List.of(403, 403), statuses);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void brokenLinkOfConfigFileApplicationGrantsNothing() {
        verify(viaHolder("broken-app", "default-key", "broken-app", key -> chat("hidden-model", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCalledOnItsMcpEndpointCallsLinkedDeployment() {
        AtomicReference<Response> call = new AtomicReference<>();
        onOrigin("/linked-app/mcp", key -> call.set(chat("hidden-model", key)));
        try (TestWebServer server = server()) {
            verify(send(HttpMethod.POST, "/v1/deployments/linked-app/mcp", null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}",
                    "api-key", "default-key", "content-type", "application/json"), 200);
        }
        verify(call.get(), 200);
    }

    // ---- resource-dependencies "Views of a linked deployment" ----

    @Test
    @DialConfigLocation(CONFIG)
    void applicationAsksAboutLinkedDeployment() {
        List<String> views = List.of("/v1/deployments/hidden-model", "/v1/deployments/hidden-model/limits", "/v1/deployments/hidden-model/usage");
        assertEquals(List.of(200, 200, 200), viewsThroughLinkedApp(views));
        for (String view : views) {
            verify(send(HttpMethod.GET, view, null, null, "api-key", "default-key"), 403);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationReadsTheSingleItemEndpointsOfLinkedModel() {
        List<String> views = List.of("/openai/models/hidden-model", "/openai/deployments/hidden-model", "/anthropic/v1/models/hidden-model");
        assertEquals(List.of(200, 200, 200), viewsThroughLinkedApp(views));
        List<Integer> ofPlainApp = new CopyOnWriteArrayList<>();
        viaHolder("plain-app", "default-key", "plain-app", key -> {
            for (String view : views) {
                ofPlainApp.add(send(HttpMethod.GET, view, null, null, "api-key", key).status());
            }
            return null;
        });
        assertEquals(List.of(403, 403, 403), ofPlainApp);
        for (String view : views) {
            verify(send(HttpMethod.GET, view, null, null, "api-key", "default-key"), 403);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationReadsTheSingleItemEndpointsOfOtherLinkedDeployments() {
        List<String> views = List.of("/openai/applications/hidden-app", "/v1/routers/r-linked", "/openai/models/hidden-alias");
        assertEquals(List.of(200, 200, 200), viewsThroughLinkedApp(views));
        for (String view : views) {
            verify(send(HttpMethod.GET, view, null, null, "api-key", "default-key"), 403);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void listingsDoNotShowLinkedDeployment() {
        List<String> listings = new CopyOnWriteArrayList<>();
        viaHolder("linked-app", "default-key", "linked-app", key -> {
            for (String listing : List.of("/openai/models", "/v1/deployments")) {
                Response response = send(HttpMethod.GET, listing, null, null, "api-key", key);
                verify(response, 200);
                listings.add(response.body());
            }
            return null;
        });
        assertEquals(2, listings.size());
        for (String listing : listings) {
            assertFalse(listing.contains("\"hidden-model\"") || listing.contains("\"hidden-alias\""), listing);
        }
    }

    // ---- router-deployment "Delegated links of a proxy router" ----

    @Test
    @DialConfigLocation(CONFIG)
    void proxyRouterCallsHiddenModel() {
        verify(viaHolder("r-proxy", "default-key", "r-proxy", key -> chat("hidden-model", key)), 200);
        verify(chat("hidden-model", "default-key"), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void proxyRouterWithoutLinkStillForbidden() {
        verify(viaHolder("r-proxy", "default-key", "r-proxy", key -> chat("private-model", key)), 403);
    }

    // ---- resource-dependencies "Limits of a granted deployment" (mixed-key: default-user and limited-user) ----

    @Test
    @DialConfigLocation(CONFIG)
    void linkedDeploymentTakesTheRolesOfTheHolderCalledDirectly() {
        useUpTheLimitOfLimitedUser();
        verify(viaHolder("linked-app", "mixed-key", "linked-app", key -> chat("hidden-model", key)), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void linkedDeploymentTakesAllRolesWhenTheHolderHasNoUserRoles() {
        useUpTheLimitOfLimitedUser();
        verify(viaHolder("r-proxy", "mixed-key", "r-proxy", key -> chat("hidden-model", key)), 429);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void linkedDeploymentTakesTheRolesOfTheAliasTheClientCalled() {
        useUpTheLimitOfLimitedUser();
        verify(viaHolder("app-both", "mixed-key", "linked-app", key -> chat("hidden-model", key)), 429);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void linkedDeploymentTakesTheRolesOfTheTargetOfAnAliasWithoutUserRoles() {
        useUpTheLimitOfLimitedUser();
        verify(viaHolder("app-open", "mixed-key", "linked-app", key -> chat("hidden-model", key)), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    @SneakyThrows
    void linkedDeploymentThatAdmitsTheCallerKeepsItsOwnLimits() {
        verify(viaHolder("linked-app", "mixed-key", "linked-app", key -> chat("limited-model", key)), 200);
        Thread.sleep(1000); // usage is saved after the answer
        verify(viaHolder("linked-app", "mixed-key", "linked-app", key -> chat("limited-model", key)), 429);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void keyOfLinkedDeploymentNamesNoAlias() {
        AtomicReference<ApiKeyData> modelKey = keepTheModelKey();
        verify(viaHolder("app-front", "default-key", "linked-app", key -> chat("hidden-model", key)), 200);
        assertEquals(Set.of("models/platform/hidden-model"), modelKey.get().getPerRequestSharedResources().keySet());
        assertEquals(Set.of(ResourceAccessType.READ),
                modelKey.get().getPerRequestSharedResources().get("models/platform/hidden-model").permissions());
        assertEquals("app-front", modelKey.get().getRootDeployment());
        assertNull(modelKey.get().getAliasName());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void limitsViewOfLinkedDeploymentShowsTheLimitsOfCall() {
        Response limits = viaHolder("app-both", "mixed-key", "linked-app", key ->
                send(HttpMethod.GET, "/v1/deployments/hidden-model/limits", null, null, "api-key", key));
        verify(limits, 200);
        assertEquals(1, new JsonObject(limits.body()).getJsonObject("dayTokenStats").getLong("total"), limits.body());
    }

    // ---- resource-dependencies "Links to routers and aliases" ----

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCallsAnAliasOverRouterThroughItsLink() {
        verdict.set("{\"candidates\": [\"hidden-alias\"]}");
        AtomicReference<ApiKeyData> modelKey = keepTheModelKey();
        Response call = viaHolder("linked-app", "default-key", "linked-app", key -> chat("tier-front", key));
        verify(call, 200);
        assertEquals("tier-front", new JsonObject(call.body()).getString("model"));
        assertEquals(List.of("linked-app", "tier-front", "r-linked", "hidden-alias", "hidden-model"), modelKey.get().getExecutionPath());
        try (TestWebServer server = server()) {
            for (String hidden : List.of("tier-front", "r-linked", "hidden-alias", "hidden-model")) {
                verify(chat(hidden, "default-key"), 403);
            }
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationCallsRouterThroughItsLink() {
        Response call = viaHolder("app-front", "default-key", "linked-app", key -> chat("r-linked", key));
        verify(call, 200);
        assertEquals("r-linked", new JsonObject(call.body()).getString("model"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void linkedRouterDoesNotGrantByTheApplicationsLinks() {
        verify(viaHolder("linked-app", "default-key", "linked-app", key -> chat("r-bare", key)), 403);
        assertTrue(received.stream().noneMatch(request -> request.getPath().equals(HIDDEN_MODEL_PATH)));
        assertTrue(lastDecide().getHeader("X-DIAL-ROUTER-ATTEMPTS").contains("\"reason\":\"forbidden\""));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void linkToToolsetAliasGrantsNothing() {
        List<String> views = List.of("/v1/deployments/tools-alias", "/v1/deployments/tools-alias/limits");
        assertEquals(List.of(403, 403), viewsThroughLinkedApp(views));
    }

    // ---- router-deployment "Stored response of a granted candidate" ----

    @Test
    @DialConfigLocation(CONFIG)
    void applicationReadsBackThroughItsLinkToAnAliasOverTheRouter() {
        Response stored = createAndReadBack("linked-app", "tier-front");
        verify(stored, 200);
        assertEquals("tier-front", new JsonObject(stored.body()).getString("model"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void applicationReadsBackThroughItsLinkToTheRouter() {
        Response stored = createAndReadBack("router-app", "r-linked");
        verify(stored, 200);
        assertEquals("r-linked", new JsonObject(stored.body()).getString("model"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void decideKeyDoesNotOpenStoredResponse() {
        AtomicReference<String> storedId = new AtomicReference<>();
        AtomicReference<Integer> readByDecideKey = new AtomicReference<>();
        origins.put("/decide", request -> {
            received.add(request);
            if (storedId.get() != null) {
                readByDecideKey.set(send(HttpMethod.GET, "/openai/v1/responses/" + storedId.get(), null, null,
                        "api-key", request.getHeader("api-key")).status());
            }
            return json(verdict.get());
        });
        viaHolder("router-app", "default-key", "router-app", key -> {
            Response created = createResponse("r-linked", key, false);
            storedId.set(new JsonObject(created.body()).getString("id"));
            return created;
        });
        verify(viaHolder("router-app", "default-key", "router-app", key -> chat("r-linked", key)), 200);
        assertEquals(403, readByDecideKey.get());
    }

    // ---- resource-dependencies "Background response behind a delegated link" ----

    @Test
    @DialConfigLocation(CONFIG)
    void backgroundResponseThroughLinkToHiddenAliasEndsAsUsual() {
        List<AnalyticsLogContext> rows = captureRows();
        try (TestWebServer server = server()) {
            verify(callThroughHolder("linked-app", "default-key", "linked-app", key -> createResponse("hidden-alias", key, true)), 200);
            // Core's polls reach the origin
            awaitRows(rows, 3);
        }
        assertJobsEnded(rows, "hidden-alias", "hidden-model");
    }

    @Test
    @DialConfigLocation(CONFIG)
    void backgroundResponseThroughLinkToAnAliasOverRouterEndsAsUsual() {
        verdict.set("{\"candidates\": [\"hidden-alias\"]}");
        List<AnalyticsLogContext> rows = captureRows();
        try (TestWebServer server = server()) {
            verify(callThroughHolder("linked-app", "default-key", "linked-app", key -> createResponse("tier-front", key, true)), 200);
            awaitRows(rows, 5);
        }
        assertJobsEnded(rows, "tier-front", "hidden-alias", "hidden-model");
        assertEquals(200, rows.stream().filter(row -> row.getDecision() != null).collect(onlyElement()).getResponseStatusCode());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void storedResponseOfHiddenAliasStaysClosedToAnotherKey() {
        AtomicReference<String> id = new AtomicReference<>();
        viaHolder("linked-app", "default-key", "linked-app", key -> {
            Response created = createResponse("hidden-alias", key, false);
            id.set(new JsonObject(created.body()).getString("id"));
            return created;
        });
        try (TestWebServer server = server()) {
            verify(send(HttpMethod.GET, responsePath(id.get()), null, null, "api-key", "default-key"), 403);
        }
        verify(viaHolder("plain-app", "default-key", "plain-app",
                key -> send(HttpMethod.GET, responsePath(id.get()), null, null, "api-key", key)), 403);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void backgroundResponseEndsWhenTheAliasStopsAdmittingTheCaller() {
        String alias = "{\"userRoles\": [\"%s\"], \"target\": {\"path\": \"models/hidden-model\"}}";
        verify(send(HttpMethod.PUT, "/v1/aliases/public/job-v1", null, alias.formatted("default-user"), "authorization", "admin"), 200);
        List<AnalyticsLogContext> rows = captureRows();
        Response created;
        try (TestWebServer server = server()) {
            created = createResponse("aliases/public/job-v1", "default-key", true);
            verify(created, 200);
            verify(send(HttpMethod.PUT, "/v1/aliases/public/job-v1", null, alias.formatted("power-user"), "authorization", "admin"), 200);
            awaitRows(rows, 2);
            verify(send(HttpMethod.GET, responsePath(new JsonObject(created.body()).getString("id")), null, null,
                    "api-key", "default-key"), 403);
        }
        assertJobsEnded(rows, "aliases/public/job-v1", "hidden-model");
    }

    // ---- helpers ----

    @Override
    protected JsonObject additionalSettingsOverrides() {
        // a background job is polled soon enough for a test to see its rows
        return new JsonObject().put("backgroundJob", new JsonObject().put("initialPollIntervalMs", 300).put("schedulerTickIntervalMs", 200));
    }

    /**
     * Calls {@code entry} as {@code callerKey} and answers what {@code request} answers, sent by the origin of
     * {@code holder} with the per-request key it received.
     */
    private Response viaHolder(String entry, String callerKey, String holder, Function<String, Response> request) {
        try (TestWebServer server = server()) {
            return callThroughHolder(entry, callerKey, holder, request);
        }
    }

    /** {@link #viaHolder} while the test's own server answers. */
    private Response callThroughHolder(String entry, String callerKey, String holder, Function<String, Response> request) {
        AtomicReference<Response> answer = new AtomicReference<>();
        onOrigin(originOf(holder), key -> answer.set(request.apply(key)));
        verify(chat(entry, callerKey), 200);
        return answer.get();
    }

    /** The path of a stored response: an id may hold a stored alias's url, whose slashes are encoded. */
    private static String responsePath(String id) {
        return "/openai/v1/responses/" + UrlUtil.encodePathSegment(id);
    }

    private List<Integer> viewsThroughLinkedApp(List<String> views) {
        List<Integer> statuses = new CopyOnWriteArrayList<>();
        viaHolder("linked-app", "default-key", "linked-app", key -> {
            for (String view : views) {
                statuses.add(send(HttpMethod.GET, view, null, null, "api-key", key).status());
            }
            return null;
        });
        return statuses;
    }

    /** Creates a stored response through {@code model} with the key of {@code holder}, and reads it back with that key. */
    private Response createAndReadBack(String holder, String model) {
        return viaHolder(holder, "default-key", holder, key -> {
            Response created = createResponse(model, key, false);
            verify(created, 200);
            return send(HttpMethod.GET, "/openai/v1/responses/" + new JsonObject(created.body()).getString("id"), null, null, "api-key", key);
        });
    }

    private Response createResponse(String model, String key, boolean background) {
        return send(HttpMethod.POST, "/openai/v1/responses", null,
                "{\"model\":\"" + model + "\",\"" + (background ? "background" : "store") + "\":true,\"input\":\"hi\"}",
                "api-key", key, "content-type", "application/json");
    }

    /** limited-user's day limit of 1 token for hidden-model is used up by a call through r-proxy, which counts every role. */
    @SneakyThrows
    private void useUpTheLimitOfLimitedUser() {
        verify(viaHolder("r-proxy", "mixed-key", "r-proxy", key -> chat("hidden-model", key)), 200);
        Thread.sleep(1000); // usage is saved after the answer
    }

    private AtomicReference<ApiKeyData> keepTheModelKey() {
        AtomicReference<ApiKeyData> modelKey = new AtomicReference<>();
        origins.put(HIDDEN_MODEL_PATH, request -> {
            received.add(request);
            modelKey.set(readKey(request.getHeader("api-key")));
            return json(COMPLETION);
        });
        return modelKey;
    }

    private void onOrigin(String path, Consumer<String> withKey) {
        origins.put(path, request -> {
            received.add(request);
            withKey.accept(request.getHeader("api-key"));
            return json(COMPLETION);
        });
    }

    private static String originOf(String deployment) {
        return "/openai/deployments/" + deployment + "/chat/completions";
    }

    private MockResponse forward(String path, RecordedRequest request, String key) {
        Response answer = send(HttpMethod.POST, path, null, request.getBody().readUtf8(), "api-key", key, "content-type", "application/json");
        return TestWebServer.createResponse(answer.status(), answer.body(), "content-type", "application/json");
    }

    private Response chat(String deployment, String key) {
        return send(HttpMethod.POST, originOf(deployment), null, CHAT_BODY, "api-key", key, "content-type", "application/json");
    }

    private Response tokenize(String key) {
        return send(HttpMethod.POST, "/v1/deployments/hidden-model/tokenize", null, "{\"inputs\":[\"hi\"]}",
                "api-key", key, "content-type", "application/json");
    }

    private TestWebServer server() {
        return new TestWebServer(4848, request -> {
            TestWebServer.Handler origin = origins.get(request.getPath());
            if (origin != null) {
                return origin.map(request);
            }
            received.add(request);
            return answer(request);
        });
    }

    private MockResponse answer(RecordedRequest request) {
        String path = request.getPath();
        if (path.endsWith("/decide")) {
            return json(verdict.get());
        }
        if (path.startsWith("/anthropic/")) {
            return json(MESSAGE);
        }
        if (path.startsWith("/openai/v1/responses")) {
            // a background create is accepted as queued; the poll that follows finds it completed
            boolean background = "POST".equals(request.getMethod()) && request.getBody().clone().readUtf8().contains("\"background\":true");
            return json(background ? QUEUED : RESPONSE);
        }
        if (path.endsWith("/tokenize")) {
            return json("{\"outputs\":[]}");
        }
        if (path.endsWith("/mcp")) {
            return json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
        }
        return json(COMPLETION);
    }

    private static MockResponse json(String body) {
        return TestWebServer.createResponse(200, body, "content-type", "application/json");
    }

    private RecordedRequest lastDecide() {
        return received.stream().filter(request -> request.getPath().endsWith("/decide")).toList().getLast();
    }

    @SneakyThrows
    private ApiKeyData readKey(String key) {
        return apiKeyStore.getApiKeyData(key, null).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @SneakyThrows
    private List<AnalyticsLogContext> captureRows() {
        List<AnalyticsLogContext> rows = new CopyOnWriteArrayList<>();
        LogStore store = rows::add;
        Field field = Proxy.class.getDeclaredField("logStore");
        field.setAccessible(true);
        field.set(dial.getProxy(), store);
        // a background job's row is written by the job service, which holds its own reference
        Field jobField = BackgroundJobService.class.getDeclaredField("logStore");
        jobField.setAccessible(true);
        jobField.set(dial.getProxy().getBackgroundJobService(), store);
        return rows;
    }

    @SneakyThrows
    private static void awaitRows(List<AnalyticsLogContext> rows, int count) {
        for (int i = 0; i < 250 && rows.size() < count; i++) {
            Thread.sleep(20);
        }
        Thread.sleep(100);
        assertEquals(count, rows.size(), () -> rows.stream().map(AnalyticsLogContext::getDeploymentName).toList().toString());
    }

    /** The jobs of {@code deployments} ended through Core's own poll: their rows carry the result, not a job Core gave up on. */
    private static void assertJobsEnded(List<AnalyticsLogContext> rows, String... deployments) {
        for (String deployment : deployments) {
            AnalyticsLogContext row = rows.stream().filter(candidate -> deployment.equals(candidate.getDeploymentName())
                    && candidate.getDecision() == null).collect(onlyElement());
            assertEquals(200, row.getResponseStatusCode(), deployment);
            assertNotNull(row.getResponseBody(), deployment);
        }
    }
}
