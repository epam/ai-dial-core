package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.Route;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.controller.ConfigFileMigrateController;
import com.epam.aidial.core.server.util.HashUtil;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ConfigFileMigrateApiTest extends ResourceBaseTest {

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateModelAndInterceptorAndTranslator() {
        String body = """
                {"types": ["models", "interceptors", "translators"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("models/platform/test-model-v1"),
                () -> "Body: " + response.body());
        assertTrue(idsWithStatus(results, "migrated").contains("interceptors/platform/interceptor1"),
                () -> "Body: " + response.body());
        assertTrue(idsWithStatus(results, "migrated").contains("translators/platform/translator1"),
                () -> "Body: " + response.body());

        JsonNode modelResult = findByResourceUrl(results, "models/platform/test-model-v1");
        assertEquals("Model", modelResult.get("kind").asText(), () -> "Body: " + response.body());
        assertEquals("test-model-v1", modelResult.get("key").asText(), () -> "Body: " + response.body());

        JsonNode interceptorResult = findByResourceUrl(results, "interceptors/platform/interceptor1");
        assertEquals("Interceptor", interceptorResult.get("kind").asText(), () -> "Body: " + response.body());
        assertEquals("interceptor1", interceptorResult.get("key").asText(), () -> "Body: " + response.body());

        verify(send(HttpMethod.GET, "/v1/models/platform/test-model-v1", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/interceptors/platform/interceptor1", null, "",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/translators/platform/translator1", null, "",
                "authorization", "admin"), 200);

        Response models = send(HttpMethod.GET, "/openai/models", null, "", "authorization", "admin");
        verify(models, 200);
        JsonNode data = ProxyUtil.MAPPER.readTree(models.body()).get("data");
        int occurrences = 0;
        for (JsonNode m : data) {
            if ("test-model-v1".equals(m.get("id").asText())) {
                occurrences++;
            }
        }
        assertEquals(1, occurrences, () -> "Expected exactly one 'test-model-v1' entry: " + models.body());
    }

    @Test
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateRecordsCallerAsAuditAuthor() {
        verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, """
                {"types": ["models"]}
                """, "authorization", "admin"), 200);

        assertEquals("admin user", authorOf(send(HttpMethod.GET, "/v1/metadata/models/platform/test-model-v1", null, "",
                "authorization", "admin")));
    }

    @Test
    @SneakyThrows
    void testMigratePlugins() {
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"plugins\"]}",
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("plugins/platform/file-plugin"),
                () -> "Body: " + response.body());
        assertEquals("Plugin", findByResourceUrl(results, "plugins/platform/file-plugin").get("kind").asText(),
                () -> "Body: " + response.body());

        Response get = send(HttpMethod.GET, "/v1/plugins/platform/file-plugin", null, "", "authorization", "admin");
        verify(get, 200);
        JsonNode plugin = ProxyUtil.MAPPER.readTree(get.body());
        assertEquals("test-echo", plugin.get("pluginId").asText());
        assertEquals("hi", plugin.get("settings").get("greeting").asText());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/routers.json")
    void testMigrateFileRouters() {
        String body = """
                {"types": ["routers"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        JsonNode r1 = findByResourceUrl(results, "routers/platform/r1");
        assertEquals("Router", r1.get("kind").asText(), () -> "Body: " + response.body());
        assertEquals("r1", r1.get("key").asText(), () -> "Body: " + response.body());
        assertEquals("migrated", r1.get("status").asText(), () -> "Body: " + response.body());
        Response migrated = send(HttpMethod.GET, "/v1/routers/platform/r1", null, "", "authorization", "admin");
        verify(migrated, 200);
        assertEquals("analysts", ProxyUtil.MAPPER.readTree(migrated.body()).get("userRoles").get(0).asText());

        Response again = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(again, 200);
        for (JsonNode result : ProxyUtil.MAPPER.readTree(again.body()).get("results")) {
            assertEquals("skipped", result.get("status").asText(), () -> "Body: " + again.body());
            assertEquals("already in blob", result.get("reason").asText(), () -> "Body: " + again.body());
        }
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/routers-typed.json")
    void testMigrateTypedFileRouter() {
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"routers\"]}",
                "authorization", "admin");
        verify(response, 200);
        JsonNode r3 = findByResourceUrl(ProxyUtil.MAPPER.readTree(response.body()).get("results"), "routers/platform/r3");
        assertEquals("migrated", r3.get("status").asText(), () -> "Body: " + response.body());
        Response migrated = send(HttpMethod.GET, "/v1/routers/platform/r3", null, "", "authorization", "admin");
        verify(migrated, 200);
        assertEquals("medium", ProxyUtil.MAPPER.readTree(migrated.body()).get("applicationProperties").get("tier").asText());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateModelPreservesUpstreamSecrets() {
        String body = """
                {"types": ["models"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("models/platform/chat-gpt-35-turbo"),
                () -> "Body: " + response.body());

        // Raw blob must never carry the plaintext secret — only its ENC[...] envelope.
        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.MODEL,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "chat-gpt-35-turbo");
        String rawBlob = resourceService.getResource(descriptor);
        assertNotNull(rawBlob, "Migrated model blob must exist");
        assertTrue(rawBlob.contains("ENC["), () -> "Upstream secrets must be encrypted at rest: " + rawBlob);
        for (String plaintext : new String[] {"modelKey1", "modelKey2", "modelKey3"}) {
            assertFalse(rawBlob.contains(plaintext), () -> "Plaintext upstream key must not appear in blob: " + rawBlob);
        }

        // The merged in-memory Config (fed by the partial-update decrypt-in-place, slice 4S.4)
        // must hold the plaintext — this is what the request-forwarding path actually reads.
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        Model model = store.get().getModels().get("chat-gpt-35-turbo");
        assertNotNull(model, "Migrated model must be present in merged config");
        assertEquals("modelKey1", model.getUpstreams().get(0).getKey());
        assertEquals("modelKey2", model.getUpstreams().get(1).getKey());
        assertEquals("modelKey3", model.getUpstreams().get(2).getKey());

        // GET must never leak the secret, encrypted or plaintext (WRITE_ONLY suppresses the field).
        Response get = send(HttpMethod.GET, "/v1/models/platform/chat-gpt-35-turbo", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertFalse(get.body().contains("modelKey1"), () -> "GET must never leak upstream secrets: " + get.body());
        assertFalse(get.body().contains("ENC["), () -> "GET must never leak ciphertext: " + get.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateRoutePreservesAndEncryptsUpstreamSecret() {
        String body = """
                {"types": ["routes"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("routes/platform/tasks"),
                () -> "Body: " + response.body());

        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.ROUTE,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "tasks");
        String rawBlob = resourceService.getResource(descriptor);
        assertNotNull(rawBlob, "Migrated route blob must exist");
        assertTrue(rawBlob.contains("ENC["), () -> "Upstream secret must be encrypted at rest: " + rawBlob);
        assertFalse(rawBlob.contains("123456789"), () -> "Plaintext upstream key must not appear in blob: " + rawBlob);

        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        String canonicalId = MergedConfigStore.canonicalId(ResourceTypes.ROUTE, ResourceDescriptor.PLATFORM_BUCKET, "tasks");
        Route route = store.get().getRoutes().get(canonicalId);
        assertNotNull(route, "Migrated route must be present in merged config");
        assertEquals("123456789", route.getUpstreams().get(0).getKey());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateApplicationPreservesAndEncryptsUpstreamSecret() {
        String body = """
                {"types": ["applications"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("applications/platform/app-route-secret"),
                () -> "Body: " + response.body());

        // Raw blob must never carry the plaintext secret — only its ENC[...] envelope.
        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = ResourceDescriptorFactory.fromDecoded(ResourceTypes.APPLICATION,
                ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION, "app-route-secret");
        String rawBlob = resourceService.getResource(descriptor);
        assertNotNull(rawBlob, "Migrated application blob must exist");
        assertTrue(rawBlob.contains("ENC["), () -> "Route upstream secret must be encrypted at rest: " + rawBlob);
        assertFalse(rawBlob.contains("app-route-secret-1"), () -> "Plaintext upstream key must not appear in blob: " + rawBlob);

        // The merged in-memory Config must hold the plaintext.
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        Application application = store.get().getApplications().get("app-route-secret");
        assertNotNull(application, "Migrated application must be present in merged config");
        Route route = application.getRoutes().get("index-search");
        assertNotNull(route, "Application route must be present");
        assertEquals("app-route-secret-1", route.getUpstreams().get(0).getKey());

        // GET must never leak the secret, encrypted or plaintext (WRITE_ONLY suppresses the field).
        Response get = send(HttpMethod.GET, "/v1/applications/platform/app-route-secret", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertFalse(get.body().contains("app-route-secret-1"), () -> "GET must never leak upstream secrets: " + get.body());
        assertFalse(get.body().contains("ENC["), () -> "GET must never leak ciphertext: " + get.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/bracket-paren-named-model.json")
    void testMigrateModelWithUriUnsafeNameReportsEncodedReachableResourceUrl() {
        // A model name only has to be legal configuration; brackets are legal there but illegal in a
        // URI path, so resourceUrl must percent-encode the name for the admin API path to be reachable.
        // Parens are legal in both configuration and a URI path segment (RFC 3986 sub-delims), so the
        // fixture's '(preview)' survives unescaped alongside the escaped '[1m]'.
        String body = """
                {"types": ["models"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals(1, results.size(), () -> "Body: " + response.body());

        JsonNode result = results.get(0);
        assertEquals("migrated", result.get("status").asText(), () -> "Body: " + response.body());
        assertEquals("anthropic.claude-opus-4-8(preview)[1m]", result.get("key").asText(), () -> "Body: " + response.body());
        String resourceUrl = "models/platform/anthropic.claude-opus-4-8(preview)%5B1m%5D";
        assertEquals(resourceUrl, result.get("resourceUrl").asText(), () -> "Body: " + response.body());

        verify(send(HttpMethod.GET, "/v1/" + resourceUrl, null, "", "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateIsIdempotent() {
        String body = """
                {"types": ["models"]}
                """;
        Response first = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(first, 200);
        JsonNode firstResults = ProxyUtil.MAPPER.readTree(first.body()).get("results");
        assertTrue(idsWithStatus(firstResults, "migrated").contains("models/platform/test-model-v1"),
                () -> "Body: " + first.body());

        Response second = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(second, 200);
        JsonNode secondResults = ProxyUtil.MAPPER.readTree(second.body()).get("results");
        for (JsonNode r : secondResults) {
            assertEquals("skipped", r.get("status").asText(), () -> "Body: " + second.body());
        }
        assertTrue(idsWithStatus(secondResults, "skipped").contains("models/platform/test-model-v1"),
                () -> "Body: " + second.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testDryRunWritesNothing() {
        String body = """
                {"types": ["roles"], "dryRun": true}
                """;
        Response dryRun = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(dryRun, 200);
        JsonNode dryRunResults = ProxyUtil.MAPPER.readTree(dryRun.body()).get("results");
        assertTrue(idsWithStatus(dryRunResults, "would_migrate").contains("roles/platform/default"),
                () -> "Body: " + dryRun.body());

        // Nothing was actually written.
        verify(send(HttpMethod.GET, "/v1/roles/platform/default", null, "",
                "authorization", "admin"), 404);

        String realBody = """
                {"types": ["roles"], "dryRun": false}
                """;
        Response real = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, realBody,
                "authorization", "admin");
        verify(real, 200);
        JsonNode realResults = ProxyUtil.MAPPER.readTree(real.body()).get("results");
        assertTrue(idsWithStatus(realResults, "migrated").contains("roles/platform/default"),
                () -> "Body: " + real.body());
        verify(send(HttpMethod.GET, "/v1/roles/platform/default", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/ignored-required.json")
    void testDryRunRejectsInvalidResourceDependencies() {
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null,
                "{\"types\":[\"applications\"],\"dryRun\":true}", "authorization", "admin");
        verify(response, 200);
        JsonNode result = findByResourceUrl(ProxyUtil.MAPPER.readTree(response.body()).get("results"), "applications/platform/empty-access-app");
        assertEquals("would_fail", result.get("status").asText(), response::body);
        assertTrue(result.get("reason").asText().startsWith("Invalid resource dependencies"), response::body);
        verify(send(HttpMethod.GET, "/v1/applications/platform/empty-access-app", null, "", "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/ignored-required.json")
    void testDryRunMigratesApplicationWithRequiredStar() {
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"applications\"], \"dryRun\": true}",
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");

        JsonNode starApp = findByResourceUrl(results, "applications/platform/star-app");
        assertEquals("would_migrate", starApp.get("status").asText(), () -> "Body: " + response.body());
        assertTrue(idsWithStatus(results, "would_migrate").contains("applications/platform/star-caller"), () -> "Body: " + response.body());
        verify(send(HttpMethod.GET, "/v1/applications/platform/star-app", null, "", "authorization", "admin"), 404);
        Response migrated = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"applications\"], \"dryRun\": false}",
                "authorization", "admin");
        verify(migrated, 200);
        assertEquals("migrated", findByResourceUrl(ProxyUtil.MAPPER.readTree(migrated.body()).get("results"),
                "applications/platform/star-app").get("status").asText(), migrated::body);
        Response stored = send(HttpMethod.GET, "/v1/applications/platform/star-app", null, "", "authorization", "admin");
        verify(stored, 200);
        ResourceDependencyTestSupport.assertNoRequired(new JsonObject(stored.body()));
        JsonNode application = ProxyUtil.MAPPER.readTree(stored.body());
        assertEquals(1, application.get("resource_dependencies").size());
        assertEquals("*", application.get("resource_dependencies").get(0).get("target").get("url").asText());
        assertEquals("READ", application.get("resource_dependencies").get(0).get("access").get(0).asText());
        String userBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "user").body()).getString("bucket");
        String file = "/v1/files/" + userBucket + "/after-migration.txt";
        verify(upload(HttpMethod.PUT, file, null, "file", "authorization", "user"), 200);
        AtomicReference<Response> read = new AtomicReference<>();
        try (TestWebServer origin = new TestWebServer(4848, request -> {
            String key = request.getHeader("Api-Key");
            assertNotNull(apiKeyStore.getPerRequestKeyDataOnMaster(key));
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty());
            read.set(send(HttpMethod.GET, file, null, "", "api-key", key));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/star-app/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "user", "Content-Type", "application/json"), 200);
        }
        verify(read.get(), 403);
        JsonObject error = new JsonObject(read.get().body()).getJsonObject("error");
        assertEquals("resource_consent_required", error.getString("code"));
        assertEquals(new io.vertx.core.json.JsonArray().add("star-app"), error.getJsonArray("applications"));
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateToolSetKeepsSecretEncrypted() {
        // The fixture's "oauth-toolset" carries auth_settings.client_secret in plaintext file config.
        // ToolSetService.putToolSet performs OAuth protected-resource-metadata discovery against the
        // toolset's own endpoint (localhost:9876), so a real listener is required here.
        String body = """
                {"types": ["toolsets"]}
                """;
        try (TestWebServer ignore = new TestWebServer(9876)) {
            Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                    "authorization", "admin");
            verify(response, 200);
            JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
            assertTrue(idsWithStatus(results, "migrated").contains("toolsets/platform/oauth-toolset"),
                    () -> "Body: " + response.body());

            Response get = send(HttpMethod.GET, "/v1/toolsets/platform/oauth-toolset", null, "",
                    "authorization", "admin");
            verify(get, 200);
            assertFalse(get.body().contains("test-client-secret"),
                    () -> "Plaintext client_secret must never appear on GET: " + get.body());
            assertFalse(get.body().contains("\"client_secret\""),
                    () -> "client_secret field must be absent from GET response: " + get.body());
        }
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateToolSetStripsStalePkceArtifacts() {
        // The fixture's "oauth-toolset-stray-pkce" carries auth_settings.code_verifier/code_challenge
        // left over from a previous live run. BaseAuthSettingsValidator forbids code_verifier
        // unconditionally, so migrating it as-is would fail with "Field 'CODE_VERIFIER' is forbidden
        // for OAUTH authentication." unless the controller strips both stray fields first.
        String body = """
                {"types": ["toolsets"]}
                """;
        try (TestWebServer ignore = new TestWebServer(9876)) {
            Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                    "authorization", "admin");
            verify(response, 200);
            JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
            assertTrue(idsWithStatus(results, "migrated").contains("toolsets/platform/oauth-toolset-stray-pkce"),
                    () -> "Body: " + response.body());

            Response get = send(HttpMethod.GET, "/v1/toolsets/platform/oauth-toolset-stray-pkce", null, "",
                    "authorization", "admin");
            verify(get, 200);
            assertFalse(get.body().contains("stale-code-verifier-from-a-previous-live-run"),
                    () -> "Stale code_verifier must not survive migration: " + get.body());
            assertFalse(get.body().contains("stale-code-challenge-from-a-previous-live-run"),
                    () -> "Stale code_challenge must not survive migration: " + get.body());
        }
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateSchemasUseLastPathSegmentAsBlobName() {
        // The 4 fixture schemas' $id values have distinct last path segments, so each migrates
        // verbatim under that segment as its blob name — no disambiguation needed.
        String body = """
                {"types": ["schemas"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");

        Set<String> migratedIds = idsWithStatus(results, "migrated");
        Set<String> expectedIds = Set.of(
                "schemas/platform/schema_endpoint",
                "schemas/platform/specific_application_type",
                "schemas/platform/specific_toolset_type",
                "schemas/platform/chained_application_type");
        assertEquals(expectedIds, migratedIds, () -> "Body: " + response.body());

        for (String migratedId : migratedIds) {
            String name = migratedId.substring("schemas/platform/".length());
            verify(send(HttpMethod.GET, "/v1/schemas/platform/" + name, null, "",
                    "authorization", "admin"), 200);
        }

        for (JsonNode r : results) {
            assertEquals("Schema", r.get("kind").asText(), () -> "Body: " + response.body());
            assertTrue(r.get("key").asText().startsWith("https://mydial.somewhere.com/custom_application_schemas/"),
                    () -> "Body: " + response.body());
        }
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateSchemasIdempotentReportsMatchedBlobName() {
        // The schema's own $id is never a blob path, so a repeat run must report the *matched
        // existing blob's* name, not the raw $id, once the schema is already migrated.
        String body = """
                {"types": ["schemas"]}
                """;
        verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body, "authorization", "admin"), 200);

        Response second = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(second, 200);
        JsonNode secondResults = ProxyUtil.MAPPER.readTree(second.body()).get("results");

        JsonNode skipped = findByKey(secondResults, "https://mydial.somewhere.com/custom_application_schemas/schema_endpoint");
        assertEquals("skipped", skipped.get("status").asText(), () -> "Body: " + second.body());
        assertEquals("Schema", skipped.get("kind").asText(), () -> "Body: " + second.body());
        assertEquals("schemas/platform/schema_endpoint", skipped.get("resourceUrl").asText(), () -> "Body: " + second.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate-bad-schema.json")
    void testMigrateSchemaWithUnresolvableBlobNameReportsKeyOnly() {
        // The $id's last path segment ("bad~schema~name") has characters that don't match
        // ConfigPostProcessor.ENTITY_NAME_PATTERN, so no blob name can ever be derived for it —
        // the result must fall back to the $id as key, with no resourceUrl (nothing was, or could be,
        // written). Tildes are valid, unescaped URI characters, so the $id itself still passes the
        // config file's own schema-meta-schema validation at startup.
        String body = """
                {"types": ["schemas"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals(1, results.size(), () -> "Body: " + response.body());

        JsonNode result = results.get(0);
        assertEquals("failed", result.get("status").asText(), () -> "Body: " + response.body());
        assertEquals("Schema", result.get("kind").asText(), () -> "Body: " + response.body());
        assertEquals("https://mydial.somewhere.com/custom_application_schemas/bad~schema~name",
                result.get("key").asText(), () -> "Body: " + response.body());
        assertFalse(result.has("resourceUrl"), () -> "Body: " + response.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate-key-id.json")
    void testMigratedKeyKeepsItsIdAndBinding() {
        verify(send(HttpMethod.PUT, "/v1/policies/platform/IMF/apps", null, """
                { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": ["subject"], "cost": { "month": 10 } }
                """, "authorization", "admin"), 200);

        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{\"types\": [\"keys\"]}",
                "authorization", "admin");

        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("keys/platform/imf-app"), () -> "Body: " + response.body());
        // in shadow a migrated key keeps the binding it had, none for an unbound one
        assertEquals(2, idsWithStatus(results, "migrated").size(), () -> "Body: " + response.body());
        JsonNode blob = ProxyUtil.MAPPER.readTree(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, "",
                "authorization", "admin").body());
        assertEquals("IMF/apps", blob.get("budget").get("policy").asText());
        verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", "imf-file-secret"), 200);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateSettings() {
        String body = """
                {"types": ["settings"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertTrue(idsWithStatus(results, "migrated").contains("settings/platform/global"),
                () -> "Body: " + response.body());

        Response get = send(HttpMethod.GET, "/v1/settings/platform/global", null, "",
                "authorization", "admin");
        verify(get, 200);
        JsonNode settings = ProxyUtil.MAPPER.readTree(get.body());
        assertTrue(settings.get("globalInterceptors").isArray());
        assertTrue(settings.get("retriableErrorCodes").isArray());
        assertEquals("UTC", settings.get("rateLimitSchedule").get("timezone").asText());
        assertEquals("shadow", settings.get("spendingLimits").get("mode").asText());
        assertEquals("PERSONAL", settings.get("spendingLimits").get("defaultCostObject").asText());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testTypesFilterOnlyMigratesRequestedTypes() {
        String body = """
                {"types": ["keys"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        assertEquals(5, results.size(), () -> "Body: " + response.body());
        for (JsonNode r : results) {
            assertTrue(r.get("resourceUrl").asText().startsWith("keys/platform/"),
                    () -> "Unexpected type migrated: " + response.body());
            assertEquals("migrated", r.get("status").asText(),
                    () -> "Key migration must actually succeed, not just target the right type: " + response.body());
            assertEquals("Key", r.get("kind").asText(), () -> "Body: " + response.body());
            // A key's file-side identity is its raw secret, which must never be echoed back.
            assertFalse(r.has("key"), () -> "Key result must never carry a key: " + response.body());
        }
        // Untouched type never migrated.
        verify(send(HttpMethod.GET, "/v1/models/platform/test-model-v1", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateKeysPopulatesSecretAndAuthenticates() {
        String body = """
                {"types": ["keys"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");

        Set<String> migratedIds = idsWithStatus(results, "migrated");
        Set<String> expectedIds = Set.of(
                expectedKeyId("proxyKey1", "EPM-RTC-GPT"),
                expectedKeyId("proxyKey2", "EPM-RTC-RAIL"),
                expectedKeyId("proxyKey3", "EPM-RTC-DIAL"),
                expectedKeyId("vstore_user_key", "test"),
                expectedKeyId("vstore_admin_key", "test"));
        assertEquals(expectedIds, migratedIds, () -> "Body: " + response.body());

        for (String secret : FIXTURE_KEY_SECRETS) {
            for (String keyId : migratedIds) {
                assertFalse(keyId.contains(secret), () -> "Migrated id leaks plaintext secret: " + keyId);
            }
        }

        String proxyKey1Id = expectedKeyId("proxyKey1", "EPM-RTC-GPT");
        String proxyKey1Name = proxyKey1Id.substring("keys/platform/".length());
        Response get = send(HttpMethod.GET, "/v1/keys/platform/" + proxyKey1Name, null, "",
                "authorization", "admin");
        verify(get, 200);
        JsonNode keyEntity = ProxyUtil.MAPPER.readTree(get.body());
        assertEquals("EPM-RTC-GPT", keyEntity.get("project").asText());
        assertEquals("default", keyEntity.get("role").asText());

        // The migrated blob's secret must round-trip through encryption and be usable for real auth.
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "proxyKey1"), 200);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateKeysSameProjectDifferentSecretsNoCollision() {
        // vstore_user_key and vstore_admin_key share project "test" but have distinct secrets —
        // exactly the fixture pairing that rules out project-only naming.
        String body = """
                {"types": ["keys"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");
        Set<String> migratedIds = idsWithStatus(results, "migrated");

        String userKeyId = expectedKeyId("vstore_user_key", "test");
        String adminKeyId = expectedKeyId("vstore_admin_key", "test");
        assertTrue(migratedIds.contains(userKeyId), () -> "Body: " + response.body());
        assertTrue(migratedIds.contains(adminKeyId), () -> "Body: " + response.body());
        assertNotEquals(userKeyId, adminKeyId);

        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "vstore_user_key"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "vstore_admin_key"), 200);
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateKeysIsIdempotent() {
        String body = """
                {"types": ["keys"]}
                """;
        Response first = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(first, 200);
        JsonNode firstResults = ProxyUtil.MAPPER.readTree(first.body()).get("results");
        assertEquals(5, idsWithStatus(firstResults, "migrated").size(), () -> "Body: " + first.body());

        Response second = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(second, 200);
        JsonNode secondResults = ProxyUtil.MAPPER.readTree(second.body()).get("results");
        assertEquals(5, secondResults.size(), () -> "Body: " + second.body());
        for (JsonNode r : secondResults) {
            assertEquals("skipped", r.get("status").asText(), () -> "Body: " + second.body());
            assertFalse(r.has("key"), () -> "Skipped key result must never carry a key: " + second.body());
        }
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testMigrateKeysNameCollisionFailsWithoutOverwriting() {
        // Simulate a truncated-hash collision by pre-creating a blob under proxyKey1's exact
        // derived name, backed by an unrelated secret — as if two different secrets had hashed
        // to the same truncated prefix. Migration must refuse to overwrite it.
        String collisionId = expectedKeyId("proxyKey1", "EPM-RTC-GPT");
        String collisionName = collisionId.substring("keys/platform/".length());
        String collidingBody = """
                {
                  "key": "unrelated-existing-secret",
                  "project": "someone-else",
                  "roles": ["admin"]
                }
                """;
        // a key written through the API needs a budget in shadow; the collision does not depend on the mode
        verify(send(HttpMethod.PUT, "/v1/settings/platform/global", null, "{\"spendingLimits\": {\"mode\": \"off\"}}",
                "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/keys/platform/" + collisionName, null,
                collidingBody, "authorization", "admin", "If-None-Match", "*"), 200);

        String body = """
                {"types": ["keys"]}
                """;
        Response response = send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin");
        verify(response, 200);
        JsonNode results = ProxyUtil.MAPPER.readTree(response.body()).get("results");

        JsonNode collisionResult = null;
        for (JsonNode r : results) {
            if (collisionId.equals(r.get("resourceUrl").asText())) {
                collisionResult = r;
            }
        }
        assertNotNull(collisionResult, () -> "Missing result for " + collisionId + ": " + response.body());
        assertEquals("failed", collisionResult.get("status").asText(), () -> "Body: " + response.body());
        assertFalse(collisionResult.has("key"), () -> "Failed key result must never carry a key: " + response.body());

        // The pre-existing occupant's secret must survive untouched.
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "unrelated-existing-secret"), 200);

        // The blob itself must still be the original occupant, not overwritten by proxyKey1's data.
        Response get = send(HttpMethod.GET, "/v1/keys/platform/" + collisionName, null, "",
                "authorization", "admin");
        verify(get, 200);
        JsonNode keyEntity = ProxyUtil.MAPPER.readTree(get.body());
        assertEquals("someone-else", keyEntity.get("project").asText(), () -> "Body: " + get.body());

        // The other 4 fixture keys are unaffected by the collision.
        Set<String> migratedIds = idsWithStatus(results, "migrated");
        assertTrue(migratedIds.contains(expectedKeyId("proxyKey2", "EPM-RTC-RAIL")), () -> "Body: " + response.body());
        assertTrue(migratedIds.contains(expectedKeyId("proxyKey3", "EPM-RTC-DIAL")), () -> "Body: " + response.body());
        assertTrue(migratedIds.contains(expectedKeyId("vstore_user_key", "test")), () -> "Body: " + response.body());
        assertTrue(migratedIds.contains(expectedKeyId("vstore_admin_key", "test")), () -> "Body: " + response.body());
    }

    @Test
    @SneakyThrows
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testUnsupportedTypeReturns400() {
        String body = """
                {"types": ["not-a-real-type"]}
                """;
        verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, body,
                "authorization", "admin"), 400);
    }

    @Test
    @DialConfigLocation("dial-config/config-file-migrate.json")
    void testNonAdminReturns403() {
        verify(send(HttpMethod.POST, "/v1/admin/config/file/migrate", null, "{}",
                "authorization", "user"), 403);
    }

    // Literal secret strings from the "keys" section of the test fixture (dial-config/config-file-migrate.json).
    private static final String[] FIXTURE_KEY_SECRETS = {
            "proxyKey1", "proxyKey2", "proxyKey3", "vstore_user_key", "vstore_admin_key"
    };

    private static String expectedKeyId(String secret, String project) {
        String hash = HashUtil.sha256Hex(secret).substring(0, ConfigFileMigrateController.KEY_HASH_LENGTH);
        return "keys/platform/" + project.toLowerCase(Locale.ROOT) + "-" + hash;
    }

    private static JsonNode findByResourceUrl(JsonNode results, String resourceUrl) {
        for (JsonNode r : results) {
            if (r.hasNonNull("resourceUrl") && resourceUrl.equals(r.get("resourceUrl").asText())) {
                return r;
            }
        }
        throw new AssertionError("No result with resourceUrl " + resourceUrl + " in " + results);
    }

    private static JsonNode findByKey(JsonNode results, String key) {
        for (JsonNode r : results) {
            if (r.hasNonNull("key") && key.equals(r.get("key").asText())) {
                return r;
            }
        }
        throw new AssertionError("No result with key " + key + " in " + results);
    }

    private static Set<String> idsWithStatus(JsonNode results, String status) {
        Set<String> ids = new HashSet<>();
        for (JsonNode r : results) {
            if (status.equals(r.get("status").asText())) {
                ids.add(r.get("resourceUrl").asText());
            }
        }
        return ids;
    }
}
