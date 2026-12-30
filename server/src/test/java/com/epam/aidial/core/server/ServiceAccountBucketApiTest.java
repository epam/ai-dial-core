package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ServiceAccount;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bucket class {@code ServiceAccounts/<sa-id>/} and the keys stored in it (service-accounts capability).
 */
public class ServiceAccountBucketApiTest extends ResourceBaseTest {

    private static final String COLLECTION = "/v1/service_accounts/platform";

    @SneakyThrows
    private String createAccount() {
        Response created = send(HttpMethod.POST, COLLECTION, null, "{\"displayName\": \"IMF\", \"roles\": [\"imf-api\"]}",
                "authorization", "admin");
        verify(created, 201);
        return ProxyUtil.MAPPER.readTree(created.body()).get("id").asText();
    }

    private Response uploadAs(String authorization, String id, String name) {
        return upload(HttpMethod.PUT, "/v1/files/" + id + "/" + name, null, "content", "authorization", authorization);
    }

    private Response readAs(String authorization, String id, String name) {
        return send(HttpMethod.GET, "/v1/files/" + id + "/" + name, null, "", "authorization", authorization);
    }

    @Test
    void testAdminWritesFile() {
        String id = createAccount();

        verify(uploadAs("admin", id, "report.txt"), 200);

        Response read = readAs("admin", id, "report.txt");
        verify(read, 200, "content");
        assertTrue(dial.getProxy().getStorage().exists("ServiceAccounts/" + id + "/files/report.txt"));
    }

    @Test
    void testAdminWritesBucketOfIdWithoutRecord() {
        String id = ServiceAccount.newId();

        verify(uploadAs("admin", id, "report.txt"), 200);

        verify(readAs("admin", id, "report.txt"), 200, "content");
    }

    @Test
    void testAdminWritesPrompt() {
        String id = createAccount();

        verify(send(HttpMethod.PUT, "/v1/prompts/" + id + "/p", null, PROMPT_BODY, "authorization", "admin"), 200);

        verify(send(HttpMethod.GET, "/v1/prompts/" + id + "/p", null, "", "authorization", "admin"), 200, PROMPT_BODY);
        verify(send(HttpMethod.GET, "/v1/metadata/prompts/" + id + "/", null, "", "authorization", "admin"), 200);
    }

    @Test
    void testDiscardOfServiceAccountLinkIsBadRequest() {
        String url = "files/sa-3f2c9e1a-0000-4000-8000-000000000001/a.txt";

        Response response = operationRequest("/v1/ops/resource/share/discard",
                "{\"resources\": [{\"url\": \"" + url + "\"}]}", "Api-key", "proxyKey2");

        verify(response, 400, "Url has invalid bucket: " + url);
    }

    @Test
    void testDisabledKeepsSpace() {
        String id = createAccount();
        verify(uploadAs("admin", id, "report.txt"), 200);

        verify(send(HttpMethod.PUT, COLLECTION + "/" + id, null, "{\"disabled\": true}", "authorization", "admin"), 200);

        verify(readAs("admin", id, "report.txt"), 200, "content");
        verify(uploadAs("admin", id, "second.txt"), 200);
    }

    @Test
    void testNonAdminRefused() {
        String id = createAccount();
        verify(uploadAs("admin", id, "report.txt"), 200);

        verify(readAs("user", id, "report.txt"), 403, "You don't have an access to: files/" + id + "/report.txt");
        verify(uploadAs("user", id, "other.txt"), 403, "You don't have an access to: files/" + id + "/other.txt");
        verify(readAs("admin", id, "other.txt"), 404);
    }

    @Test
    void testProjectKeyRefused() {
        String id = createAccount();

        verify(upload(HttpMethod.PUT, "/v1/files/" + id + "/a.txt", null, "content", "api-key", "proxyKey1"), 403);
    }

    @Test
    void testPerRequestKeyOfAdminRefused() {
        String id = createAccount();
        verify(uploadAs("admin", id, "report.txt"), 200);
        ApiKeyData appKey = createAppKey("admin", Map.of());
        apiKeyStore.assignPerRequestApiKey(appKey);

        verify(send(HttpMethod.GET, "/v1/files/" + id + "/report.txt", null, "", "api-key", appKey.getPerRequestKey()), 403);
    }

    @Test
    void testApplicationBucketUnchanged() {
        String applicationBucket = encryptionService.encrypt("Keys/app/");

        verify(send(HttpMethod.GET, "/v1/files/" + applicationBucket + "/a.txt", null, "", "authorization", "admin"), 403);
    }

    @Test
    @SneakyThrows
    void testAdminPermissionsAreReadWrite() {
        String id = createAccount();
        verify(uploadAs("admin", id, "report.txt"), 200);

        Response metadata = send(HttpMethod.GET, "/v1/metadata/files/" + id + "/report.txt", "permissions=true", "",
                "authorization", "admin");

        verify(metadata, 200);
        JsonNode permissions = ProxyUtil.MAPPER.readTree(metadata.body()).get("permissions");
        assertEquals("[\"READ\",\"WRITE\"]", permissions.toString());
    }

    @Test
    void testResemblingSegmentApi() {
        for (String segment : new String[] {"sa-3F2C9E1A-0000-4000-8000-000000000001", "sa-1234"}) {
            verify(uploadAs("admin", segment, "a.txt"), 404, "Route is not found");
        }
    }

    @Test
    void testResemblingSegmentInResourceReference() {
        Response copy = send(HttpMethod.POST, "/v1/ops/resource/move", null, """
                {"sourceUrl": "files/sa-1234/a.txt", "destinationUrl": "files/sa-1234/b.txt"}""", "authorization", "admin");

        verify(copy, 400, "Url has invalid bucket: files/sa-1234/a.txt");
    }

    @Test
    void testKeysAreNotBoundToServiceAccountBuckets() {
        String id = createAccount();

        verify(send(HttpMethod.PUT, "/v1/keys/" + id + "/imf-ci", null, "{\"key\": \"s3cret-vu\", \"project\": \"IMF\", \"role\": \"basic\"}",
                "authorization", "admin"), 404, "");

        // nothing was written under the name in the platform bucket either
        verify(send(HttpMethod.GET, "/v1/keys/platform/imf-ci", null, "", "authorization", "admin"), 404);
        verify(send(HttpMethod.GET, "/v1/keys/" + id + "/imf-ci", null, "", "authorization", "admin"), 404, "");
        verify(send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", "s3cret-vu"), 401);
    }
}
