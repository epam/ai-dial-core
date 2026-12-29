package com.epam.aidial.core.server;

import com.epam.aidial.core.server.data.LimitStats;
import com.epam.aidial.core.server.log.AnalyticsLogContext;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The interface definitions other than OpenAI Decisions, which {@link DecisionsApiTest} covers in full: each is served from its
 * declaration alone, so these tests pin what the declaration sets (route, upstream path, usage) on top of the shared flow.
 */
class InterfaceDefinitionsApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/defined-apis.json";

    /**
     * @param path             the route the client calls, which the origin is called on under its base url
     * @param body             the request
     * @param answer           the origin's answer, reporting usage in the API's own shape
     * @param upstreamEndpoint the {@code X-UPSTREAM-ENDPOINT} the upstream's base url and the API's path give
     */
    record Case(String name, String api, String deployment, String path, String body, String answer, String upstreamEndpoint, String upstreamKey,
                long promptTokens, long totalTokens, String cost) {
        @Override
        public String toString() {
            return name;
        }
    }

    static List<Case> cases() {
        return List.of(
                new Case("geminiDecisions", "geminiDecisions", "gemini", "/gemini/v1beta/decisions",
                        """
                        {"model": "gemini", "input": "Is it billing?", "questions": {"billing": {"type": "noul", "instructions": "Billing?"}}}
                        """,
                        """
                        {"answers": {"billing": {"type": "noul", "noul": 0.9}},
                         "usage": {"total_input_tokens": 1000, "total_cached_tokens": 400, "total_output_tokens": 0, "total_tokens": 1000}}
                        """,
                        "https://generativelanguage.googleapis.com/v1beta/decisions", "google-key",
                        // 600 prompt tokens at 0.000001 and 400 cached ones at 0.0000001
                        1000, 1000, "0.00064"),
                // Microsoft Foundry serves TypeSafe System One under /providers/microsoft
                new Case("typesafeSystemOne on Foundry", "typesafeSystemOne", "foundry-system-one", "/typesafe/v1/systemone",
                        """
                        {"model": "foundry-system-one", "state": "The API returns 500.", "questions": {"team": {"type": "choice",
                         "instructions": "Which team?", "criteria": {"billing": "Charges", "engineering": "Bugs"}}}}
                        """,
                        """
                        {"model": "microsoft-decision-1.1", "answers": {"team": {"type": "choice", "choice": "engineering"}},
                         "usage": {"input_tokens": 238, "output_tokens": 0}}
                        """,
                        "https://my-resource.services.ai.azure.com/providers/microsoft/v1/systemone", "azure-key",
                        // the answer reports no total: it is the prompt and the completion tokens together
                        238, 238, "0.000238"),
                new Case("typesafeSystemOne", "typesafeSystemOne", "typesafe-system-one", "/typesafe/v1/systemone",
                        """
                        {"model": "typesafe-system-one", "state": {"message": "Charged twice"}, "questions": {"is_billing": {"type": "noul"}}}
                        """,
                        """
                        {"model": "jev-1.14.0", "answers": {"is_billing": {"type": "noul", "noul": 0.98}},
                         "usage": {"input_tokens": 120, "output_tokens": 12}}
                        """,
                        "https://api.typesafe.ai/v1/systemone", "typesafe-key",
                        120, 132, "0.00012"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DialConfigLocation(CONFIG)
    void servedFromTheDefinition(Case api) {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, api.path(), request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, api.answer(), "Content-Type", "application/json");
            });

            Response response = post(api.path(), api.body());

            assertEquals(200, response.status());
            assertEquals(api.answer(), response.body());
            RecordedRequest origin = captured.get();
            assertEquals(api.path(), origin.getPath());
            assertEquals(parseTree(api.body()), parseTree(origin.getBody().clone().readUtf8()));
            assertEquals(api.deployment(), origin.getHeader("X-DIAL-DEPLOYMENT-ID"));
            assertEquals(api.upstreamEndpoint(), origin.getHeader("X-UPSTREAM-ENDPOINT"));
            assertEquals(api.upstreamKey(), origin.getHeader("X-UPSTREAM-KEY"));

            AnalyticsLogContext row = awaitAnalyticsRows(1).getFirst();
            assertEquals(api.deployment(), row.getDeploymentName());
            assertEquals(api.promptTokens(), row.getTokenUsage().getPromptTokens());
            assertEquals(api.totalTokens(), row.getTokenUsage().getTotalTokens());
            assertEquals(0, new BigDecimal(api.cost()).compareTo(row.getTokenUsage().getCost()), String.valueOf(row.getTokenUsage().getCost()));
            assertUsed(api.deployment(), api.totalTokens());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DialConfigLocation(CONFIG)
    void listed(Case api) {
        Response response = send(HttpMethod.GET, "/v1/deployments/" + api.deployment(), null, null);

        assertEquals(200, response.status());
        // the model's kind, then the APIs it serves
        assertEquals(parseTree("[\"chat\", \"" + api.api() + "\"]"), parseTree(response.body()).get("interfaces"));
    }

    @Test
    @DialConfigLocation(CONFIG)
    void deploymentNotServingTheApi() {
        Response response = post("/gemini/v1beta/decisions", "{\"model\": \"responses-only\", \"input\": \"hi\"}");

        assertEquals(503, response.status());
        assertEquals("Gemini decisions not supported for this deployment type", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void systemOneDeploymentNotServingTheApi() {
        Response response = post("/typesafe/v1/systemone", "{\"model\": \"responses-only\", \"state\": \"s\"}");

        assertEquals(503, response.status());
        assertEquals("TypeSafe System One not supported for this deployment type", response.body());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void overridePathOfTheGeminiOperation() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/g/gemini-latest", request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"answers\": {}}", "Content-Type", "application/json");
            });

            assertEquals(200, post("/gemini/v1beta/decisions", "{\"model\": \"gemini-path\", \"input\": \"hi\", \"questions\": {}}").status());

            assertEquals("/g/gemini-latest", captured.get().getPath());
            assertEquals("gemini-latest", parseTree(captured.get().getBody().clone().readUtf8()).get("model").asText());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void overridePathOfTheOperation() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/s1/jev-latest", request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"answers\": {}}", "Content-Type", "application/json");
            });

            assertEquals(200, post("/typesafe/v1/systemone", "{\"model\": \"typesafe-path\", \"state\": \"s\", \"questions\": {}}").status());

            assertEquals("/s1/jev-latest", captured.get().getPath());
            assertEquals("jev-latest", parseTree(captured.get().getBody().clone().readUtf8()).get("model").asText());
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void geminiPrefixEndsAtTheLastItemOfInput() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/gemini/v1beta/decisions", request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"answers\": {}}", "Content-Type", "application/json");
            });

            assertEquals(200, post("/gemini/v1beta/decisions", "{\"model\": \"gemini-cache\", \"input\": [\"a\", \"b\"], \"questions\": {}}").status());

            assertEquals("prefix.body.input[1]", captured.get().getHeader("X-DIAL-CACHE-BREAKPOINT-PATH"));
        }
    }

    @Test
    @DialConfigLocation(CONFIG)
    void systemOneHasNoPrefix() {
        AtomicReference<RecordedRequest> captured = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4848)) {
            server.map(HttpMethod.POST, "/typesafe/v1/systemone", request -> {
                captured.set(request);
                return TestWebServer.createResponse(200, "{\"answers\": {}}", "Content-Type", "application/json");
            });

            assertEquals(200, post("/typesafe/v1/systemone", "{\"model\": \"typesafe-cache\", \"state\": [\"a\", \"b\"], \"input\": [\"a\", \"b\"], \"questions\": {}}").status());

            assertNull(captured.get().getHeader("X-DIAL-CACHE-BREAKPOINT-PATH"));
        }
    }

    private Response post(String path, String body) {
        return send(HttpMethod.POST, path, null, body, "Content-Type", "application/json");
    }

    private void assertUsed(String deployment, long expected) {
        awaitCondition(() -> {
            Response response = send(HttpMethod.GET, "/v1/deployments/" + deployment + "/limits", null, null);
            LimitStats stats = ProxyUtil.convertToObject(response.body(), LimitStats.class);
            return stats != null && stats.getDayTokenStats().getUsed() == expected;
        });
    }

    @SneakyThrows
    private static JsonNode parseTree(String json) {
        return ProxyUtil.MAPPER.readTree(json);
    }
}
