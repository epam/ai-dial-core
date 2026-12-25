package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.service.AdminConsentService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for slice 4S.0: {@code POST /v1/admin/apply}. Batch admin write
 * endpoint with manifest list, optional precheck, and per-entity status reporting.
 */
public class AdminApplyApiTest extends ResourceBaseTest {

    @Test
    @SneakyThrows
    void testApplyHappyPathAllKinds() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Interceptor",
                      "name": "interceptors/platform/apply-int-1",
                      "spec": {"endpoint": "http://localhost:4088/api/v1/interceptor/handle"}
                    },
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-model-1",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["apply-int-1"]
                      }
                    },
                    {
                      "kind": "Settings",
                      "name": "settings/platform/global",
                      "spec": {"globalInterceptors": [], "retriableErrorCodes": [502, 503]}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(3, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(0, parsed.get("failed").asInt());
        for (JsonNode r : parsed.get("results")) {
            assertEquals("APPLIED", r.get("status").asText(), () -> "Body: " + response.body());
        }
        verify(send(HttpMethod.GET, "/v1/interceptors/platform/apply-int-1", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-model-1", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyRouteEncryptsUpstreamSecretAtRest() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Route",
                      "name": "routes/platform/apply-route-secret",
                      "spec": {
                        "paths": ["/v1/apply-route-secret"],
                        "methods": ["GET"],
                        "upstreams": [
                          {"endpoint": "http://localhost:9876", "key": "route-secret-1"}
                        ]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());

        // Raw blob must never carry the plaintext secret — only its ENC[...] envelope.
        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.ROUTE,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "apply-route-secret");
        String rawBlob = resourceService.getResource(descriptor);
        assertNotNull(rawBlob, "Route blob must exist");
        assertTrue(rawBlob.contains("ENC["), () -> "Upstream secret must be encrypted at rest: " + rawBlob);
        assertFalse(rawBlob.contains("route-secret-1"), () -> "Plaintext upstream key must not appear in blob: " + rawBlob);

        // The merged in-memory Config (fed by the partial-update decrypt-in-place) must hold the
        // plaintext — this is what the request-forwarding path actually reads.
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        String canonicalId = MergedConfigStore.canonicalId(ResourceTypes.ROUTE,
                ResourceDescriptor.PLATFORM_BUCKET, "apply-route-secret");
        Route route = store.get().getRoutes().get(canonicalId);
        assertNotNull(route, "Applied route must be present in merged config");
        assertEquals("route-secret-1", route.getUpstreams().get(0).getKey());
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckRejectsOnDanglingRef() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-precheck-bad",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        JsonNode results = parsed.get("results");
        assertEquals(1, results.size());
        // Mirrors /v1/admin/validate: the offending entry stays FAILED on a precheck rejection.
        assertEquals("FAILED", results.get(0).get("status").asText());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-precheck-bad", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyRejectsCacheRateWithoutTokenUnit() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-bad-cache-pricing",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "pricing": {
                          "unit": "char_without_whitespace",
                          "prompt": "0.1",
                          "completion": "0.5",
                          "cacheRead": "0.01"
                        }
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        JsonNode results = parsed.get("results");
        assertEquals(1, results.size());
        assertEquals("FAILED", results.get(0).get("status").asText());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-bad-cache-pricing", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyRejectsModelWithUnservedInterface() {
        // Hard mode rejects the whole batch with a 422 envelope; the soft-mode twin
        // testApplySoftValidationStillRejectsUnservedInterface pins the 200-envelope shape.
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-unserved-interface",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interfaces": {"openaiChatCompletions": {}}
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals(1, results.size());
        assertEquals("FAILED", results.get(0).get("status").asText());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-unserved-interface", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyAcceptsModelWithInBatchTranslator() {
        // Manifest lists the Model first on purpose: DEPENDENCY_ORDER_COMPARATOR sorts Translator (3)
        // ahead of Model (9), and mutateScratch stages each success, so the translator is in scratch
        // by the time the model is validated. Author order must not matter.
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-batch-translated",
                      "spec": {
                        "type": "chat",
                        "baseUrl": "http://localhost:7001",
                        "interfaces": {
                          "openaiChatCompletions": {},
                          "anthropicMessages": {"mode": "translator", "translator": "batch-translator"}
                        }
                      }
                    },
                    {
                      "kind": "Translator",
                      "name": "translators/platform/batch-translator",
                      "spec": {
                        "in": "anthropicMessages",
                        "out": "openaiChatCompletions",
                        "baseUrl": "http://localhost:7001/translate"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        for (JsonNode result : results) {
            assertEquals("APPLIED", result.get("status").asText(),
                    () -> "Body: " + response.body());
        }
    }

    @Test
    @SneakyThrows
    void testApplyReportsPluginBeforeTranslator() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Translator",
                      "name": "translators/platform/apply-order-translator",
                      "spec": {
                        "in": "anthropicMessages",
                        "out": "openaiChatCompletions",
                        "baseUrl": "http://localhost:7001/translate"
                      }
                    },
                    {
                      "kind": "Plugin",
                      "name": "plugins/platform/apply-order-plugin",
                      "spec": {"pluginId": "test-echo", "settings": {"greeting": "hi"}}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals("plugins/platform/apply-order-plugin", results.get(0).get("entityId").asText(), response::body);
        assertEquals("translators/platform/apply-order-translator", results.get(1).get("entityId").asText(), response::body);
        verify(send(HttpMethod.GET, "/v1/plugins/platform/apply-order-plugin", null, "", "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyPluginManifestWithTheAlias() {
        String body = """
                {"manifests": [
                  {"kind": "Plugin", "name": "plugins/platform/apply-alias-plugin",
                   "spec": {"type": "test-echo", "settings": {"greeting": "hi"}}}
                ]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        assertEquals("APPLIED", ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0).get("status").asText(), response::body);
        Response get = send(HttpMethod.GET, "/v1/plugins/platform/apply-alias-plugin", null, "", "authorization", "admin");
        verify(get, 200);
        assertEquals("test-echo", ProxyUtil.MAPPER.readTree(get.body()).get("pluginId").asText(), get::body);
    }

    @Test
    @SneakyThrows
    void testApplyRouterWithItsInBatchTranslator() {
        // input order model, router, translator; processing order translator (3), router (5), model (9)
        String body = """
                {"manifests": [
                  {"kind": "Model", "name": "models/platform/apply-order-model",
                   "spec": {"type": "chat", "endpoint": "http://localhost:4848/chat"}},
                  {"kind": "Router", "name": "routers/platform/r-batch",
                   "spec": {"baseUrl": "http://localhost:4848", "interfaces": {"openaiChatCompletions": {},
                     "anthropicMessages": {"mode": "translator", "translator": "t-batch"}}}},
                  {"kind": "Translator", "name": "translators/platform/t-batch",
                   "spec": {"in": "anthropicMessages", "out": "openaiChatCompletions", "baseUrl": "http://localhost:4848/translate"}}
                ]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        List<String> order = new ArrayList<>();
        for (JsonNode result : results) {
            assertEquals("APPLIED", result.get("status").asText(), response::body);
            order.add(result.get("entityId").asText());
        }
        assertEquals(List.of("translators/platform/t-batch", "routers/platform/r-batch", "models/platform/apply-order-model"), order);
        verify(send(HttpMethod.GET, "/v1/routers/platform/r-batch", null, "", "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyTypedRouterWithItsInBatchSchema() {
        String body = """
                {"manifests": [
                  {"kind": "Router", "name": "routers/platform/r-typed-batch",
                   "spec": {"baseUrl": "http://localhost:4848", "applicationTypeSchemaId": "https://dial.test/batch-type",
                     "applicationProperties": {"tier": "medium"}, "interfaces": {"openaiChatCompletions": {}}}},
                  {"kind": "Schema", "name": "schemas/platform/batch-type",
                   "spec": {"$schema": "https://dial.epam.com/application_type_schemas/schema#", "$id": "https://dial.test/batch-type",
                     "dial:applicationTypeDisplayName": "Batch router type",
                     "properties": {"tier": {"type": "string", "dial:meta": {"dial:propertyKind": "server", "dial:propertyOrder": 1}}},
                     "required": ["tier"]}}
                ]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        for (JsonNode result : ProxyUtil.MAPPER.readTree(response.body()).get("results")) {
            assertEquals("APPLIED", result.get("status").asText(), response::body);
        }
        verify(send(HttpMethod.GET, "/v1/routers/platform/r-typed-batch", null, "", "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyRouterWithLegacyEndpointFailsWithoutPrecheck() {
        String body = """
                {"precheck": false, "manifests": [{"kind": "Router", "name": "routers/platform/r-bad",
                  "spec": {"endpoint": "http://router/chat", "interfaces": {"openaiChatCompletions": {}}}}]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode result = ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0);
        assertEquals("FAILED", result.get("status").asText());
        assertTrue(result.get("error").asText().contains("A router declares interfaces, not endpoint"), response::body);
        verify(send(HttpMethod.GET, "/v1/routers/platform/r-bad", null, "", "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckRejectsBatchWithFailingRouterAtomically() {
        String body = """
                {"manifests": [
                  {"kind": "Translator", "name": "translators/platform/t-mixed",
                   "spec": {"in": "anthropicMessages", "out": "openaiChatCompletions", "baseUrl": "http://localhost:4848/translate"}},
                  {"kind": "Router", "name": "routers/platform/r-mixed",
                   "spec": {"baseUrl": "http://localhost:4848", "interceptors": ["i1"], "interfaces": {"openaiChatCompletions": {}}}}
                ]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        List<String> statuses = new ArrayList<>();
        ProxyUtil.MAPPER.readTree(response.body()).get("results").forEach(r -> statuses.add(r.get("status").asText()));
        assertEquals(List.of("SKIPPED", "FAILED"), statuses, response::body);
        verify(send(HttpMethod.GET, "/v1/translators/platform/t-mixed", null, "", "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/routers/platform/r-mixed", null, "", "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckMixedBatchRejectedAtomically() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Interceptor",
                      "name": "interceptors/platform/apply-mixed-int",
                      "spec": {"endpoint": "http://localhost:4088/api/v1/interceptor/handle"}
                    },
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-mixed-bad",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt());
        JsonNode results = parsed.get("results");
        assertEquals(2, results.size());
        // Mirrors /v1/admin/validate: the offending entry stays FAILED; valid siblings collapse to
        // "skipped". Exactly one of each, regardless of dependency-sort order.
        int failed = 0;
        int skipped = 0;
        for (JsonNode r : results) {
            String status = r.get("status").asText();
            if ("FAILED".equals(status)) {
                failed++;
            } else if ("SKIPPED".equals(status)) {
                skipped++;
            }
        }
        assertEquals(1, failed, () -> "Body: " + response.body());
        assertEquals(1, skipped, () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/interceptors/platform/apply-mixed-int", null, "",
                "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-mixed-bad", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckFalsePartialFailure() {
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-partial-good",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    },
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-partial-bad",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-partial-good", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-partial-bad", null, "",
                "authorization", "admin"), 404);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SneakyThrows
    void testApplyPrecheckRejectsInvalidResourceDependencies(boolean emptyAccess) {
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null,
                invalidResourceDependenciesBatch(true, "apply-deps-precheck", emptyAccess), "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals("SKIPPED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
        JsonNode appResult = parsed.get("results").get(1);
        assertEquals("FAILED", appResult.get("status").asText(), () -> "Body: " + response.body());
        assertTrue(appResult.get("error").asText().startsWith("Invalid resource dependencies"), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-deps-precheck-model", null, "",
                "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/applications/platform/apply-deps-precheck-app", null, "",
                "authorization", "admin"), 404);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SneakyThrows
    void testApplyPrecheckFalseFailsInvalidResourceDependencies(boolean emptyAccess) {
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null,
                invalidResourceDependenciesBatch(false, "apply-deps-partial", emptyAccess), "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        JsonNode appResult = parsed.get("results").get(1);
        assertEquals("FAILED", appResult.get("status").asText(), () -> "Body: " + response.body());
        assertTrue(appResult.get("error").asText().startsWith("Invalid resource dependencies"), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-deps-partial-model", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/applications/platform/apply-deps-partial-app", null, "",
                "authorization", "admin"), 404);
    }

    private static String invalidResourceDependenciesBatch(boolean precheck, String prefix, boolean emptyAccess) {
        return """
                {
                  "precheck": %s,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/%s-model",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    },
                    {
                      "kind": "Application",
                      "name": "applications/platform/%s-app",
                      "spec": {
                        "endpoint": "http://example.com/v1/completions",
                        "resourceDependencies": [
                          {"kind": "dial.resourceLink", "link_id": "lnk_1", "target": {"url": "%s"}, "access": %s}
                        ]
                      }
                    }
                  ]
                }
                """.formatted(precheck, prefix, prefix, emptyAccess ? "files/public/f/" : "users/bob/files/f/", emptyAccess ? "[]" : "[\"read\"]");
    }

    @Test
    @SneakyThrows
    void applicationManifestWithRequiredStarAccepted() {
        String body = """
                {"precheck": true, "manifests": [{"kind": "Application", "name": "applications/platform/apply-required-star",
                  "spec": {"endpoint": "http://example.com/v1/completions", "resourceDependencies": [
                    {"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "*"}, "access": ["read"], "required": true}]}}]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode result = ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0);
        assertEquals("APPLIED", result.get("status").asText(), response::body);
        Response stored = send(HttpMethod.GET, "/v1/applications/platform/apply-required-star", null, "", "authorization", "admin");
        verify(stored, 200);
        ResourceDependencyTestSupport.assertNoRequired(new JsonObject(stored.body()));
        JsonNode application = ProxyUtil.MAPPER.readTree(stored.body());
        assertEquals("http://example.com/v1/completions", application.get("endpoint").asText());
        assertEquals(1, application.get("resource_dependencies").size());
        assertEquals("*", application.get("resource_dependencies").get(0).get("target").get("url").asText());
        assertEquals("READ", application.get("resource_dependencies").get(0).get("access").get(0).asText());
    }

    @Test
    @SneakyThrows
    void applyingRequiredToAnApprovedEntryKeepsTheApproval() {
        String name = "apply-required-approved";
        String url = "applications/platform/" + name;
        String entry = "{\"kind\": \"dial.resourceLink\", \"link_id\": \"l1\", \"target\": {\"url\": \"files/public/f/\"}, \"access\": [\"read\"]%s}";
        String manifest = """
                {"precheck": false, "manifests": [{"kind": "Application", "name": "%s",
                  "spec": {"endpoint": "http://example.com/v1/completions", "resourceDependencies": [%s]}}]}
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, manifest.formatted(url, entry.formatted("")), "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + name, null, reviewedResources(url), "authorization", "admin"), 200);
        ResourceDescriptor record = AdminConsentService.adminConsentDescriptor(name);
        String approval = dial.getProxy().getResourceService().getResource(record);
        assertNotNull(approval);

        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, manifest.formatted(url, entry.formatted(", \"required\": true")),
                "authorization", "admin");
        verify(response, 200);
        assertEquals("APPLIED", ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0).get("status").asText(), response::body);

        Response status = send(HttpMethod.GET, "/v1/admin-consent/" + name, null, "", "authorization", "admin");
        verify(status, 200);
        assertTrue(new JsonObject(status.body()).getBoolean("consented"), status::body);
        assertEquals(approval, dial.getProxy().getResourceService().getResource(record), "the approval record is not rewritten");
        ResourceDependencyTestSupport.assertNoRequired(send(HttpMethod.GET, "/v1/" + url, null, "", "authorization", "admin").body());
    }

    @Test
    @SneakyThrows
    void applicationManifestWithBrokenLinkFails() {
        String body = """
                {"precheck": true, "manifests": [{"kind": "Application", "name": "applications/platform/apply-broken-link",
                  "spec": {"endpoint": "http://example.com/v1/completions", "resourceDependencies": [
                    {"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "models/platform/hidden-model"}, "delegate": true,
                     "access": ["read", "write"]}]}}]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode result = ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0);
        assertEquals("FAILED", result.get("status").asText(), response::body);
        assertTrue(result.get("error").asText().startsWith("Invalid resource dependencies"), response::body);
    }

    @Test
    @SneakyThrows
    void routerManifestWithAnEntryThatIsNotDelegatedLinkFails() {
        String body = """
                {"precheck": false, "manifests": [{"kind": "Router", "name": "routers/platform/r-request",
                  "spec": {"baseUrl": "http://router", "mode": "decision", "interfaces": {"openaiChatCompletions": {}},
                    "resourceDependencies": [{"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "files/public/f/"},
                      "access": ["read"]}]}}]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode result = ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0);
        assertEquals("FAILED", result.get("status").asText(), response::body);
        assertTrue(result.get("error").asText().contains("Invalid resource dependencies"), response::body);
        verify(send(HttpMethod.GET, "/v1/routers/platform/r-request", null, "", "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyRouteUpstreamWithoutKeyFails() {
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Interceptor",
                      "name": "interceptors/platform/apply-route-nokey-int",
                      "spec": {"endpoint": "http://localhost:7001/forward"}
                    },
                    {
                      "kind": "Route",
                      "name": "routes/platform/apply-route-nokey",
                      "spec": {
                        "paths": ["/v1/apply-route-nokey"],
                        "methods": ["GET"],
                        "upstreams": [{"endpoint": "http://localhost:9876", "authType": "BEARER"}]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        JsonNode routeResult = parsed.get("results").get(1);
        assertEquals("FAILED", routeResult.get("status").asText(), () -> "Body: " + response.body());
        assertTrue(routeResult.get("error").asText().contains("requires a key"), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/interceptors/platform/apply-route-nokey-int", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/routes/platform/apply-route-nokey", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckFalseRejectsExtraDataOverlap() {
        // precheck=false must still reject an upstream whose extraData/secretExtraData share a
        // top-level key — overlap is a hard 422, never silently merged (no silent precedence).
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-overlap-bad",
                      "spec": {
                        "type": "chat",
                        "upstreams": [
                          {
                            "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                            "extraData": {"region": "us"},
                            "secretExtraData": {"region": "secret"}
                          }
                        ]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-overlap-bad", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyBundleKindReturns400() {
        String body = """
                {
                  "manifests": [
                    {"kind": "Bundle", "name": "x", "spec": {}}
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 400);
    }

    @Test
    @SneakyThrows
    void testApplyUnknownKindPrecheckTrueReturns422() {
        // precheck defaults to true: an unknown kind fails precheck and the whole batch is
        // rejected (422) — the valid sibling must NOT be applied.
        String body = """
                {
                  "manifests": [
                    {"kind": "Whatever", "name": "x", "spec": {}},
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-unknown-sibling",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        // The server dependency-sorts the batch, so locate the unknown-kind result by error rather
        // than by index. It must be FAILED with the canonical message; the sibling is "skipped".
        JsonNode unknownResult = null;
        for (JsonNode r : parsed.get("results")) {
            if (r.has("error") && r.get("error").asText().startsWith("Unknown kind:")) {
                unknownResult = r;
            }
        }
        assertNotNull(unknownResult, () -> "Body: " + response.body());
        assertEquals("FAILED", unknownResult.get("status").asText());
        assertEquals("Unknown kind: Whatever", unknownResult.get("error").asText());
        // Nothing applied — the valid sibling must not exist.
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-unknown-sibling", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyUnknownKindPrecheckFalsePerEntityFailed() {
        // precheck=false: the unknown kind is a per-entity FAILED inside a 200 batch; the valid
        // sibling is still applied.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {"kind": "Whatever", "name": "x", "spec": {}},
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-unknown-pf-sibling",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-unknown-pf-sibling", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyNonAdminReturns403() {
        String body = """
                {"manifests": []}
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "user"), 403);
    }

    @Test
    @SneakyThrows
    void testApplyDependencyOrderProof() {
        // Model listed BEFORE interceptor; server resorts so the cross-ref resolves.
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-order-model",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["apply-order-int"]
                      }
                    },
                    {
                      "kind": "Interceptor",
                      "name": "interceptors/platform/apply-order-int",
                      "spec": {"endpoint": "http://localhost:4088/api/v1/interceptor/handle"}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(2, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(0, parsed.get("failed").asInt());
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchema() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-1",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-model",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(0, parsed.get("failed").asInt());
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-1", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyModelCatalogPropertiesTypeMismatch() {
        String catalogSchemaBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-mismatch",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-model-mismatch",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object",
                        "properties": {"featured": {"type": "boolean"}}
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, catalogSchemaBody, "authorization", "admin"), 200);

        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-model-catalog-mismatch",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "catalogSchemaId": "https://dial.epam.com/catalog-schemas/apply-model-mismatch",
                        "catalogProperties": {"featured": "not-a-boolean"}
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-model-catalog-mismatch", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyPrecheckFalseRejectsModelCatalogPropertiesTypeMismatch() {
        // precheck=false must still reject non-conforming catalog_properties at real-apply time —
        // exercises ConfigApplyService#applyModel's check directly, bypassing ConfigValidationService.
        String catalogSchemaBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-precheck-false-catalog-mismatch",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-precheck-false-mismatch",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object",
                        "properties": {"featured": {"type": "boolean"}}
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, catalogSchemaBody, "authorization", "admin"), 200);

        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-precheck-false-model-mismatch",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "catalogSchemaId": "https://dial.epam.com/catalog-schemas/apply-precheck-false-mismatch",
                        "catalogProperties": {"featured": "not-a-boolean"}
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-precheck-false-model-mismatch", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaSurvivesUnrelatedApply() {
        // Regression for MergedConfigStore#shallowClone: partial-update writes (applyBatch et al.)
        // clone the merged Config off a fresh `new Config()`. Any Config map not explicitly carried
        // over in shallowClone reverts to its field-initializer default on the very next unrelated
        // admin write, silently wiping previously-applied entries of that type.
        String catalogSchemaBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-survive",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-survive-model",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, catalogSchemaBody, "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-survive", null, "",
                "authorization", "admin"), 200);

        String unrelatedBody = """
                {
                  "manifests": [
                    {
                      "kind": "Interceptor",
                      "name": "interceptors/platform/apply-catalog-unrelated-int",
                      "spec": {"endpoint": "http://localhost:4088/api/v1/interceptor/handle"}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, unrelatedBody, "authorization", "admin"), 200);

        // The unrelated write must not have dropped the previously-applied catalog schema.
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-survive", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaPublicBucketRejected() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/public/apply-catalog-schema-public",
                      "spec": {"type": "object"}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("FAILED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaDuplicateIdWithinBatchRejected() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-dup-a",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-dup-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    },
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-dup-b",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-dup-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        // Caught at precheck (default precheck=true): the first entry registers the $id in
        // scratch, the second collides with it — same skip/fail collapse as
        // testApplyPrecheckMixedBatchRejectedAtomically, so nothing is actually written.
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        assertEquals("SKIPPED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
        assertEquals("FAILED", parsed.get("results").get(1).get("status").asText(), () -> "Body: " + response.body());
        assertTrue(parsed.get("results").get(1).get("error").asText().contains("apply-dup-id"),
                () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-dup-a", null, "",
                "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-dup-b", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaDuplicateIdPrecheckFalsePartialResults() {
        // precheck=false skips validateOnly entirely and writes entries as it goes: the first
        // entry is really applied (and its $id lands in scratch), so the second one's real-apply
        // conflict check (schemaConflictMessage, same helper the precheck path uses) rejects it.
        // No batch-level atomicity — the first entry's write stands.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-pf-a",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-pf-dup-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    },
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-pf-b",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-pf-dup-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        assertEquals("APPLIED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
        assertEquals("FAILED", parsed.get("results").get(1).get("status").asText(), () -> "Body: " + response.body());
        assertTrue(parsed.get("results").get(1).get("error").asText().contains("apply-pf-dup-id"),
                () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-pf-a", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-pf-b", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaDuplicateIdAgainstExistingRejected() {
        String firstBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-existing",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-existing-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, firstBody, "authorization", "admin"), 200);

        String secondBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-conflict",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-existing-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;

        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, secondBody, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        assertEquals("FAILED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
        assertTrue(parsed.get("results").get(0).get("error").asText().contains("apply-existing-id"),
                () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-conflict", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaReapplySameIdStillSucceeds() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-reapply",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-reapply-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 200);

        String updatedBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-reapply",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-reapply-id",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Updated model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, updatedBody, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(0, parsed.get("failed").asInt(), () -> "Body: " + response.body());
    }

    @Test
    @SneakyThrows
    void testApplyCatalogSchemaIdChangeRejected() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-id-change",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-id-change-original",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 200);

        String changedBody = """
                {
                  "manifests": [
                    {
                      "kind": "CatalogSchema",
                      "name": "catalog_schemas/platform/apply-catalog-schema-id-change",
                      "spec": {
                        "$schema": "https://dial.epam.com/catalog_schemas/schema#",
                        "$id": "https://dial.epam.com/catalog-schemas/apply-id-change-different",
                        "dial:catalogEntityType": "model",
                        "dial:catalogDisplayName": "Model",
                        "type": "object"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, changedBody, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        assertEquals("FAILED", parsed.get("results").get(0).get("status").asText(), () -> "Body: " + response.body());
        assertTrue(parsed.get("results").get(0).get("error").asText().contains("cannot be changed"),
                () -> "Body: " + response.body());

        Response get = send(HttpMethod.GET, "/v1/catalog_schemas/platform/apply-catalog-schema-id-change", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("apply-id-change-original"),
                () -> "Expected original $id to be unaffected: " + get.body());
    }

    @Test
    @SneakyThrows
    void testApplyApplicationAndToolSet() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Application",
                      "name": "applications/platform/apply-app-1",
                      "spec": {
                        "endpoint": "http://example.com/v1/completions",
                        "display_name": "Apply App"
                      }
                    },
                    {
                      "kind": "ToolSet",
                      "name": "toolsets/platform/apply-toolset-1",
                      "spec": {
                        "transport": "http",
                        "endpoint": "http://localhost:9876",
                        "display_name": "Apply Toolset"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(2, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(0, parsed.get("failed").asInt());
        verify(send(HttpMethod.GET, "/v1/applications/platform/apply-app-1", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/toolsets/platform/apply-toolset-1", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    void testApplyRecordsCallerAsAuthor() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Application",
                      "name": "applications/public/apply-author-app",
                      "spec": {"endpoint": "http://example.com/v1/completions", "display_name": "Apply Author App"}
                    },
                    {
                      "kind": "ToolSet",
                      "name": "toolsets/public/apply-author-toolset",
                      "spec": {"transport": "http", "endpoint": "http://localhost:9876", "author": "team-x"}
                    },
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-author-model",
                      "spec": {"type": "chat", "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 200);

        // the business author: the caller's name when the manifest has none, the manifest's otherwise
        assertEquals("admin user", authorOf(send(HttpMethod.GET, "/v1/applications/public/apply-author-app", null, "",
                "authorization", "admin")));
        assertEquals("team-x", authorOf(send(HttpMethod.GET, "/v1/toolsets/public/apply-author-toolset", null, "",
                "authorization", "admin")));

        // the audit author of every applied entity: the caller
        assertEquals("admin user", authorOf(send(HttpMethod.GET, "/v1/metadata/models/platform/apply-author-model", null, "",
                "authorization", "admin")));
    }

    @Test
    void testApplyKeepsAuditAuthorOfStoredEntity() {
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.MODEL,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "apply-author-stored");
        dial.getProxy().getResourceService().putResource(descriptor, """
                {"type": "chat", "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"}
                """, EtagHeader.ANY, "first-admin", false);

        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-author-stored",
                      "spec": {"type": "chat", "endpoint": "http://localhost:7001/openai/deployments/other/chat/completions"}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 200);

        assertEquals("first-admin", authorOf(send(HttpMethod.GET, "/v1/metadata/models/platform/apply-author-stored", null, "",
                "authorization", "admin")));
    }

    @Test
    @SneakyThrows
    void testApplyToolSetWithoutSecretFailsWhenStoredSecretIsUnreadable() {
        String toolSetPath = "toolsets/platform/apply-toolset-unreadable";
        String manifest = """
                {
                  "manifests": [
                    {
                      "kind": "ToolSet",
                      "name": "%s",
                      "spec": {
                        "transport": "http",
                        "endpoint": "http://localhost:9876/mcp",
                        "display_name": "Apply Toolset",
                        "auth_settings": {
                          "authentication_type": "OAUTH",
                          "client_id": "my-client-id",
                          %s
                          "redirect_uri": "http://admin/callback",
                          "authorization_endpoint": "http://localhost:9876/authorize",
                          "token_endpoint": "http://localhost:9876/token"
                        }
                      }
                    }
                  ]
                }
                """;
        try (TestWebServer server = new TestWebServer(9876)) {
            server.map(HttpMethod.POST, "/mcp", 401, "");

            Response created = send(HttpMethod.POST, "/v1/admin/apply", null,
                    manifest.formatted(toolSetPath, "\"client_secret\": \"my-client-secret\","), "authorization", "admin");
            verify(created, 200);
            assertEquals(1, ProxyUtil.MAPPER.readTree(created.body()).get("applied").asInt(), created.body());

            corruptStoredToolSetSecrets(toolSetPath);
            String storedBefore = readStoredBlob(toolSetPath);

            Response response = send(HttpMethod.POST, "/v1/admin/apply", null,
                    manifest.formatted(toolSetPath, ""), "authorization", "admin");
            verify(response, 200);
            JsonNode result = ProxyUtil.MAPPER.readTree(response.body()).get("results").get(0);
            assertEquals("FAILED", result.get("status").asText(), response.body());
            assertTrue(result.get("error").asText().contains("can't be decrypted"), response.body());
            assertEquals(storedBefore, readStoredBlob(toolSetPath));
        }
    }

    @Test
    @SneakyThrows
    void testApplyRejectsOutOfContractEntityName() {
        // /v1/admin/apply must enforce the same entity-name contract as the single-entity PUT —
        // it must not be a back door that lets a name PUT would reject slip into blob storage.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/has space",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        assertEquals("FAILED", parsed.get("results").get(0).get("status").asText());
        verify(send(HttpMethod.GET, "/v1/models/platform/has%20space", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyAcceptsExtendedCharsInEntityName() {
        // Covers every character ENTITY_NAME_PATTERN allows beyond the base alphanumeric/./-/_ set,
        // in one name, so widening the pattern later just means adding a character here instead of
        // a new test method: '@' is common in real-world deployment ids; '[' / ']' show up in
        // legacy model ids carrying a context-window suffix (e.g. "claude-opus-4-8[1m]"); '(' / ')'
        // show up in vendor-qualified ids (e.g. "gpt-4(preview)").
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/org@apply-model(preview)[1m]",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/org@apply-model(preview)%5B1m%5D", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    void testApplyRejectsInvalidToolSetName() {
        // '.' passes ENTITY_NAME_PATTERN but fails the rebuild's isValidToolSetKey — apply must
        // reject it up front, same as the single-entity PUT (PlatformAppToolsetApiTest), instead of
        // writing a blob that serves until the next rebuild and then vanishes.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "ToolSet",
                      "name": "toolsets/platform/my.apply-toolset",
                      "spec": {
                        "transport": "http",
                        "endpoint": "http://localhost:9876",
                        "display_name": "Apply Toolset"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt());
        verify(send(HttpMethod.GET, "/v1/toolsets/platform/my.apply-toolset", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyApplicationRouteEncryptsUpstreamSecretAtRest() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Application",
                      "name": "applications/platform/apply-app-route-secret",
                      "spec": {
                        "endpoint": "http://example.com/v1/completions",
                        "display_name": "Apply App Route Secret",
                        "routes": {
                          "apply-route": {
                            "paths": ["/v1/apply-route"],
                            "methods": ["GET"],
                            "upstreams": [
                              {"endpoint": "http://localhost:9876", "key": "app-route-secret-1"}
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());

        // Raw blob must never carry the plaintext secret — only its ENC[...] envelope.
        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.APPLICATION,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "apply-app-route-secret");
        String rawBlob = resourceService.getResource(descriptor);
        assertNotNull(rawBlob, "Application blob must exist");
        assertTrue(rawBlob.contains("ENC["), () -> "Route upstream secret must be encrypted at rest: " + rawBlob);
        assertFalse(rawBlob.contains("app-route-secret-1"), () -> "Plaintext upstream key must not appear in blob: " + rawBlob);

        // The merged in-memory Config must hold the plaintext — this is what the live routing path reads.
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        Application application = store.get().getApplications().get("apply-app-route-secret");
        assertNotNull(application, "Applied application must be present in merged config");
        Route route = application.getRoutes().get("apply-route");
        assertNotNull(route, "Application route must be present");
        assertEquals("app-route-secret-1", route.getUpstreams().get(0).getKey());
    }

    @Test
    @SneakyThrows
    void batchKeyRotationRemovesOldSecret() {
        // FINDING #2: applying a key with a changed secret via /v1/admin/apply must revoke the
        // old auth bearer.
        String bodyOld = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-rotate-key",
                      "spec": {"key": "apply-secret-old", "project": "projA", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, bodyOld, "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-secret-old"), 200);

        String bodyNew = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-rotate-key",
                      "spec": {"key": "apply-secret-new", "project": "projA", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, bodyNew, "authorization", "admin"), 200);

        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-secret-old"), 401);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-secret-new"), 200);
    }

    @Test
    @SneakyThrows
    void applyKeyDuplicateSecretFailsSecondEntity() {
        // ApiKeyStore indexes keys by plaintext secret, so two key entities sharing one secret
        // would silently collapse their auth, roles and project attribution. The second entity
        // in the batch must fail and leave nothing behind.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-dup-key-a",
                      "spec": {"key": "apply-dup-secret", "project": "projA", "roles": ["admin"]}
                    },
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-dup-key-b",
                      "spec": {"key": "apply-dup-secret", "project": "projB", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());
        assertTrue(parsed.get("results").get(1).get("error").asText()
                        .contains("already used by a different key entity"), () -> "Body: " + response.body());
        assertFalse(response.body().contains("apply-dup-secret"),
                () -> "Response must not echo the secret: " + response.body());
        verify(send(HttpMethod.GET, "/v1/keys/platform/apply-dup-key-a", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/keys/platform/apply-dup-key-b", null, "",
                "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-dup-secret"), 200);
    }

    @Test
    @SneakyThrows
    void applyKeyRotateToExistingSecretFailsEntity() {
        String bodyA = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-rotate-dup-key-a",
                      "spec": {"key": "apply-rotate-dup-a", "project": "projA", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        String bodyB = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-rotate-dup-key-b",
                      "spec": {"key": "apply-rotate-dup-b", "project": "projB", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        String bodyRotate = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-rotate-dup-key-a",
                      "spec": {"key": "apply-rotate-dup-b", "project": "projA", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, bodyA, "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, bodyB, "authorization", "admin"), 200);

        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, bodyRotate, "authorization", "admin");
        verify(response, 422);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("failed").asInt(), () -> "Body: " + response.body());

        // Both original secrets still authenticate; the rotation was refused wholesale.
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-rotate-dup-a"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-rotate-dup-b"), 200);
    }

    @Test
    @SneakyThrows
    void applyKeyUpdateWithUnchangedSecretSucceeds() {
        // An update re-supplying the entity's own current secret is not a collision with itself —
        // the guard only polices new secrets.
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-unchanged-key",
                      "spec": {"key": "apply-unchanged-secret", "project": "projA", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        String bodyUpdated = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-unchanged-key",
                      "spec": {"key": "apply-unchanged-secret", "project": "projB", "roles": ["default"]}
                    }
                  ]
                }
                """;
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, bodyUpdated, "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "apply-unchanged-secret"), 200);
    }

    @Test
    @SneakyThrows
    void applyKeyWithFileKeySecretFails() {
        // The file→blob handoff for keys goes through the migration endpoint; a direct apply
        // claiming a file-sourced key's secret must fail.
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-file-secret-key",
                      "spec": {"key": "proxyKey1", "project": "someone-else", "roles": ["admin"]}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 422);
        assertFalse(response.body().contains("proxyKey1"),
                () -> "Response must not echo the secret: " + response.body());
        verify(send(HttpMethod.GET, "/v1/keys/platform/apply-file-secret-key", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyEmptyManifestsBatchOk() {
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, "{\"manifests\": []}",
                "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(0, parsed.get("applied").asInt());
        assertEquals(0, parsed.get("failed").asInt());
    }

    @Test
    @SneakyThrows
    void testApplyMalformedEnvelopeMissingManifests() {
        verify(send(HttpMethod.POST, "/v1/admin/apply", null, "{}", "authorization", "admin"), 400);
    }

    @Test
    @SneakyThrows
    void testApplySettingsSpecialCase() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Settings",
                      "name": "settings/platform/global",
                      "spec": {"globalInterceptors": ["interceptor1"], "retriableErrorCodes": [],
                               "spendingLimits": {"mode": "shadow"}}
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        // U.1 (2026-05-21): /v1/settings/platform/global is blob-only. After a successful apply
        // the blob exists and the GET surfaces the API-projected values; no source field.
        Response get = send(HttpMethod.GET, "/v1/settings/platform/global", null, "",
                "authorization", "admin");
        verify(get, 200);
        JsonNode settings = ProxyUtil.MAPPER.readTree(get.body());
        assertFalse(settings.has("source"),
                () -> "U.1: source field must not appear in any response: " + get.body());
        JsonNode globalInterceptors = settings.get("globalInterceptors");
        assertNotNull(globalInterceptors);
        assertEquals(1, globalInterceptors.size());
        assertEquals("interceptor1", globalInterceptors.get(0).asText());
        assertEquals("shadow", settings.get("spendingLimits").get("mode").asText());
    }

    @Test
    @SneakyThrows
    void testApplyKeyUpdatesApiKeyStore() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Key",
                      "name": "keys/platform/apply-key-1",
                      "spec": {
                        "key": "applySecret123",
                        "project": "EPM-RTC-APPLY",
                        "role": "default"
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", null, body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        // The new project key should now authenticate any plain proxy call.
        Response bucketResp = send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", "applySecret123");
        assertTrue(bucketResp.status() == 200,
                () -> "Expected 200 for new key, got " + bucketResp.status() + ": " + bucketResp.body());
    }

    @Test
    @SneakyThrows
    void testApplySoftValidationStillRejectsUnservedInterface() {
        // Previously this returned APPLIED_INVALID with the blob written — a model the rebuild
        // discards every time. Only cross-references stay soft-tolerable.
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-soft-unserved",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interfaces": {"openaiChatCompletions": {}}
                      }
                    }
                  ]
                }
                """;
        // Soft mode reports the failure in the result row with a 200 envelope; the hard-mode
        // twin testApplyRejectsModelWithUnservedInterface pins the 422 envelope.
        Response response = send(HttpMethod.POST, "/v1/admin/apply", "softValidation=true", body, "authorization", "admin");
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("FAILED", parsed.get("results").get(0).get("status").asText(),
                () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/models/platform/apply-soft-unserved", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    void testApplyAdmitsPluginOfUnknownTypeAsInvalid() {
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {"kind": "Plugin", "name": "plugins/platform/apply-soft-plugin", "spec": {"type": "missing"}}
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", "softValidation=true", body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals("APPLIED_INVALID", parsed.get("results").get(0).get("status").asText(), response::body);
    }

    @Test
    @SneakyThrows
    void testApplyAdmitsInvalidUnderSoftValidation() {
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-soft-invalid",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", "softValidation=true", body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(1, parsed.get("applied").asInt(), () -> "Body: " + response.body());
        assertEquals("APPLIED_INVALID", parsed.get("results").get(0).get("status").asText());

        // Wait for rebuild to surface the invalid record.
        JsonNode found = null;
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            Response get = send(HttpMethod.GET, "/v1/models/platform/apply-soft-invalid", null, "",
                    "authorization", "admin");
            if (get.status() == 200) {
                JsonNode node = ProxyUtil.MAPPER.readTree(get.body());
                if ("invalid".equals(node.path("status").asText())) {
                    found = node;
                    break;
                }
            }
            Thread.sleep(100);
        }
        assertNotNull(found, "Expected status=invalid after rebuild");
        JsonNode warnings = found.get("validationWarnings");
        assertNotNull(warnings);
        assertTrue(warnings.isArray() && warnings.size() >= 1);
    }

    @Test
    @SneakyThrows
    void testOneGoodOneDanglingWithParameter() {
        String body = """
                {
                  "precheck": false,
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-soft-good",
                      "spec": {"type": "chat", "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions"}
                    },
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-soft-dangling",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/apply", "softValidation=true", body, "authorization", "admin");
        verify(response, 200);
        JsonNode parsed = ProxyUtil.MAPPER.readTree(response.body());
        assertEquals(2, parsed.get("applied").asInt(), response::body);
        assertEquals(0, parsed.get("failed").asInt(), response::body);
        assertEquals("APPLIED", parsed.get("results").get(0).get("status").asText(), response::body);
        assertEquals("APPLIED_INVALID", parsed.get("results").get(1).get("status").asText(), response::body);
    }

    @Test
    @SneakyThrows
    void testValidateAdmitsWhatApplyRecords() {
        String body = """
                {
                  "manifests": [
                    {
                      "kind": "Model",
                      "name": "models/platform/apply-soft-parity",
                      "spec": {
                        "type": "chat",
                        "endpoint": "http://localhost:7001/openai/deployments/test/chat/completions",
                        "interceptors": ["does-not-exist"]
                      }
                    }
                  ]
                }
                """;
        Response validate = send(HttpMethod.POST, "/v1/admin/validate", "softValidation=true", body, "authorization", "admin");
        verify(validate, 200);
        assertEquals("VALID", ProxyUtil.MAPPER.readTree(validate.body()).get("results").get(0).get("status").asText(), validate::body);

        Response apply = send(HttpMethod.POST, "/v1/admin/apply", "softValidation=true", body, "authorization", "admin");
        verify(apply, 200);
        assertEquals("APPLIED_INVALID", ProxyUtil.MAPPER.readTree(apply.body()).get("results").get(0).get("status").asText(), apply::body);
    }
}
