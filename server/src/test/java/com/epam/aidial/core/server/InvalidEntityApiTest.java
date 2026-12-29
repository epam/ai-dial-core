package com.epam.aidial.core.server;

import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.epam.aidial.core.server.util.ResourceDescriptorFactory.fromDecoded;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests for slice 2S.9: invalid-entity sibling store, listing/get
 * surface with {@code status} + {@code validationWarnings}, admin health
 * endpoint reporting {@code skipped[]}, and config-side slash-keyed-name
 * rejection. JSON parse failures on individual blob entities are always
 * per-entity skipped regardless of {@code onInvalidEntity} mode (design 02 §4.1).
 */
public class InvalidEntityApiTest extends ResourceBaseTest {

    // Long enough to pass the envelope length check, but no key decrypts it.
    private static final String UNDECRYPTABLE_SECRET = Base64.getEncoder()
            .encodeToString("bad-secret-ciphertext-that-no-key-decrypts-0123456789".getBytes(StandardCharsets.UTF_8));

    @Test
    void testValidBlobModelHasValidStatus() {
        // U.1 (2026-05-21): the source field is retired entirely. The URL itself discloses the source.
        String name = "valid-blob-model";
        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, """
                        {
                            "type": "chat",
                            "endpoint": "http://localhost:7001/openai/deployments/blob-model/chat/completions"
                        }
                        """);
        reload();

        Response resp = adminGet("/v1/models/platform/" + name);
        verify(resp, 200);
        assertTrue(resp.body().contains("\"status\":\"valid\""));
        assertFalse(resp.body().contains("\"source\""),
                () -> "U.1: source field must not appear in any response: " + resp.body());
    }

    @Test
    @SneakyThrows
    void testMalformedBlobSurfacesAsInvalidUnderGet() {
        // U.0 (2026-05-20): metadata listings are blob-only and don't project status/source/warnings.
        // The invalid-entity sibling store is still surfaced via the single-entity GET path —
        // see testMalformedBlobSurfacesUnderGetByName below for the canonical assertion. This test
        // keeps coverage of the legacy "listing→invalid" guard by collapsing it to a per-entity GET.
        String name = "broken-blob-model";
        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, "{ this is not json ");
        reload();

        Response resp = adminGet("/v1/models/platform/" + name);
        verify(resp, 200);
        JsonNode body = ProxyUtil.MAPPER.readTree(resp.body());
        assertEquals("invalid", body.get("status").asText());
        // U.1: source field retired.
        assertFalse(body.has("source"),
                () -> "U.1: source field must not appear in any response: " + resp.body());
        JsonNode warnings = body.get("validationWarnings");
        assertTrue(warnings.isArray() && !warnings.isEmpty(),
                () -> "Expected validationWarnings array: " + resp.body());
    }

    @Test
    @SneakyThrows
    void testMalformedBlobSurfacesUnderGetByName() {
        String name = "broken-get-model";
        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, "not json at all");
        reload();

        Response resp = adminGet("/v1/models/platform/" + name);
        verify(resp, 200);
        JsonNode body = ProxyUtil.MAPPER.readTree(resp.body());
        assertEquals("invalid", body.get("status").asText());
        assertEquals(name, body.get("name").asText());
    }

    @Test
    @SneakyThrows
    void testHealthEndpointDegradedWhenInvalidEntitiesExist() {
        String name = "broken-health-model";
        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, "garbage");
        String emptyRole = "empty-health-role";
        putBlob(ResourceTypes.ROLE, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                emptyRole, "");
        reload();

        Response health = send(HttpMethod.GET, "/v1/admin/health/config", null, "",
                "authorization", "admin");
        verify(health, 200);
        JsonNode body = ProxyUtil.MAPPER.readTree(health.body());
        assertEquals("degraded", body.get("status").asText());
        JsonNode skipped = body.get("skipped");
        assertTrue(skipped.isArray() && !skipped.isEmpty());
        Set<String> expected = new HashSet<>(Set.of("models/platform/" + name, "roles/platform/" + emptyRole));
        for (JsonNode entry : skipped) {
            if (expected.remove(entry.get("id").asText())) {
                assertTrue(entry.get("reason").asText().toLowerCase().contains("parse"),
                        () -> "Expected parse-related reason: " + entry);
            }
        }
        assertTrue(expected.isEmpty(), () -> "Expected skipped entries for blobs " + expected + ": " + body);

        Response get = adminGet("/v1/roles/platform/" + emptyRole);
        verify(get, 200);
        assertEquals("invalid", ProxyUtil.MAPPER.readTree(get.body()).get("status").asText());
    }

    @Test
    @SneakyThrows
    void testInvalidEntityClearsAfterFix() {
        String name = "self-healing-model";
        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, "broken");
        reload();
        Response broken = adminGet("/v1/models/platform/" + name);
        assertTrue(broken.body().contains("\"status\":\"invalid\""));

        putBlob(ResourceTypes.MODEL, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                name, """
                        {
                            "type": "chat",
                            "endpoint": "http://localhost:7001/openai/deployments/healed/chat/completions"
                        }
                        """);
        reload();

        Response healed = adminGet("/v1/models/platform/" + name);
        verify(healed, 200);
        JsonNode body = ProxyUtil.MAPPER.readTree(healed.body());
        assertEquals("valid", body.get("status").asText());
        Response health = send(HttpMethod.GET, "/v1/admin/health/config", null, "",
                "authorization", "admin");
        JsonNode healthBody = ProxyUtil.MAPPER.readTree(health.body());
        assertEquals("ok", healthBody.get("status").asText());
        assertEquals(0, healthBody.get("skipped").size());
    }

    @Test
    void testConfiguredModeIsAbortByDefault() {
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        assertEquals(MergedConfigStore.MODE_ABORT, store.getOnInvalidEntity());
    }

    @Test
    @DialConfigLocation("dial-config/slash-keyed-names.json")
    void testSlashKeyedFileEntriesAreDroppedAndNotInInvalidEntities() {
        MergedConfigStore store = (MergedConfigStore) dial.getProxy().getConfigStore();
        assertFalse(store.get().getModels().containsKey("bad/model"));
        assertTrue(store.get().getModels().containsKey("valid-model"));
        assertFalse(store.get().getInterceptors().containsKey("bad/interceptor"));
        assertFalse(store.get().getRoles().containsKey("bad/role"));
        // Slash-keyed file names are warn+drop — never recorded in the sibling store.
        assertTrue(store.getInvalidEntities().isEmpty(),
                () -> "Slash-keyed names must not surface in invalidEntities: "
                        + store.getInvalidEntities());
    }

    @Test
    @SneakyThrows
    void testInvalidToolSetOmitsAuthSettingsSecrets() {
        putBlob(ResourceTypes.TOOL_SET, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                "bad-secret-toolset", """
                        {
                          "endpoint": "http://localhost:9876/mcp",
                          "transport": "HTTP",
                          "display_name": "Bad Secret Toolset",
                          "auth_settings": {
                            "authentication_type": "OAUTH",
                            "client_id": "cid",
                            "client_secret": "%s",
                            "code_verifier": "%s"
                          }
                        }
                        """.formatted(UNDECRYPTABLE_SECRET, UNDECRYPTABLE_SECRET));
        reload();

        Response resp = adminGet("/v1/toolsets/platform/bad-secret-toolset");
        verify(resp, 200);
        assertEquals("cid", ProxyUtil.MAPPER.readTree(resp.body()).at("/auth_settings/client_id").asText());
        assertEquals("invalid", ProxyUtil.MAPPER.readTree(resp.body()).get("status").asText());
        assertSecretsOmitted(resp.body());
    }

    @Test
    @SneakyThrows
    void testInvalidApplicationOmitsExternalServiceSecrets() {
        putBlob(ResourceTypes.APPLICATION, ResourceDescriptor.PLATFORM_BUCKET, ResourceDescriptor.PLATFORM_LOCATION,
                "bad-secret-app", """
                        {
                          "endpoint": "http://application1/v1/completions",
                          "display_name": "Bad Secret App",
                          "external_services": {
                            "github": {
                              "display_name": "GitHub",
                              "auth_settings": {
                                "authentication_type": "OAUTH",
                                "client_id": "cid",
                                "client_secret": "%s",
                                "code_verifier": "%s"
                              }
                            }
                          }
                        }
                        """.formatted(UNDECRYPTABLE_SECRET, UNDECRYPTABLE_SECRET));
        reload();

        Response resp = adminGet("/v1/applications/platform/bad-secret-app");
        verify(resp, 200);
        assertEquals("GitHub", ProxyUtil.MAPPER.readTree(resp.body()).at("/external_services/github/display_name").asText());
        assertEquals("invalid", ProxyUtil.MAPPER.readTree(resp.body()).get("status").asText());
        assertSecretsOmitted(resp.body());
    }

    @SneakyThrows
    private static void assertSecretsOmitted(String body) {
        assertFalse(body.contains(UNDECRYPTABLE_SECRET), () -> "stored ciphertext returned: " + body);
        for (String key : List.of("client_secret", "code_verifier", "client_secret_hint")) {
            assertFalse(body.contains("\"" + key + "\""), () -> key + " returned: " + body);
        }
    }

    private void reload() {
        Response resp = operationRequest("/v1/ops/config/reload", null, "Authorization", "admin");
        assertEquals(200, resp.status());
    }

    private Response adminGet(String path) {
        return send(HttpMethod.GET, path, null, "", "authorization", "admin");
    }

    private void putBlob(ResourceTypes type, String bucket, String location, String name, String body) {
        ResourceService resourceService = dial.getProxy().getResourceService();
        ResourceDescriptor descriptor = fromDecoded(type, bucket, location, name);
        resourceService.putResource(descriptor, body, EtagHeader.ANY, null, false);
    }

}
