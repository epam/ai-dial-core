package com.epam.aidial.core.server;

import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP integration tests for slice 3S.2 (write API for {@code interceptors}, {@code roles},
 * {@code keys}, {@code routes}, {@code schemas}) amended by slice U.0 (2026-05-20) to the
 * unified PUT-upsert wire shape. POST is universally 405 with {@code Allow: GET, PUT, DELETE};
 * PUT honors {@code If-None-Match: *} (412 if exists) and {@code If-Match: <etag>} (412 on
 * mismatch). DELETE is unchanged. Exercises the keys-only blank-key + apiKeyStore fast-path and
 * the schemas-only raw-JSON pass-through under the new shape.
 */
public class ConfigEntityWriteApiTest extends ResourceBaseTest {

    private static final String INTERCEPTOR_BODY = """
            {
              "endpoint": "http://localhost:7001/forward"
            }
            """;

    private static final String INTERCEPTOR_BODY_UPDATED = """
            {
              "endpoint": "http://localhost:7001/forward-v2"
            }
            """;

    private static final String TRANSLATOR_BODY = """
            {
              "in": "anthropicMessages",
              "out": "openaiChatCompletions",
              "baseUrl": "http://localhost:7002/translate"
            }
            """;

    private static final String TRANSLATOR_BODY_UPDATED = """
            {
              "in": "anthropicMessages",
              "out": "openaiChatCompletions",
              "baseUrl": "http://localhost:7002/translate-v2"
            }
            """;

    private static final String TRANSLATOR_BODY_NO_IN = """
            {
              "out": "openaiChatCompletions",
              "baseUrl": "http://localhost:7002/translate"
            }
            """;

    private static final String ROLE_BODY = """
            {
              "limits": {}
            }
            """;

    private static final String ROLE_BODY_UPDATED = """
            {
              "limits": {"gpt-4": {"minute": "100", "day": "1000"}}
            }
            """;

    private static final String KEY_BODY_PROJECT_A = """
            {
              "key": "secret123",
              "project": "projA",
              "roles": ["admin"]
            }
            """;

    private static final String KEY_BODY_NO_KEY = """
            {
              "project": "projA",
              "roles": ["admin"]
            }
            """;

    private static final String KEY_BODY_PROJECT_B_NO_KEY = """
            {
              "project": "projB",
              "roles": ["admin"]
            }
            """;

    private static final String ROUTE_BODY = """
            {
              "paths": ["/foo"],
              "methods": ["GET"],
              "upstreams": [{"endpoint": "http://localhost:7001"}],
              "response": {"status": 200, "body": "ok"}
            }
            """;

    private static final String ROUTE_BODY_UPDATED = """
            {
              "paths": ["/foo"],
              "methods": ["GET"],
              "upstreams": [{"endpoint": "http://localhost:7001"}],
              "response": {"status": 201, "body": "created"}
            }
            """;

    private static final String ROUTE_BODY_BEARER = """
            {
              "paths": ["/foo"],
              "methods": ["GET"],
              "upstreams": [{"endpoint": "http://localhost:7001", "authType": "BEARER", "key": "route-key"}]
            }
            """;

    private static final String ROUTE_BODY_BEARER_NO_KEY = """
            {
              "paths": ["/foo"],
              "methods": ["GET"],
              "upstreams": [{"endpoint": "http://localhost:7001", "authType": "BEARER"}]
            }
            """;

    private static final String ROUTE_BODY_CUSTOM_HEADER_NO_KEY = """
            {
              "paths": ["/foo"],
              "methods": ["GET"],
              "upstreams": [{"endpoint": "http://localhost:7001", "authType": {"type": "CUSTOM_HEADER", "headerName": "X-Api-Token"}}]
            }
            """;

    private static final String SCHEMA_BODY = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "http://example.com/test-schema",
              "type": "object",
              "properties": {"name": {"type": "string"}}
            }
            """;

    private static final String SCHEMA_BODY_UPDATED = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "http://example.com/test-schema",
              "type": "object",
              "properties": {"name": {"type": "string"}, "age": {"type": "integer"}}
            }
            """;

    private static final String SCHEMA_BODY_DIFFERENT_ID = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "http://example.com/test-schema-different",
              "type": "object",
              "properties": {"name": {"type": "string"}}
            }
            """;

    // ---- interceptors ------------------------------------------------------

    @Test
    void testInterceptorPutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-create",
                null, INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-interceptor-create\""),
                () -> "Expected name in body: " + put.body());
    }

    @Test
    void testInterceptorPutIfNoneMatchStar412OnExisting() {
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-conflict", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-conflict", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testInterceptorPut200HappyPathUpdate() {
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-update", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-update", null,
                INTERCEPTOR_BODY_UPDATED, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));

        Response get = send(HttpMethod.GET, "/v1/interceptors/platform/test-interceptor-update", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("forward-v2"), () -> "Expected updated endpoint: " + get.body());
    }

    @Test
    void testInterceptorPutBareUpsertCreatesOnMissing() {
        // Bare PUT against missing — upsert creates (was 404 pre-U.0).
        Response put = send(HttpMethod.PUT, "/v1/interceptors/platform/no-such-interceptor", null,
                INTERCEPTOR_BODY, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testPutEmptyBodyReturns400() {
        // FINDING #5: an empty request body is rejected before coercion — no silent "{}" upsert.
        Response put = send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-empty", null,
                "", "authorization", "admin");
        verify(put, 400);
    }

    @Test
    void testPutEmptyBodyDoesNotOverwrite() {
        // FINDING #5: a rejected empty-body PUT must leave the existing entity untouched.
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-keep", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-keep", null,
                "", "authorization", "admin"), 400);
        Response get = send(HttpMethod.GET, "/v1/interceptors/platform/test-interceptor-keep", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("http://localhost:7001/forward"),
                () -> "Original endpoint must be unchanged: " + get.body());
    }

    @Test
    void testInterceptorDelete204HappyPath() {
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-delete", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/interceptors/platform/test-interceptor-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/interceptors/platform/test-interceptor-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testInterceptorDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/interceptors/platform/no-such-interceptor-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    // ---- translators ---------------------------------------------------------

    @Test
    void testTranslatorPutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/translators/platform/test-translator-create",
                null, TRANSLATOR_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-translator-create\""),
                () -> "Expected name in body: " + put.body());
    }

    @Test
    void testTranslatorPutIfNoneMatchStar412OnExisting() {
        verify(send(HttpMethod.PUT, "/v1/translators/platform/test-translator-conflict", null,
                TRANSLATOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/translators/platform/test-translator-conflict", null,
                TRANSLATOR_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testTranslatorPut200HappyPathUpdate() {
        verify(send(HttpMethod.PUT, "/v1/translators/platform/test-translator-update", null,
                TRANSLATOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/translators/platform/test-translator-update", null,
                TRANSLATOR_BODY_UPDATED, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));

        Response get = send(HttpMethod.GET, "/v1/translators/platform/test-translator-update", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("translate-v2"), () -> "Expected updated baseUrl: " + get.body());
    }

    @Test
    void testTranslatorPutBareUpsertCreatesOnMissing() {
        // Bare PUT against missing — upsert creates.
        Response put = send(HttpMethod.PUT, "/v1/translators/platform/no-such-translator", null,
                TRANSLATOR_BODY, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testToolSetAndApplicationPutWithoutAuthorStoreCallerName() {
        String toolSet = """
                {"endpoint": "http://localhost:9876", "transport": "HTTP", "allowedTools": [],
                 "auth_settings": {"authentication_type": "NONE"}}
                """;
        verify(send(HttpMethod.PUT, "/v1/toolsets/platform/author-toolset", null, toolSet, "authorization", "admin"), 200);
        assertEquals("admin user", authorOf(send(HttpMethod.GET, "/v1/toolsets/platform/author-toolset", null, "",
                "authorization", "admin")));

        verify(send(HttpMethod.PUT, "/v1/applications/platform/author-app", null, """
                {"endpoint": "http://localhost:7003/chat"}
                """, "authorization", "admin"), 200);
        assertEquals("admin user", authorOf(send(HttpMethod.GET, "/v1/applications/platform/author-app", null, "",
                "authorization", "admin")));

        // an author in the body is stored as sent
        verify(send(HttpMethod.PUT, "/v1/applications/platform/author-app", null, """
                {"endpoint": "http://localhost:7003/chat", "author": "team-x"}
                """, "authorization", "admin"), 200);
        assertEquals("team-x", authorOf(send(HttpMethod.GET, "/v1/applications/platform/author-app", null, "",
                "authorization", "admin")));
    }

    @Test
    void testApplicationPutWithDecisionModeRejected() {
        // decision mode is a router setting: no interface of any deployment kind takes it
        String body = """
                {
                  "endpoint": "http://localhost:7003/chat",
                  "interfaces": {"openaiChatCompletions": {"mode": "decision", "base_url": "http://r"}}
                }
                """;
        Response put = send(HttpMethod.PUT, "/v1/applications/platform/a", null, body, "authorization", "admin");
        verify(put, 400);

        verify(send(HttpMethod.GET, "/v1/applications/platform/a", null, "", "authorization", "admin"), 404);
    }

    @Test
    void testTranslatorPutWithoutInReturns422() {
        // Translator.getIn() is only optional when written inline under an interface — a registry
        // entry (the only shape this write surface produces) always needs it (see
        // ConfigPostProcessor.validateTranslator). Must be rejected before the blob write, not left
        // to surface later as a 500/silent-drop from MergedConfigStore.applyEntityWrite.
        Response put = send(HttpMethod.PUT, "/v1/translators/platform/test-translator-no-in", null,
                TRANSLATOR_BODY_NO_IN, "authorization", "admin", "If-None-Match", "*");
        verify(put, 422);

        Response get = send(HttpMethod.GET, "/v1/translators/platform/test-translator-no-in", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testTranslatorDelete204HappyPath() {
        verify(send(HttpMethod.PUT, "/v1/translators/platform/test-translator-delete", null,
                TRANSLATOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/translators/platform/test-translator-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/translators/platform/test-translator-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testTranslatorDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/translators/platform/no-such-translator-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    // ---- roles -------------------------------------------------------------

    @Test
    void testRolePutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/roles/platform/test-role-create",
                null, ROLE_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-role-create\""),
                () -> "Expected name in body: " + put.body());
    }

    @Test
    void testRolePutIfNoneMatchStar412OnExisting() {
        verify(send(HttpMethod.PUT, "/v1/roles/platform/test-role-conflict", null,
                ROLE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/roles/platform/test-role-conflict", null,
                ROLE_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testRolePut200HappyPathUpdate() {
        verify(send(HttpMethod.PUT, "/v1/roles/platform/test-role-update", null,
                ROLE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/roles/platform/test-role-update", null,
                ROLE_BODY_UPDATED, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
    }

    @Test
    void testRolePutBareUpsertCreatesOnMissing() {
        Response put = send(HttpMethod.PUT, "/v1/roles/platform/no-such-role-create", null,
                ROLE_BODY, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testRoleDelete204HappyPath() {
        verify(send(HttpMethod.PUT, "/v1/roles/platform/test-role-delete", null,
                ROLE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/roles/platform/test-role-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/roles/platform/test-role-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testRoleDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/roles/platform/no-such-role-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    // ---- keys --------------------------------------------------------------

    @Test
    void testKeyPutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-create",
                null, KEY_BODY_PROJECT_A, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-key-create\""),
                () -> "Expected name in body: " + put.body());
    }

    @Test
    void testKeyPutCreateApiKeyAuthenticatesAfterCreate() {
        // End-to-end check that the freshly-created key is registered under its plaintext secret
        // (not the encrypted blob form). A GET that requires Api-key auth must succeed under the
        // newly issued secret; if apiKeyStore is keyed by ciphertext, the request 401s.
        String body = """
                {
                  "key": "secret-auth-roundtrip",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-auth", null,
                body, "authorization", "admin", "If-None-Match", "*"), 200);

        Response bucket = send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-auth-roundtrip");
        verify(bucket, 200);
    }

    @Test
    void rotatingKeyViaPutRemovesOldSecretFromAuthStore() {
        // FINDING #2: rotating a key's secret via PUT must revoke the old auth bearer.
        String bodyOld = """
                {
                  "key": "secret-rotate-old",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        String bodyNew = """
                {
                  "key": "secret-rotate-new",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-rotate", null,
                bodyOld, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-rotate-old"), 200);

        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-rotate", null,
                bodyNew, "authorization", "admin"), 200);

        // Old secret revoked, new secret authenticates.
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-rotate-old"), 401);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-rotate-new"), 200);
    }

    @Test
    void testKeyPut400OnBlankKey() {
        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-blank",
                null, KEY_BODY_NO_KEY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 400);
        assertTrue(put.body().toLowerCase().contains("key"),
                () -> "Expected key-related error: " + put.body());
    }

    @Test
    void testKeyPutIfNoneMatchStar412OnExisting() {
        // Use unique secret per test to avoid leaking into the apiKeyStore from other tests.
        String body = """
                {
                  "key": "secret-conflict",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-conflict", null,
                body, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/keys/platform/test-key-conflict", null,
                body, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testKeyPut200HappyPathUpdate() {
        String body = """
                {
                  "key": "secret-put-update",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        String bodyUpdated = """
                {
                  "key": "secret-put-update",
                  "project": "projB",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-update", null,
                body, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-update", null,
                bodyUpdated, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
    }

    @Test
    void testKeyPut200PreserveKeyOnOmit() {
        String body = """
                {
                  "key": "secret-preserve",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-preserve", null,
                body, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-preserve"), 200);

        // PUT body omits "key": a 200 response proves preserve-on-omit pulled the encrypted secret
        // from the existing blob — otherwise the post-merge blank-key check would 400. The secret
        // value itself is not asserted because U.4 retired the plaintext-reveal path; the bearer
        // roundtrip below proves the preserved secret still authenticates under its plaintext
        // form (ApiKeyStore is indexed by plaintext, not by the preserved ciphertext).
        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-preserve", null,
                KEY_BODY_PROJECT_B_NO_KEY, "authorization", "admin");
        verify(put, 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-preserve"), 200);
    }

    @Test
    void testKeyPutThatWouldKeepAnUnreadableSecretIsRefused() {
        String keyBody = """
                {
                  "key": "%s",
                  "project": "projB",
                  "roles": ["admin"]
                }
                """;
        String path = "/v1/keys/platform/test-key-unreadable";
        verify(send(HttpMethod.PUT, path, null, keyBody.formatted("secret-unreadable-old"),
                "authorization", "admin", "If-None-Match", "*"), 200);
        corruptStoredEnvelope(ResourceDescriptorFactory.fromAnyUrl("keys/platform/test-key-unreadable", encryptionService), "", "key");
        String storedBefore = readStoredBlob("keys/platform/test-key-unreadable");

        Response refused = send(HttpMethod.PUT, path, null, KEY_BODY_PROJECT_B_NO_KEY, "authorization", "admin");
        verify(refused, 400);
        assertTrue(refused.body().contains("send a new value for: key"), refused::body);
        assertEquals(storedBefore, readStoredBlob("keys/platform/test-key-unreadable"));

        verify(send(HttpMethod.PUT, path, null, keyBody.formatted("secret-unreadable-new"), "authorization", "admin"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "Api-key", "secret-unreadable-new"), 200);
    }

    @Test
    void testRoutePutThatWouldKeepAnUnreadableUpstreamKeyIsRefused() {
        String path = "/v1/routes/platform/test-route-unreadable-key";
        verify(send(HttpMethod.PUT, path, null, ROUTE_BODY_BEARER, "authorization", "admin", "If-None-Match", "*"), 200);
        corruptStoredEnvelope(ResourceDescriptorFactory.fromAnyUrl("routes/platform/test-route-unreadable-key", encryptionService),
                "/upstreams/0", "key");
        String storedBefore = readStoredBlob("routes/platform/test-route-unreadable-key");

        Response refused = send(HttpMethod.PUT, path, null, ROUTE_BODY_BEARER_NO_KEY, "authorization", "admin");
        verify(refused, 400);
        assertTrue(refused.body().contains("upstreams[0].key"), refused::body);
        assertEquals(storedBefore, readStoredBlob("routes/platform/test-route-unreadable-key"));

        verify(send(HttpMethod.PUT, path, null, ROUTE_BODY_BEARER, "authorization", "admin"), 200);
    }

    @Test
    void testKeyPutCreate409OnDuplicateSecret() {
        String bodyA = """
                {
                  "key": "secret-dup-409",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        String bodyB = """
                {
                  "key": "secret-dup-409",
                  "project": "projB",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-dup-a", null,
                bodyA, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-dup-b", null,
                bodyB, "authorization", "admin", "If-None-Match", "*");
        verify(put, 409);
        assertFalse(put.body().contains("secret-dup-409"),
                () -> "Response must not echo the secret: " + put.body());
        verify(send(HttpMethod.GET, "/v1/keys/platform/test-key-dup-b", null, "",
                "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-dup-409"), 200);
    }

    @Test
    void testKeyPutRotateToExistingSecret409KeepsBoth() {
        String bodyA = """
                {
                  "key": "secret-rotate-dup-a",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        String bodyB = """
                {
                  "key": "secret-rotate-dup-b",
                  "project": "projB",
                  "roles": ["admin"]
                }
                """;
        String bodyRotate = """
                {
                  "key": "secret-rotate-dup-b",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-rotate-dup-a", null,
                bodyA, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-rotate-dup-b", null,
                bodyB, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-rotate-dup-a", null,
                bodyRotate, "authorization", "admin");
        verify(put, 409);

        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-rotate-dup-a"), 200);
        verify(send(HttpMethod.GET, "/v1/bucket", null, "",
                "Api-key", "secret-rotate-dup-b"), 200);
    }

    @Test
    void testKeyPutCreate409OnFileKeySecret() {
        // A file-sourced key occupies its raw secret in the folded config, so a blob key claiming
        // the same secret would collapse with it in ApiKeyStore's secret-indexed map. The
        // file→blob handoff goes through the migration endpoint, not a direct PUT.
        String body = """
                {
                  "key": "proxyKey1",
                  "project": "someone-else",
                  "roles": ["admin"]
                }
                """;
        Response put = send(HttpMethod.PUT, "/v1/keys/platform/test-key-file-secret", null,
                body, "authorization", "admin", "If-None-Match", "*");
        verify(put, 409);
        assertFalse(put.body().contains("proxyKey1"),
                () -> "Response must not echo the secret: " + put.body());
        verify(send(HttpMethod.GET, "/v1/keys/platform/test-key-file-secret", null, "",
                "authorization", "admin"), 404);
    }

    @Test
    void testKeyPutBareUpsertCreatesOnMissing() {
        // Bare PUT against missing — upsert creates (was 404 pre-U.0).
        String body = """
                {
                  "key": "secret-bare-upsert",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        Response put = send(HttpMethod.PUT, "/v1/keys/platform/no-such-key-create", null,
                body, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testKeyDelete204HappyPath() {
        String body = """
                {
                  "key": "secret-delete",
                  "project": "projA",
                  "roles": ["admin"]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/keys/platform/test-key-delete", null,
                body, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/keys/platform/test-key-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/keys/platform/test-key-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testKeyDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/keys/platform/no-such-key-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    // ---- routes ------------------------------------------------------------

    @Test
    void testRoutePutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/routes/platform/test-route-create",
                null, ROUTE_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-route-create\""),
                () -> "Expected name in body: " + put.body());
    }

    @Test
    void testRoutePutIfNoneMatchStar412OnExisting() {
        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-conflict", null,
                ROUTE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/routes/platform/test-route-conflict", null,
                ROUTE_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testRoutePut200HappyPathUpdate() {
        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-update", null,
                ROUTE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/routes/platform/test-route-update", null,
                ROUTE_BODY_UPDATED, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
    }

    @Test
    void testRoutePutBareUpsertCreatesOnMissing() {
        Response put = send(HttpMethod.PUT, "/v1/routes/platform/no-such-route-create", null,
                ROUTE_BODY, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testRoutePutUpstreamWithoutKeyRejected() {
        for (String body : new String[] {ROUTE_BODY_BEARER_NO_KEY, ROUTE_BODY_CUSTOM_HEADER_NO_KEY}) {
            Response put = send(HttpMethod.PUT, "/v1/routes/platform/test-route-no-key", null,
                    body, "authorization", "admin", "If-None-Match", "*");
            verify(put, 422);
            assertTrue(put.body().contains("upstreams[0].authType") && put.body().contains("requires a key"),
                    () -> "Expected the authType warning: " + put.body());

            Response get = send(HttpMethod.GET, "/v1/routes/platform/test-route-no-key", null, "",
                    "authorization", "admin");
            verify(get, 404);
        }

        // If-None-Match: * answers 412 when a blob exists, so a 200 shows the refused PUTs wrote nothing.
        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-no-key", null,
                ROUTE_BODY_BEARER, "authorization", "admin", "If-None-Match", "*"), 200);
    }

    @Test
    void testRoutePutOmittedUpstreamKeyKeptOnUpdate() {
        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-keep-key", null,
                ROUTE_BODY_BEARER, "authorization", "admin", "If-None-Match", "*"), 200);

        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-keep-key", null,
                ROUTE_BODY_BEARER_NO_KEY, "authorization", "admin"), 200);

        verify(send(HttpMethod.GET, "/v1/routes/platform/test-route-keep-key", null, "",
                "authorization", "admin"), 200);
    }

    @Test
    void testRouteDelete204HappyPath() {
        verify(send(HttpMethod.PUT, "/v1/routes/platform/test-route-delete", null,
                ROUTE_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/routes/platform/test-route-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/routes/platform/test-route-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testRouteDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/routes/platform/no-such-route-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    // ---- schemas -----------------------------------------------------------

    @Test
    void testSchemaPutCreate200HappyPath() {
        Response put = send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-create",
                null, SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));
        assertTrue(put.body().contains("\"name\":\"test-schema-create\""),
                () -> "Expected name in body: " + put.body());

        Response get = send(HttpMethod.GET, "/v1/schemas/platform/test-schema-create", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("json-schema.org"),
                () -> "Expected schema URL in projected body: " + get.body());
    }

    @Test
    void testSchemaPutIfNoneMatchStar412OnExisting() {
        verify(send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-conflict", null,
                SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*"), 200);
        Response again = send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-conflict", null,
                SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*");
        verify(again, 412);
    }

    @Test
    void testSchemaPut200HappyPathUpdate() {
        verify(send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-update", null,
                SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-update", null,
                SCHEMA_BODY_UPDATED, "authorization", "admin");
        verify(put, 200);
        assertNotNull(put.headers().get("etag"));

        Response get = send(HttpMethod.GET, "/v1/schemas/platform/test-schema-update", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("\"age\""), () -> "Expected updated schema property: " + get.body());
    }

    @Test
    void testSchemaPutIdChange409Conflict() {
        verify(send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-id-change", null,
                SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response put = send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-id-change", null,
                SCHEMA_BODY_DIFFERENT_ID, "authorization", "admin");
        verify(put, 409);
        assertTrue(put.body().contains("cannot be changed"),
                () -> "Expected $id-immutability message: " + put.body());

        Response get = send(HttpMethod.GET, "/v1/schemas/platform/test-schema-id-change", null, "",
                "authorization", "admin");
        verify(get, 200);
        assertTrue(get.body().contains("test-schema\""),
                () -> "Expected original $id to be unaffected: " + get.body());
    }

    @Test
    void testSchemaPutBareUpsertCreatesOnMissing() {
        Response put = send(HttpMethod.PUT, "/v1/schemas/platform/no-such-schema-create", null,
                SCHEMA_BODY, "authorization", "admin");
        verify(put, 200);
    }

    @Test
    void testSchemaDelete204HappyPath() {
        verify(send(HttpMethod.PUT, "/v1/schemas/platform/test-schema-delete", null,
                SCHEMA_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        Response del = send(HttpMethod.DELETE, "/v1/schemas/platform/test-schema-delete", null, "",
                "authorization", "admin");
        verify(del, 204);

        Response get = send(HttpMethod.GET, "/v1/schemas/platform/test-schema-delete", null, "",
                "authorization", "admin");
        verify(get, 404);
    }

    @Test
    void testSchemaDelete404OnMissing() {
        Response del = send(HttpMethod.DELETE, "/v1/schemas/platform/no-such-schema-del", null, "",
                "authorization", "admin");
        verify(del, 404);
    }

    @Test
    void testExistingTtlConditionValuesRemainAccepted() {
        String body = """
                {"type":"chat","endpoint":"http://localhost:4848/chat",
                 "pricing":{"unit":"token","cacheWrite":{"test":{"field":"ttl","operator":"==","value":"1hr"},
                 "ifTrue":{"test":{"field":"ttl","operator":"==","value":5},"ifTrue":"1","ifFalse":"2"},
                 "ifFalse":"3"}}}
                """;
        String path = "/v1/models/platform/ttl-condition-compat";
        verify(send(HttpMethod.PUT, path, null, body, "authorization", "admin"), 200);
        Response stored = send(HttpMethod.GET, path, null, "", "authorization", "admin");
        verify(stored, 200);
        assertTrue(stored.body().contains("1hr"), stored.body());
        assertTrue(stored.body().contains("\"value\":5"), stored.body());
    }

    // ---- cross-cutting -----------------------------------------------------

    @Test
    void testWriteMetadataListShowsImmediately() {
        verify(send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-immediate", null,
                INTERCEPTOR_BODY, "authorization", "admin", "If-None-Match", "*"), 200);

        // U.0: listings moved to the /v1/metadata/... sibling route and use ResourceFolderMetadata shape.
        Response list = send(HttpMethod.GET, "/v1/metadata/interceptors/platform/", null, "",
                "authorization", "admin");
        verify(list, 200);
        assertTrue(list.body().contains("test-interceptor-immediate"),
                () -> "Expected listing to include the new entity: " + list.body());
    }

    @Test
    void testPut403ForNonAdmin() {
        Response put = send(HttpMethod.PUT, "/v1/interceptors/platform/test-interceptor-noadmin", null,
                INTERCEPTOR_BODY, "authorization", "user", "If-None-Match", "*");
        verify(put, 403);
    }
}
