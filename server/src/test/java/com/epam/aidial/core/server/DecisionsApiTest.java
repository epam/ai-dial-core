package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The openaiDecisions scenarios of decision-apis, deployment-origin, app-to-model-accounting,
 * deployment-interfaces-config and upstream-cache-affinity.
 */
class DecisionsApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/decisions.json";
    private static final String PATH = "/openai/v1/decisions";
    private static final String QUESTIONS = "[{\"type\":\"predicate\",\"name\":\"q\",\"instructions\":\"ok?\"}]";
    private static final String ANSWER = "{\"model\":\"gpt-6-luna\",\"answers\":[{\"type\":\"predicate\",\"name\":\"q\",\"probability\":1.0}],"
            + "\"usage\":{\"input_tokens\":1000,\"input_tokens_details\":{\"cached_tokens\":400,\"cache_write_tokens\":0},"
            + "\"output_tokens\":0,\"output_tokens_details\":{\"reasoning_tokens\":0},\"total_tokens\":1000}}";

    private static String body(String model, String input) {
        return "{\"model\":\"" + model + "\",\"input\":" + input + ",\"questions\":" + QUESTIONS + "}";
    }

    private Response post(String body, String... headers) {
        String[] all = new String[headers.length + 2];
        all[0] = "Content-Type";
        all[1] = "application/json";
        System.arraycopy(headers, 0, all, 2, headers.length);
        return send(HttpMethod.POST, PATH, null, body, all);
    }

    private static TestWebServer.Handler answering(AtomicReference<RecordedRequest> captured, String answer) {
        return request -> {
            captured.set(request);
            return TestWebServer.createResponse(200, answer, "Content-Type", "application/json");
        };
    }

    @Test
    @DialConfigLocation(CONFIG)
    void forwardedUnderBaseUrl() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            Response response = post(body("d-base", "\"hi\""));

            assertEquals(200, response.status());
            assertEquals(ANSWER, response.body());
            RecordedRequest origin = captured.get();
            assertEquals(PATH, origin.getPath());
            assertEquals(parseTree(body("d-base", "\"hi\"")), parse(origin));
            assertNotNull(origin.getHeader("api-key"));
            assertTrue(!"proxyKey1".equals(origin.getHeader("api-key")));
            assertNotNull(origin.getHeader("X-DIAL-DEPLOYMENT-FEATURES"));
            assertEquals("d-base", origin.getHeader("X-DIAL-DEPLOYMENT-ID"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void overrideName() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-override", "\"hi\"")).status());

            assertEquals("real-d", parse(captured.get()).get("model").asText());
            assertEquals("real-d", captured.get().getHeader("X-DIAL-OVERRIDE-NAME"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void overridePath() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/decide/real-d", answering(captured, ANSWER));

            assertEquals(200, post(body("d-path", "\"hi\"")).status());

            assertEquals("/decide/real-d", captured.get().getPath());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void defaultsComeFromTheEntryOnly() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-defaults", "\"hi\"")).status());

            JsonNode origin = parse(captured.get());
            assertEquals("k", origin.get("prompt_cache_key").asText());
            assertFalse(origin.has("temperature"), origin.toString());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void originErrorIsRelayedAndChargesNothing() {
        try (TestWebServer server = new TestWebServer(4848)) {
            String error = "{\"error\":{\"message\":\"bad\"}}";
            server.map(HttpMethod.POST, PATH, 400, error, "Content-Type", "application/json");

            Response response = post(body("d-priced", "\"hi\""));

            assertEquals(400, response.status());
            assertEquals(error, response.body());
            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(400, row.getResponseStatusCode());
            assertUsed("d-priced", 0);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void streamFlagIsForwardedAndTheOriginsRefusalRelayed() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, request -> {
                captured.set(request);
                return TestWebServer.createResponse(400, "{\"error\":{\"message\":\"stream\"}}", "Content-Type", "application/json");
            });

            Response response = post("{\"model\":\"d-base\",\"stream\":true,\"input\":\"hi\",\"questions\":" + QUESTIONS + "}");

            assertEquals(400, response.status());
            assertTrue(parse(captured.get()).get("stream").asBoolean());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void urlsInTheBodyAreForwardedUnchanged() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        String url = "files/" + bucket + "/image.png";
        String input = "[{\"role\":\"user\",\"content\":[{\"type\":\"input_image\",\"image_url\":\"" + url + "\"}]}]";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-base", input)).status());

            assertEquals(url, parse(captured.get()).at("/input/0/content/0/image_url").asText());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void fileTheBodyNamesIsNotGrantedToTheDeployment() {
        AtomicReference<ApiKeyData> perRequestKey = new AtomicReference<>();
        String url = "files/" + bucket + "/image.png";
        String input = "[{\"role\":\"user\",\"content\":[{\"type\":\"input_image\",\"image_url\":\"" + url + "\"}]}]";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, request -> {
                perRequestKey.set(readKey(request.getHeader("api-key")));
                return TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json");
            });

            assertEquals(200, post(body("d-base", input)).status());

            // the caller owns the file, so an attachment function in the chain would have granted it to this key
            assertTrue(perRequestKey.get().getAttachedFiles().isEmpty(), perRequestKey.get().getAttachedFiles().toString());
            assertTrue(perRequestKey.get().getAttachedFolders().isEmpty());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void wrongContentType() {
        Response response = send(HttpMethod.POST, PATH, null, body("d-base", "\"hi\""), "Content-Type", "text/plain");

        assertEquals(415, response.status());
        assertEquals("Only application/json is supported", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void bodyNotJson() {
        Response response = post("not-json");

        assertEquals(422, response.status());
        assertEquals("Failed to receive body", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void noModel() {
        Response response = post("{\"input\":\"hi\",\"questions\":[]}");

        assertEquals(400, response.status());
        assertEquals("model is required", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void modelThatIsNoTextIsNoModel() {
        for (String model : List.of("null", "5", "true", "\"\"", "\" \"")) {
            Response response = post("{\"model\":" + model + ",\"input\":\"hi\",\"questions\":[]}");

            assertEquals(400, response.status(), model);
            assertEquals("model is required", response.body(), model);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void bodyThatIsNoObjectIsRefused() {
        for (String body : List.of("[]", "\"d-base\"", "5", "null")) {
            Response response = post(body);

            assertEquals(422, response.status(), body);
            assertEquals("Failed to receive body", response.body(), body);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void unversionedPathIsNotRouted() {
        Response response = send(HttpMethod.POST, "/openai/decisions", null, body("d-base", "\"hi\""), "Content-Type", "application/json");

        assertEquals(404, response.status());
        assertEquals("Route is not found", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void onlyResponsesDeclared() {
        try (TestWebServer server = new TestWebServer(4848)) {
            Response response = post("{\"model\":\"d-responses-only\"}");

            assertEquals(503, response.status());
            assertEquals("OpenAI decisions not supported for this deployment type", response.body());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void legacyFieldsDoNotServeDecisions() {
        Response response = post("{\"model\":\"d-legacy\"}");

        assertEquals(503, response.status());
        assertEquals("OpenAI decisions not supported for this deployment type", response.body());
        Response listing = send(HttpMethod.GET, "/v1/deployments/d-legacy", null, null);
        assertFalse(listing.body().contains("openaiDecisions"), listing.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamWithoutId() {
        Response response = post(body("d-no-id", "\"hi\""));

        assertEquals(503, response.status());
        assertEquals("Upstream is missing required id", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interceptorIsSkipped() {
        AtomicInteger guard = new AtomicInteger();
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));
            server.map(HttpMethod.POST, "/guard" + PATH, request -> {
                guard.incrementAndGet();
                return TestWebServer.createResponse(200, ANSWER);
            });

            assertEquals(200, post(body("d-guarded", "\"hi\"")).status());

            assertNotNull(captured.get());
            assertEquals(0, guard.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void deploymentClosedToPerRequestKeysIsRefused() {
        try (TestWebServer server = new TestWebServer(4848)) {
            AtomicReference<String> appKey = new AtomicReference<>();
            server.map(HttpMethod.POST, "/app" + PATH, request -> {
                appKey.set(request.getHeader("api-key"));
                Response call = send(HttpMethod.POST, PATH, null, body("d-closed", "\"hi\""),
                        "api-key", request.getHeader("api-key"), "Content-Type", "application/json");
                return TestWebServer.createResponse(call.status(), call.body(), "Content-Type", "application/json");
            });

            Response response = post(body("d-app", "\"hi\""));

            assertEquals(403, response.status());
            assertEquals("Deployment d-closed is not accessible by d-app", response.body());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void requestLimitReached() {
        try (TestWebServer server = new TestWebServer(4848)) {
            AtomicInteger originCalls = new AtomicInteger();
            server.map(HttpMethod.POST, PATH, request -> {
                originCalls.incrementAndGet();
                return TestWebServer.createResponse(200, ANSWER, "Content-Type", "application/json");
            });

            assertEquals(200, post(body("d-request-limited", "\"hi\""), "api-key", "limitedKey").status());
            awaitCondition(() -> post(body("d-request-limited", "\"hi\""), "api-key", "limitedKey").status() == 429);

            Response refused = post(body("d-request-limited", "\"hi\""), "api-key", "limitedKey");
            assertEquals(429, refused.status());
            JsonNode error = parseBody(refused);
            assertNotNull(error.get("error"));
            assertNotNull(refused.headers().get("retry-after"));
            // only the first call reached the origin
            assertEquals(1, originCalls.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void tokenLimitReached() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-token-limited", "\"hi\""), "api-key", "limitedKey").status());
            // the answer reported 1000 tokens against a day limit of 100
            awaitCondition(() -> post(body("d-token-limited", "\"hi\""), "api-key", "limitedKey").status() == 429);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void costWithCachedTokens() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-priced", "\"hi\"")).status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(1000, row.getTokenUsage().getPromptTokens());
            assertEquals(400, row.getTokenUsage().getPromptTokensDetails().getCachedTokens());
            assertEquals(0, new BigDecimal("0.00064").compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
            assertUsed("d-priced", 1000);
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void costWithCacheWriteTokens() {
        String answer = "{\"answers\":[],\"usage\":{\"input_tokens\":1000,\"input_tokens_details\":{\"cached_tokens\":400,\"cache_write_tokens\":50},"
                + "\"output_tokens\":0,\"total_tokens\":1000}}";
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, answer, "Content-Type", "application/json");

            assertEquals(200, post(body("d-priced-write", "\"hi\"")).status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(50, row.getTokenUsage().getPromptTokensDetails().getCacheWriteTokens());
            // 550 plain prompt tokens at 0.000001, 400 cache reads at 0.0000001 and 50 cache writes at 0.00000125
            assertEquals(0, new BigDecimal("0.0006525").compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void decisionTreeOnCachedTokens() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-tree", "\"hi\"")).status());

            // 400 cached tokens: `cachedReadTokens < 1` is false, so the prompt rate is 0.000002 for all 1000 prompt tokens
            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(0, new BigDecimal("0.002").compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void missingCountersCountAsZeroAndMissingTotalAsTheirSum() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, "{\"answers\":[],\"usage\":{\"input_tokens\":100}}", "Content-Type", "application/json");

            assertEquals(200, post(body("d-tree", "\"hi\"")).status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(100, row.getTokenUsage().getPromptTokens());
            assertEquals(0, row.getTokenUsage().getCompletionTokens());
            // the total the answer lacks is the prompt and the completion tokens together
            assertEquals(100, row.getTokenUsage().getTotalTokens());
            // `cachedReadTokens < 1` holds for the missing counter
            assertEquals(0, new BigDecimal("0.0001").compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void oneModelPricingForEveryInterface() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-both", "\"hi\"")).status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            // 1000 prompt tokens at the one `prompt` rate: cacheRead falls back to it
            assertEquals(0, new BigDecimal("0.001").compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void rowCarriesTheBodies() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-override", "\"hi\"")).status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals("d-override", row.getDeploymentName());
            assertEquals("real-d", parseTree(row.getRequestBody().toString()).get("model").asText());
            assertEquals(ANSWER, row.getResponseBody().toString());
            assertFalse(row.isBodiesOmitted());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamEndpointAndCredentials() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-upstream", "\"hi\"")).status());

            RecordedRequest origin = captured.get();
            assertEquals("https://res.openai.azure.com/openai/v1/decisions", origin.getHeader("X-UPSTREAM-ENDPOINT"));
            assertEquals("k2", origin.getHeader("X-UPSTREAM-KEY"));
            assertEquals("{\"a\":1}", origin.getHeader("X-UPSTREAM-EXTRA-DATA"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamEntryEndpointWins() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-upstream-endpoint", "\"hi\"")).status());

            assertEquals("https://other/decide", captured.get().getHeader("X-UPSTREAM-ENDPOINT"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamLegacyFieldsServeNothing() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-upstream-legacy", "\"hi\"")).status());

            assertNull(captured.get().getHeader("X-UPSTREAM-ENDPOINT"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void upstreamKeyIsInherited() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-upstream-endpoint", "\"hi\"")).status());

            assertNull(captured.get().getHeader("X-UPSTREAM-KEY"));
        }
    }

    // ---- deployment kinds

    @Test
    @DialConfigLocation(CONFIG)
    void applicationServesDecisions() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/app" + PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-app", "\"hi\"")).status());

            assertEquals("d-app", captured.get().getHeader("X-DIAL-DEPLOYMENT-ID"));
            assertNotNull(captured.get().getHeader("api-key"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void routerInProxyModeServesDecisions() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/router" + PATH, answering(captured, ANSWER));

            Response response = post(body("d-router", "\"hi\""));

            assertEquals(200, response.status());
            assertEquals(ANSWER, response.body());
            assertNotNull(captured.get());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void aliasServesDecisionsThroughItsTarget() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            Response response = post(body("d-quick", "\"hi\""));

            assertEquals(200, response.status());
            assertEquals("real-d", parse(captured.get()).get("model").asText());
            List<AnalyticsLogContext> rows = awaitAnalyticsRows(2);
            AnalyticsLogContext targetRow = rows.stream().filter(row -> "d-override".equals(row.getDeploymentName())).findFirst().orElseThrow();
            assertNotNull(targetRow.getRequestBody());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void routerInDecisionModeServesTheCandidate() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/decider/decide", 200, "{\"candidates\": [\"d-override\"]}", "Content-Type", "application/json");
            server.map(HttpMethod.POST, PATH, answering(captured, ANSWER));

            assertEquals(200, post(body("d-decider", "\"hi\"")).status());

            assertEquals("real-d", parse(captured.get()).get("model").asText());
            assertEquals("d-override", captured.get().getHeader("X-DIAL-DEPLOYMENT-ID"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void securedCallerRowIsWrittenWithoutBodies() {
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, 200, ANSWER, "Content-Type", "application/json");

            assertEquals(200, post(body("d-priced", "\"hi\""), "api-key", "securedKey").status());

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            // the log store drops the bodies of a row marked so when it writes it (GfLogStoreTest)
            assertTrue(row.isSecuredApiKey());
            assertEquals("d-priced", row.getDeploymentName());
            assertEquals(1000, row.getTokenUsage().getPromptTokens());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void interfaceConfigsListTheDecisionsEntry() {
        Response response = send(HttpMethod.GET, "/v1/deployments/d-both", null, null);

        assertEquals(200, response.status());
        JsonNode configs = parseBody(response).get("interface_configs");
        assertEquals(List.of("openaiResponses", "openaiDecisions"), fieldNames(configs));
        assertFalse(configs.get("openaiDecisions").get("features").get("chat_completion").asBoolean());
        assertFalse(configs.get("openaiDecisions").get("features").get("responses_api").asBoolean());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void listingAdvertisesDecisionsForEveryKind() {
        for (String id : List.of("d-base", "d-app", "d-router")) {
            Response response = send(HttpMethod.GET, "/v1/deployments/" + id, null, null);

            assertEquals(200, response.status(), id);
            assertTrue(parseBody(response).get("interfaces").toString().contains("openaiDecisions"), id + ": " + response.body());
        }
    }

    // ---- the upstream cache

    private static final String CACHE_ANSWER = "{\"answers\":[],\"usage\":{\"input_tokens\":2000,\"input_tokens_details\":{\"cached_tokens\":0}}}";

    @Test
    @DialConfigLocation(CONFIG)
    void breakpointHeaderSentWithTheLastItem() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, CACHE_ANSWER));

            assertEquals(200, post(body("d-cache", "[\"a\",\"b\"]")).status());

            assertEquals("prefix.body.input[1]", captured.get().getHeader("X-DIAL-CACHE-BREAKPOINT-PATH"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void noBreakpointHeaderWithoutTheFeature() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, answering(captured, CACHE_ANSWER));

            assertEquals(200, post(body("d-cache-off", "[\"a\",\"b\"]")).status());

            assertNull(captured.get().getHeader("X-DIAL-CACHE-BREAKPOINT-PATH"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void pinStoredAndUsedForOtherQuestions() {
        String second = "{\"model\":\"d-cache\",\"input\":[\"a\",\"b\"],\"questions\":[{\"type\":\"predicate\",\"name\":\"other\",\"instructions\":\"x?\"}]}";
        assertEquals("keyB", sendPinnedThenUnpinned(body("d-cache", "[\"a\",\"b\"]"), second, "prefix.body.input[1]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void longerInputSharesPrefix() {
        assertEquals("keyB", sendPinnedThenUnpinned(body("d-cache", "[\"a\"]"), body("d-cache", "[\"a\",\"b\"]"), "prefix.body.input[0]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void stringInputIsOneItem() {
        assertEquals("keyB", sendPinnedThenUnpinned(body("d-cache", "\"Hello\""), body("d-cache", "\"Hello\""), "prefix.body.input[0]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void differentFirstItemHasNoPin() {
        assertEquals("keyA", sendPinnedThenUnpinned(body("d-cache", "[\"a\",\"b\"]"), body("d-cache", "[\"c\",\"b\"]"), "prefix.body.input[1]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void responsesPinDoesNotRouteDecisions() {
        String responses = "{\"model\":\"d-cache\",\"input\":\"Hello\"}";
        assertEquals("keyA", sendPinnedThenOther("/openai/v1/responses", responses, PATH, body("d-cache", "\"Hello\""), "prefix.body.input[0]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void decisionsPinDoesNotRouteResponses() {
        String responses = "{\"model\":\"d-cache\",\"input\":\"Hello\"}";
        assertEquals("keyA", sendPinnedThenOther(PATH, body("d-cache", "\"Hello\""), "/openai/v1/responses", responses, "prefix.body.input[0]"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void headerIgnoredWithoutTheFeature() {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, PATH, request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                long expireAt = Instant.now().plusSeconds(600).getEpochSecond();
                return TestWebServer.createResponse(200, CACHE_ANSWER, "Content-Type", "application/json",
                        "X-DIAL-CACHE-BREAKPOINT-PATH", "prefix.body.input[0]", "X-DIAL-CACHE-EXPIRE-AT", String.valueOf(expireAt));
            });

            assertEquals(200, post(body("d-cache-off", "\"Hello\""), "X-UPSTREAM-ID", "up-b").status());
            assertEquals("keyB", upstreamKey.get());

            assertEquals(200, post(body("d-cache-off", "\"Hello\"")).status());
            // no pin was stored, so the balancer picks tier 0
            assertEquals("keyA", upstreamKey.get());
            assertNoPin();
        }
    }

    private String sendPinnedThenUnpinned(String first, String second, String breakpointPath) {
        return sendPinnedThenOther(PATH, first, PATH, second, breakpointPath);
    }

    /**
     * Sends {@code first} to {@code firstPath} forced to {@code up-b} (tier 1), which pins {@code breakpointPath} to it,
     * then {@code second} to {@code secondPath} with no {@code X-UPSTREAM-ID}, and returns the {@code X-UPSTREAM-KEY} of
     * the second origin request. Without a pin the balancer picks {@code up-a} (tier 0, {@code keyA}).
     */
    private String sendPinnedThenOther(String firstPath, String first, String secondPath, String second, String breakpointPath) {
        AtomicReference<String> upstreamKey = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            TestWebServer.Handler handler = request -> {
                upstreamKey.set(request.getHeader("X-UPSTREAM-KEY"));
                long expireAt = Instant.now().plusSeconds(600).getEpochSecond();
                return TestWebServer.createResponse(200, CACHE_ANSWER, "Content-Type", "application/json",
                        "X-DIAL-CACHE-BREAKPOINT-PATH", breakpointPath, "X-DIAL-CACHE-EXPIRE-AT", String.valueOf(expireAt));
            };
            server.map(HttpMethod.POST, PATH, handler);
            server.map(HttpMethod.POST, "/openai/v1/responses", handler);

            assertEquals(200, send(HttpMethod.POST, firstPath, null, first, "Content-Type", "application/json", "X-UPSTREAM-ID", "up-b").status());
            assertEquals("keyB", upstreamKey.get());
            awaitPin();

            assertEquals(200, send(HttpMethod.POST, secondPath, null, second, "Content-Type", "application/json").status());
            return upstreamKey.get();
        }
    }

    private RKeys redisKeys() throws ReflectiveOperationException {
        Field field = AiDial.class.getDeclaredField("redis");
        field.setAccessible(true);
        return ((RedissonClient) field.get(dial)).getKeys();
    }

    /** Waits for the pin the first request writes asynchronously; Redis starts empty for each test, so any pin key is it. */
    @SneakyThrows
    private void awaitPin() {
        RKeys keys = redisKeys();
        awaitCondition(() -> keys.getKeysByPattern("upstream_cache:*").iterator().hasNext());
    }

    @SneakyThrows
    private void assertNoPin() {
        Thread.sleep(300);
        assertFalse(redisKeys().getKeysByPattern("upstream_cache:*").iterator().hasNext());
    }

    // ---- helpers

    private void assertUsed(String deployment, long expected) {
        awaitCondition(() -> {
            Response response = send(HttpMethod.GET, "/v1/deployments/" + deployment + "/limits", null, null);
            LimitStats stats = ProxyUtil.convertToObject(response.body(), LimitStats.class);
            return stats != null && stats.getDayTokenStats().getUsed() == expected;
        });
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @SneakyThrows
    private static JsonNode parse(RecordedRequest request) {
        return ProxyUtil.MAPPER.readTree(request.getBody().clone().readUtf8());
    }

    @SneakyThrows
    private static JsonNode parseBody(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body());
    }

    @SneakyThrows
    private static JsonNode parseTree(String json) {
        return ProxyUtil.MAPPER.readTree(json);
    }

    @SneakyThrows
    private ApiKeyData readKey(String key) {
        return apiKeyStore.getApiKeyData(key, null).toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
