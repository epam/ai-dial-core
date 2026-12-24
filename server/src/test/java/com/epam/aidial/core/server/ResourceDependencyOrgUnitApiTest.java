package com.epam.aidial.core.server;

import com.epam.aidial.core.config.ResourceAccessType;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A dependency on a public folder that spans org units resolves only with the rights the initiator's roles give in every
 * unit under it, as the grant covers everything under the folder; an admin's rights add read.
 */
public class ResourceDependencyOrgUnitApiTest extends ResourceBaseTest {

    private static final String APP = "applications/public/dep-units-app";
    private static final String UNIT_FILE = "/v1/files/public/Acme/Risk/r.txt";

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("orgUnits", new JsonObject().put("enabled", true));
    }

    @BeforeEach
    void units() {
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"targetFolder": "public/Acme/", "resources": [], "rules": [{"source": "title", "function": "EQUAL", "targets": ["Manager"]}]}
                """, "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        assertEquals(200, send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode(), "authorization", "admin").status());
        assertEquals(200, send(HttpMethod.POST, "/v1/org-units/public", null, "{\"name\": \"Acme\"}", "authorization", "admin").status());
        assertEquals(200, send(HttpMethod.POST, "/v1/org-units/public/Acme", null, "{\"name\": \"Risk\"}", "authorization", "admin").status());
        assign("public/Acme", "editor", "ed");
        assertEquals(200, upload(HttpMethod.PUT, UNIT_FILE, null, "r", "authorization", "admin").status());

        verify(send(HttpMethod.PUT, "/v1/" + APP, null, """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Dependency Units App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + APP, null, reviewedResources(APP), "authorization", "admin"), 200);
    }

    @Test
    void testFolderSpanningAnUnreadableUnitIsNotGranted() {
        assertEquals(403, send(HttpMethod.GET, UNIT_FILE, null, null, "authorization", "azp:ed").status(), "no role in Risk");

        AtomicReference<Integer> unitFile = new AtomicReference<>();
        List<String> denied = captureAuditEvents(APP, () -> unitFile.set(readThroughTheApp("authorization", "azp:ed")));
        assertEquals(403, unitFile.get(), "the folder spans Risk, which the caller cannot read");
        assertOnly("event=resource_dependency_denial", denied);

        // with read in every unit the folder resolves
        assign("public/Acme/Risk", "viewer", "ed");
        assertOnly("event=resource_dependency_grant", captureAuditEvents(APP, () -> assertEquals(200, readThroughTheApp("authorization", "azp:ed"))));
    }

    @Test
    void testAdministratorReadsFolderSpanningUnits() {
        // admin rights read every unit the folder spans, with no role in any of them
        assertEquals(200, readThroughTheApp("authorization", "admin"));
    }

    @Test
    void testUnitEditorReachesUnitFolder() {
        String app = putApprovedApp("unit-write-app", "files/public/Acme/", "write", false);
        assign("public/Acme/Risk", "editor", "ed");
        // admin at Acme approves publications there with the user's own token; the key still may not
        assign("public/Acme", "admin", "ed");
        String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
        String source = "files/" + adminBucket + "/p.txt";
        assertEquals(200, upload(HttpMethod.PUT, "/v1/" + source, null, "p", "authorization", "admin").status());
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "p", "targetFolder": "public/Acme/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/Acme/p.txt"}]}
                """.formatted(source), "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        String publication = new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode();

        AtomicReference<Integer> approval = new AtomicReference<>();
        int upload = throughTheApp(app, "authorization", "azp:ed", key -> {
            approval.set(send(HttpMethod.POST, "/v1/ops/publication/approve", null, publication, "api-key", key).status());
            return upload(HttpMethod.PUT, "/v1/files/public/Acme/b.txt", null, "b", "api-key", key).status();
        });

        assertEquals(200, upload, "the editor's write in the unit reaches the app's key through the entry");
        assertEquals(403, approval.get(), "the entry never lets the key approve");
        assertEquals(200, send(HttpMethod.POST, "/v1/ops/publication/approve", null, publication, "authorization", "azp:ed").status(),
                "the user's own token approves");
    }

    @Test
    void testChainedHopWritesThroughTheInitiatorsUnitRole() {
        // at a chained hop the reach still counts the initiator's unit writes, which the calling key never has
        String app = putApprovedApp("unit-hop-write-app", "files/public/Acme/", "write", false);
        assign("public/Acme/Risk", "editor", "ed");
        int upload = throughTheChain(app,
                key -> upload(HttpMethod.PUT, "/v1/files/public/Acme/b.txt", null, "b", "api-key", key).status());

        assertEquals(200, upload);
    }

    @Test
    void testWriteOnFolderSpanningUnitTheUserOnlyReads() {
        // a write grant on public/Acme/ would reach Acme/Risk, where the editor of Acme only reads
        String app = putApprovedApp("unit-span-write-app", "files/public/Acme/", "write", true);
        assign("public/Acme/Risk", "viewer", "ed");

        int write = throughTheApp(app, "authorization", "azp:ed", key -> {
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty(), "the spanning WRITE is not granted");
            return upload(HttpMethod.PUT, "/v1/files/public/Acme/Risk/denied.txt", null, "denied", "api-key", key).status();
        });
        assertEquals(403, write, "the origin runs, but the denied WRITE stays unavailable");
    }

    @Test
    void testUnitApproverReadsReviewCopyThroughAnEntry() {
        String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
        String source = "files/" + adminBucket + "/review.txt";
        assertEquals(200, upload(HttpMethod.PUT, "/v1/" + source, null, "r", "authorization", "admin").status());
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "r", "targetFolder": "public/Acme/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/Acme/review.txt"}]}
                """.formatted(source), "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        String reviewUrl = new JsonObject(created.body()).getJsonArray("resources").getJsonObject(0).getString("reviewUrl");
        String app = putApprovedApp("review-copy-app", reviewUrl.substring(0, reviewUrl.lastIndexOf('/') + 1), "read", true);
        assign("public/Acme", "admin", "rv");

        int read = throughTheApp(app, "authorization", "azp:rv", key -> send(HttpMethod.GET, "/v1/" + reviewUrl, null, null, "api-key", key).status());
        int outsider = throughTheApp(app, "authorization", "azp:nobody", key -> {
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty());
            return send(HttpMethod.GET, "/v1/" + reviewUrl, null, null, "api-key", key).status();
        });

        assertEquals(200, read, "the approver's review copy reaches the app's key through the entry");
        assertEquals(403, outsider, "a user who reviews nothing runs without the entry and cannot read the review copy");
    }

    @Test
    void testUnitEditorWritesInsideProjectThroughAnEntry() {
        // a grant on a path inside a project holds for the key, and the editor's unit write reaches it through the entry
        String project = "projects/public/Acme/dep-project";
        assertEquals(200, upload(HttpMethod.PUT, "/v2/" + project, null, "seed", "authorization", "admin").status());
        String app = putApprovedApp("unit-project-app", project + "/files/refs/", "write", false);

        AtomicReference<Integer> outside = new AtomicReference<>();
        int inside = throughTheApp(app, "authorization", "azp:ed", key -> {
            outside.set(upload(HttpMethod.PUT, "/v1/" + project + "/files/docs/b.txt", null, "b", "api-key", key).status());
            return upload(HttpMethod.PUT, "/v1/" + project + "/files/refs/a.txt", null, "a", "api-key", key).status();
        });

        assertEquals(200, inside, "the key writes under the entry's folder in the project");
        assertEquals(403, outside.get(), "and nowhere else in it");
    }

    @Test
    void testUnitViewerReadsUnitFolder() {
        // Unit reads may succeed independently; inspect the explicit grant too.
        String app = putApprovedApp("unit-read-app", "files/public/Acme/", "read", true);
        assign("public/Acme", "viewer", "vi");
        assign("public/Acme/Risk", "viewer", "vi");
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/a.txt", null, "a", "authorization", "admin").status());

        int read = throughTheApp(app, "authorization", "azp:vi", key -> {
            assertEquals(Set.of(ResourceAccessType.READ),
                    apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().get("files/public/Acme/").permissions());
            return send(HttpMethod.GET, "/v1/files/public/Acme/a.txt", null, null, "api-key", key).status();
        });

        assertEquals(200, read, "the explicit entry is granted and the key reads the unit");
    }

    @Test
    void testChainedHopJudgesTheUnitsByTheInitiator() {
        AtomicReference<Integer> unitFile = new AtomicReference<>();
        List<String> denied = captureAuditEvents(APP, () -> unitFile.set(throughTheChain(APP, key -> {
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty());
            return send(HttpMethod.GET, UNIT_FILE, null, null, "api-key", key).status();
        })));
        assertEquals(403, unitFile.get());
        assertOnly("event=resource_dependency_denial", denied);

        // the hop reads with the initiator's unit roles, not the calling key's
        assign("public/Acme/Risk", "viewer", "ed");
        assertOnly("event=resource_dependency_grant", captureAuditEvents(APP, () -> assertEquals(200, throughTheChain(APP, key -> {
            assertEquals(Set.of(ResourceAccessType.READ),
                    apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().get("files/public/").permissions());
            return send(HttpMethod.GET, UNIT_FILE, null, null, "api-key", key).status();
        }))));
    }

    @Test
    void testUnitEditorEndpointChangeDropsApproval() {
        String app = "applications/public/Acme/edited-app";
        String body = """
                {
                  "endpoint": "%s",
                  "display_name": "Edited App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted("http://localhost:4850/chat/completions"),
                "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        // an administrator's endpoint change keeps the approval
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted("http://localhost:4851/chat/completions"),
                "authorization", "admin"), 200);
        assertConsented(app, true);

        // a non-admin changing the endpoint drops the approval
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted("http://editor.example/chat/completions"),
                "authorization", "azp:ed"), 200);
        assertConsented(app, false);
    }

    @ParameterizedTest
    @CsvSource({
            "interfaces.openaiChatCompletions.base_url, false",
            "interfaces.anthropicMessages.base_url, false",
            "responses_endpoint, false",
            "display_name, true",
            "description, true",
            "display_version, true",
            "intro, true"
    })
    void testUnitEditorKeepsApprovalOnlyWhenChangingDisplayFields(String field, boolean kept) {
        String app = "applications/public/Acme/routed-app-" + field.replace('.', '-').replace('_', '-');
        String declaring = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "responses_endpoint": "http://localhost:4850/responses",
                  "display_name": "Routed App",
                  "interfaces": {
                    "openaiChatCompletions": {"base_url": "http://localhost:4850"},
                    "anthropicMessages": {"base_url": "http://localhost:4850"}
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        String value = field.contains("base_url") || field.endsWith("endpoint") ? "http://editor.example" : "Edited";
        assertEditorRoundTripKeepsApproval(app, declaring, field, value, kept);
    }

    @Test
    void testUnitEditorAddingRequiredKeepsApproval() {
        String app = "applications/public/Acme/required-edit-app";
        String body = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Required Edit App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]%s}
                  ]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted(""), "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted(", \"required\": true"), "authorization", "azp:ed"), 200);

        assertConsented(app, true);
    }

    @Test
    void testUnitEditorDescriptionEditKeepsApprovalOfAppWithExternalServiceSecret() {
        String declaring = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Ext Svc App",
                  "external_services": {
                    "salesforce": {
                      "display_name": "Salesforce",
                      "auth_settings": {
                        "authentication_type": "OAUTH",
                        "client_id": "test-client-id",
                        "client_secret": "test-client-secret",
                        "authorization_endpoint": "http://localhost:9876/authorize",
                        "token_endpoint": "http://localhost:9876/token",
                        "redirect_uri": "http://localhost:3000/auth/signin"
                      }
                    }
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        assertEditorRoundTripKeepsApproval("applications/public/Acme/ext-svc-app", declaring, "description", "Edited", true);
    }

    @Test
    void testUnitEditorDescriptionEditKeepsApprovalOfAppWithExternalServicePkce() {
        String declaring = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Ext Svc Pkce App",
                  "external_services": {
                    "salesforce": {
                      "display_name": "Salesforce",
                      "auth_settings": {
                        "authentication_type": "OAUTH",
                        "client_id": "test-client-id",
                        "client_secret": "unit-value-1",
                        "authorization_endpoint": "http://localhost:9876/authorize",
                        "token_endpoint": "http://localhost:9876/token",
                        "token_endpoint_auth_method": "client_secret_post",
                        "resource": "http://localhost:9876/api",
                        "code_challenge_method": "S256"
                      }
                    }
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        assertEditorRoundTripKeepsApproval("applications/public/Acme/ext-svc-pkce-app", declaring, "description", "Edited", true);
    }

    @Test
    void testUnitEditorDescriptionEditKeepsApprovalOfAppWithRouteSecret() {
        String declaring = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Route Secret App",
                  "routes": {
                    "index-search": {
                      "paths": ["/v1/index(/[^/]+)*$"],
                      "rewritePath": true,
                      "methods": ["POST"],
                      "upstreams": [{"endpoint": "http://localhost:4848", "key": "route-secret-1"}]
                    }
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        assertEditorRoundTripKeepsApproval("applications/public/Acme/route-secret-app", declaring, "description", "Edited", true);
    }

    @Test
    void testUnitEditorDescriptionEditKeepsApprovalOfDeployedFunctionApp() throws InterruptedException {
        String app = "applications/public/Acme/function-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {
                  "display_name": "Function App",
                  "function": {
                    "runtime": "python3.11",
                    "source_folder": "files/public/Acme/function-app/",
                    "mapping": {"chat_completion": "/application"}
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(upload(HttpMethod.PUT, "/v1/files/public/Acme/function-app/app.py", null, "some python code", "authorization", "admin"), 200);
        String functionId = new JsonObject(send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "admin").body())
                .getJsonObject("function").getString("id");
        try (TestWebServer controller = new TestWebServer(17321)) {
            controller.map(HttpMethod.POST, "/v1/image/" + functionId, 200, "event: result\ndata: {}\n\n");
            controller.map(HttpMethod.POST, "/v1/deployment/" + functionId, 200,
                    "event: result\ndata: {\"url\":\"http://localhost:17321\"}\n\n");
            verify(send(HttpMethod.POST, "/v1/ops/application/deploy", null, new JsonObject().put("url", app).encode(),
                    "authorization", "admin"), 200);
            for (long deadline = System.currentTimeMillis() + 10_000;
                    !send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "admin").body().contains("\"DEPLOYED\""); ) {
                assertTrue(System.currentTimeMillis() < deadline, "the application was not deployed");
                Thread.sleep(32);
            }
        }
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        // the deployed state (endpoint, function id and status) comes back with the GET and must not count as a change
        Response read = send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "azp:ed");
        verify(read, 200);
        verify(send(HttpMethod.PUT, "/v1/" + app, null, new JsonObject(read.body()).put("description", "Edited").encode(),
                "authorization", "azp:ed"), 200);
        assertConsented(app, true);
    }

    @Test
    void testUnitEditorWriteOmittingExternalServicesKeepsApproval() {
        String app = "applications/public/Acme/omitted-services-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Omitted Services App",
                  "external_services": {
                    "billing": {"auth_settings": {"authentication_type": "API_KEY", "api_key_header": "X-API-Key"}}
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        // the stored services are kept when the section is left out
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4850/chat/completions", "display_name": "Omitted Services App", "description": "Edited"}
                """, "authorization", "azp:ed"), 200);
        assertConsented(app, true);
    }

    @ParameterizedTest
    @CsvSource({
            "PUT, azp:ed, false",
            "DELETE, azp:ed, false",
            "PUT, admin, true"
    })
    void testExternalServiceEndpointWriteKeepsApprovalOnlyForAdmin(String method, String caller, boolean kept) {
        String app = "applications/public/Acme/ext-mgmt-app-" + method.toLowerCase() + "-" + kept;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "External Service App",
                  "external_services": {
                    "billing": {"auth_settings": {"authentication_type": "API_KEY", "api_key_header": "X-API-Key"}}
                  },
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        String service = "/v1/" + app + "/external-services/billing";
        Response write = "PUT".equals(method)
                ? send(HttpMethod.PUT, service, null, """
                        {"auth_settings": {"authentication_type": "API_KEY", "api_key_header": "X-Other-Key"}}
                        """, "authorization", caller)
                : send(HttpMethod.DELETE, service, null, "", "authorization", caller);
        verify(write, 200);
        assertConsented(app, kept);
    }

    /** An admin creates and approves the app; the editor GETs it, changes one field and PUTs it back, as a UI does. */
    private void assertEditorRoundTripKeepsApproval(String app, String declaring, String field, String value, boolean kept) {
        verify(send(HttpMethod.PUT, "/v1/" + app, null, declaring, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        Response read = send(HttpMethod.GET, "/v1/" + app, null, "", "authorization", "azp:ed");
        verify(read, 200);
        JsonObject edited = new JsonObject(read.body());
        String[] path = field.split("\\.");
        JsonObject parent = edited;
        for (int i = 0; i < path.length - 1; i++) {
            parent = parent.getJsonObject(path[i]);
        }
        parent.put(path[path.length - 1], value);
        verify(send(HttpMethod.PUT, "/v1/" + app, null, edited.encode(), "authorization", "azp:ed"), 200);
        assertConsented(app, kept);
    }

    @Test
    void testUnitEditorOmittingTheListInheritsItAndKeepsApproval() {
        String app = "applications/public/Acme/delisted-app";
        String declaring = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Delisted App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "files/public/"}, "access": ["read"]}
                  ]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, declaring, "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        // editor omits resource_dependencies and keeps the endpoint: the stored list is inherited, approval survives
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {"endpoint": "http://localhost:4850/chat/completions", "display_name": "Delisted App"}
                """, "authorization", "azp:ed"), 200);
        assertConsented(app, true);
    }

    @Test
    void testUnitEditorChangingTheListDropsApproval() {
        String app = "applications/public/Acme/relisted-app";
        String body = """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "Relisted App",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "%s"}, "access": ["read"]}
                  ]
                }
                """;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted("files/public/"), "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        verify(send(HttpMethod.PUT, "/v1/" + app, null, body.formatted("prompts/public/"), "authorization", "azp:ed"), 200);

        assertConsented(app, false);
    }

    private void assertConsented(String app, boolean consented) {
        Response status = send(HttpMethod.GET, "/v1/admin-consent/" + app, null, "", "authorization", "admin");
        verify(status, 200);
        assertEquals(consented, new JsonObject(status.body()).getBoolean("consented"), () -> "Body: " + status.body());
    }

    /** Creates the application {@code applications/public/<name>} declaring one entry, approved by an admin. */
    private String putApprovedApp(String name, String target, String access, boolean required) {
        String app = "applications/public/" + name;
        verify(send(HttpMethod.PUT, "/v1/" + app, null, """
                {
                  "endpoint": "http://localhost:4850/chat/completions",
                  "display_name": "%s",
                  "resource_dependencies": [
                    {"kind": "dial.resourceLink", "link_id": "lnk", "target": {"url": "%s"}, "access": ["%s"], "required": %s}
                  ]
                }
                """.formatted(name, target, access, required), "authorization", "admin", "If-None-Match", "*"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);
        return app;
    }

    /** Calls the app with {@code header}; returns what its upstream got doing {@code withKey} with the key it received. */
    private int throughTheApp(String app, String header, String credential, ToIntFunction<String> withKey) {
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(4850)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                status.set(withKey.applyAsInt(request.getHeader("Api-Key")));
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            Response completion = send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", header, credential, "Content-Type", "application/json");
            assertEquals(200, completion.status(), completion.body());
        }
        return status.get();
    }

    /** Calls the app; returns what its upstream got reading the unit file with the key it received. */
    private Integer readThroughTheApp(String header, String credential) {
        return throughTheApp(APP, header, credential, key -> {
            Response read = send(HttpMethod.GET, UNIT_FILE, null, null, "api-key", key);
            if (read.status() == 200) {
                assertEquals("r", read.body());
                assertEquals(Set.of(ResourceAccessType.READ),
                        apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().get("files/public/").permissions());
            }
            return read.status();
        });
    }

    private int throughTheChain(String callee, ToIntFunction<String> withKey) {
        String caller = "applications/public/unit-orchestrator";
        verify(send(HttpMethod.PUT, "/v1/" + caller, null, new JsonObject()
                .put("endpoint", "http://localhost:4852/chat/completions").put("dependencies", List.of(callee)).encode(),
                "authorization", "admin"), 200);
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer origin = new TestWebServer(4852, request -> {
            String key = request.getHeader("Api-Key");
            assertTrue(apiKeyStore.getPerRequestKeyDataOnMaster(key).getPerRequestSharedResources().isEmpty(), "A has no resource grants");
            status.set(throughTheApp(callee, "api-key", key, withKey));
            return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                    "Content-Type", "application/json");
        })) {
            verify(send(HttpMethod.POST, "/openai/deployments/" + caller + "/chat/completions", null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "authorization", "azp:ed", "Content-Type", "application/json"), 200);
        }
        return status.get();
    }

    private static void assertOnly(String event, List<String> events) {
        assertEquals(1, events.size(), events::toString);
        assertTrue(events.get(0).startsWith(event) && events.get(0).contains("targets=files/public/"), events::toString);
    }

    private void assign(String unit, String roleName, String azp) {
        Response response = send(HttpMethod.POST, "/v1/org-units/" + unit + "/role-assignments", null,
                "{\"roleName\": \"%s\", \"subject\": {\"type\": \"claimsPredicate\", \"source\": \"azp\", \"function\": \"EQUAL\", \"targets\": [\"%s\"]}}"
                        .formatted(roleName, azp), "authorization", "admin");
        assertEquals(200, response.status(), response.body());
    }
}
