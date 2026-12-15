package com.epam.aidial.core.server;

import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.EtagHeader;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The canonical id of a project key (spec: config-store). The file key {@code imf-file-secret} declares
 * {@code keys/platform/imf-app}; {@code edu-file-secret} declares none.
 */
class KeyIdApiTest extends ResourceBaseTest {

    private static final String CONFIG = "dial-config/key-ids.json";

    @Test
    @DialConfigLocation(CONFIG)
    void testFileKeysWithAndWithoutIdAuthenticate() {
        verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", "imf-file-secret"), 200);
        verify(send(HttpMethod.GET, "/openai/models", null, null, "api-key", "edu-file-secret"), 200);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testPutOverFileKeyIdIsRefused() {
        Response response = send(HttpMethod.PUT, "/v1/keys/platform/imf-app", null, """
                {"key": "new-secret", "project": "IMF", "role": "apps"}
                """, "authorization", "admin");

        verify(response, 409);
        verify(send(HttpMethod.GET, "/v1/keys/platform/imf-app", null, null, "authorization", "admin"), 404);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBodyWithAnotherIdIsRefused() {
        Response response = send(HttpMethod.PUT, "/v1/keys/platform/edu-app", null, """
                {"key": "edu-secret", "id": "keys/platform/other", "project": "EDU", "role": "apps"}
                """, "authorization", "admin");

        verify(response, 400);
        verify(send(HttpMethod.GET, "/v1/keys/platform/edu-app", null, null, "authorization", "admin"), 404);
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBodyWithItsOwnIdIsAcceptedAndNotReadBack() {
        Response response = send(HttpMethod.PUT, "/v1/keys/platform/edu-app", null, """
                {"key": "edu-secret", "id": "keys/platform/edu-app", "project": "EDU", "role": "apps"}
                """, "authorization", "admin");
        verify(response, 200);

        Response read = send(HttpMethod.GET, "/v1/keys/platform/edu-app", null, null, "authorization", "admin");
        verify(read, 200);
        assertFalse(read.body().contains("\"id\""), read.body());
        assertEquals("keys/platform/edu-app", keyBySecret("edu-secret").getId());
    }

    @Test
    @DialConfigLocation(CONFIG)
    void testBlobKeyKeepsTheIdOverFileKey() {
        ResourceDescriptor blob = ResourceDescriptorFactory.fromDecoded(ResourceTypes.PROJECT_KEY, ResourceDescriptor.PLATFORM_BUCKET,
                ResourceDescriptor.PLATFORM_LOCATION, "imf-app");
        dial.getProxy().getResourceService().putResource(blob, """
                {"key": "blob-secret", "project": "IMF", "role": "apps"}
                """, EtagHeader.ANY, null, false);

        verify(send(HttpMethod.POST, "/v1/ops/config/reload", null, null, "authorization", "admin"), 200);

        assertEquals("keys/platform/imf-app", keyBySecret("blob-secret").getId());
        assertNull(keyBySecret("imf-file-secret").getId());
    }

    private Key keyBySecret(String secret) {
        return dial.getProxy().getConfigStore().get().getKeys().values().stream()
                .filter(key -> secret.equals(key.getKey()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No key with that secret"));
    }
}
