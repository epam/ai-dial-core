package com.epam.aidial.core.server;

import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * #2442: an admin who can put a toolset into a unit's folder can also use it through an application, with no role in
 * that unit, as they can when calling it themselves.
 */
public class OrgUnitToolSetAdminApiTest extends ResourceBaseTest {

    private static final String APP = "applications/public/unit-toolset-app";
    private static final String INNER_APP = "applications/public/inner-app";
    private static final String TOOLSET_MCP = "/v1/toolset/toolsets/public/Acme/unit-tools/mcp";
    private static final String MCP_REQUEST = """
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "get_weather", "arguments": {}}}
            """;
    private static final String MCP_RESPONSE = """
            {"jsonrpc": "2.0", "id": 1, "result": {"content": [{"type": "text", "text": "sunny"}]}}
            """;

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("orgUnits", new JsonObject().put("enabled", true));
    }

    @BeforeEach
    void unitWithToolSet() {
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"targetFolder": "public/Acme/", "resources": [], "rules": []}
                """, "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        assertEquals(200, send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode(), "authorization", "admin").status());
        assertEquals(200, send(HttpMethod.POST, "/v1/org-units/public", null, "{\"name\": \"Acme\"}", "authorization", "admin").status());

        verify(send(HttpMethod.PUT, "/v1/toolsets/public/Acme/unit-tools", null, """
                {
                  "endpoint": "http://localhost:9876/mcp",
                  "transport": "HTTP",
                  "allowed_tools": ["get_weather"],
                  "auth_settings": {"authentication_type": "NONE"}
                }
                """, "authorization", "admin"), 200);
        verify(send(HttpMethod.PUT, "/v1/" + APP, null, """
                {"endpoint": "http://localhost:4850/chat/completions", "display_name": "Unit Toolset App"}
                """, "authorization", "admin", "If-None-Match", "*"), 200);
    }

    @Test
    void testAdminCallsUnitToolSetDirectly() {
        try (TestWebServer ignored = mcpServer()) {
            Response response = callToolSet("authorization", "admin");
            assertEquals(200, response.status(), response.body());
        }
    }

    @Test
    void testAdminCallsUnitToolSetThroughApplication() {
        assertEquals(200, callToolSetThroughTheApp("authorization", "admin"),
                "an admin uses the toolset through an app without a role in the unit");
    }

    @Test
    void testAdminListsUnitFolderThroughApplication() {
        verifyNotExact(listFolderThroughTheApp("authorization", "admin", "toolsets/public/Acme/"), 200, "\"url\":\"toolsets/public/Acme/unit-tools\"");
    }

    @Test
    void testAdminApplicationIsDeniedWritingUnitContent() {
        int write = throughTheApp("authorization", "admin", key -> send(HttpMethod.PUT, "/v1/toolsets/public/Acme/app-tools", null, """
                {"endpoint": "http://localhost:9876/mcp", "transport": "HTTP", "auth_settings": {"authentication_type": "NONE"}}
                """, "api-key", key).status());
        assertEquals(403, write, "the application acting for an admin only reads");

        AtomicReference<Integer> delete = new AtomicReference<>();
        int overwrite = throughTheApp("authorization", "admin", key -> {
            delete.set(send(HttpMethod.DELETE, "/v1/toolsets/public/Acme/unit-tools", null, null, "api-key", key).status());
            return send(HttpMethod.PUT, "/v1/toolsets/public/Acme/unit-tools", null, """
                    {"endpoint": "http://localhost:9876/other", "transport": "HTTP", "auth_settings": {"authentication_type": "NONE"}}
                    """, "api-key", key).status();
        });
        assertEquals(403, overwrite, "nor does it change an existing item");
        assertEquals(403, delete.get(), "nor delete one");
        verifyNotExact(send(HttpMethod.GET, "/v1/toolsets/public/Acme/unit-tools", null, null, "authorization", "admin"), 200, "localhost:9876/mcp");
    }

    @Test
    void testAdminApplicationListsNoUnits() {
        verifyNotExact(send(HttpMethod.GET, "/v1/org-units/public", null, null, "authorization", "admin"), 200, "Acme");
        Response[] listing = new Response[1];
        throughTheApp("authorization", "admin", key -> {
            listing[0] = send(HttpMethod.GET, "/v1/org-units/public", null, null, "api-key", key);
            return listing[0].status();
        });
        assertEquals(200, listing[0].status(), listing[0].body());
        assertFalse(listing[0].body().contains("Acme"), "the unit list shows an admin's app no units: " + listing[0].body());
    }

    @Test
    void testAdminApplicationReadsChildUnit() {
        Response created = send(HttpMethod.POST, "/v1/org-units/public/Acme", null, "{\"name\": \"Risk\"}", "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/Risk/r.txt", null, "r", "authorization", "admin").status());

        verifyNotExact(listFolderThroughTheApp("authorization", "admin", "files/public/Acme/"), 200, "\"url\":\"files/public/Acme/Risk/\"");
        int read = throughTheApp("authorization", "admin", key -> send(HttpMethod.GET, "/v1/files/public/Acme/Risk/r.txt", null, null, "api-key", key).status());
        assertEquals(200, read, "a child unit is read as any other");

        assign("public/Acme", "viewer", "vi");
        int viewer = throughTheApp("authorization", "azp:vi", key -> send(HttpMethod.GET, "/v1/files/public/Acme/Risk/r.txt", null, null, "api-key", key).status());
        assertEquals(403, viewer, "control: a role in the parent unit doesn't reach the child unit");
    }

    @Test
    void testApplicationCalledByAdminApplicationReadsUnit() {
        verify(send(HttpMethod.PUT, "/v1/" + INNER_APP, null, """
                {"endpoint": "http://localhost:4851/chat/completions", "display_name": "Inner App"}
                """, "authorization", "admin", "If-None-Match", "*"), 200);
        assertEquals(200, callToolSetThroughTwoApps("authorization", "admin"), "an application the admin's application calls reads the unit too (D1)");
        assertEquals(403, callToolSetThroughTwoApps("authorization", "azp:nobody"), "control: not for a user with no role");
    }

    @Test
    void testAdminApplicationAttachesUnitFolder() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/a.txt", null, "a", "authorization", "admin").status());
        assertEquals(200, attachThroughTheApp("authorization", "admin", "files/public/Acme/"), "a folder in the unit is handed on with the admin's read");
        assertEquals(403, attachThroughTheApp("authorization", "azp:nobody", "files/public/Acme/"));
    }

    @Test
    void testAdminApplicationListsUnitRules() {
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/a.txt", null, "a", "authorization", "admin").status());
        verifyNotExact(listFolderThroughTheApp("authorization", "admin", "files/public/"), 200, "\"url\":\"files/public/Acme/\"");
        Response outsider = listFolderThroughTheApp("authorization", "azp:nobody", "files/public/");
        assertEquals(200, outsider.status(), outsider.body());
        assertFalse(outsider.body().contains("files/public/Acme/"), "control: an outsider's app doesn't see the unit folder");

        int admin = throughTheApp("authorization", "admin", key -> listRules("public/Acme/", key));
        assign("public/Acme", "viewer", "vi");
        int viewer = throughTheApp("authorization", "azp:vi", key -> listRules("public/Acme/", key));
        assertEquals(200, viewer, "control: a viewer's app lists the unit's rules");
        assertEquals(200, admin, "an admin's app lists the unit's rules as a role reading every unit would let it");
    }

    @Test
    void testAdminApplicationKeepsReadRulesOutsideUnits() {
        assertEquals(200, attachThroughTheApp("authorization", "admin", "files/public/"), "nothing below public/ is hidden yet");

        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"targetFolder": "public/Secret/", "resources": [], "rules": [{"source": "roles", "function": "EQUAL", "targets": ["secret"]}]}
                """, "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        assertEquals(200, send(HttpMethod.POST, "/v1/ops/publication/approve", null,
                new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode(), "authorization", "admin").status());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Secret/s.txt", null, "s", "authorization", "admin").status());

        int read = throughTheApp("authorization", "admin", key -> send(HttpMethod.GET, "/v1/files/public/Secret/s.txt", null, null, "api-key", key).status());
        assertEquals(403, read, "the rules outside units still decide for an admin's app");
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/a.txt", null, "a", "authorization", "admin").status());
        Response listing = listFolderThroughTheApp("authorization", "admin", "files/public/");
        verifyNotExact(listing, 200, "\"url\":\"files/public/Acme/\"");
        assertFalse(listing.body().contains("files/public/Secret/"), "the rules still hide a folder under no unit: " + listing.body());
        assertEquals(403, attachThroughTheApp("authorization", "admin", "files/public/"), "public/ now holds a folder the rules hide");
    }

    @Test
    void testAdminApplicationNeitherApprovesNorManagesRoles() {
        String adminBucket = new JsonObject(send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", "admin").body()).getString("bucket");
        String source = "files/" + adminBucket + "/p.txt";
        assertEquals(200, upload(HttpMethod.PUT, "/v1/files/public/Acme/a.txt", null, "a", "authorization", "admin").status());
        assertEquals(200, upload(HttpMethod.PUT, "/v1/" + source, null, "p", "authorization", "admin").status());
        Response created = send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                {"name": "p", "targetFolder": "public/Acme/", "resources": [{"action": "ADD", "sourceUrl": "%s", "targetUrl": "files/public/Acme/p.txt"}]}
                """.formatted(source), "authorization", "admin");
        assertEquals(200, created.status(), created.body());
        String publication = new JsonObject().put("url", new JsonObject(created.body()).getString("url")).encode();

        AtomicReference<Integer> reject = new AtomicReference<>();
        AtomicReference<Integer> assignment = new AtomicReference<>();
        AtomicReference<Integer> create = new AtomicReference<>();
        int approve = throughTheApp("authorization", "admin", key -> {
            create.set(send(HttpMethod.POST, "/v1/ops/publication/create", null, """
                    {"name": "d", "targetFolder": "public/Acme/", "resources": [{"action": "DELETE", "targetUrl": "files/public/Acme/a.txt"}]}
                    """, "api-key", key).status());
            reject.set(send(HttpMethod.POST, "/v1/ops/publication/reject", null, publication, "api-key", key).status());
            assignment.set(send(HttpMethod.POST, "/v1/org-units/public/Acme/role-assignments", null,
                    "{\"roleName\": \"viewer\", \"subject\": {\"type\": \"claimsPredicate\", \"source\": \"azp\", \"function\": \"EQUAL\", \"targets\": [\"x\"]}}",
                    "api-key", key).status());
            return send(HttpMethod.POST, "/v1/ops/publication/approve", null, publication, "api-key", key).status();
        });

        assertEquals(403, approve);
        assertEquals(403, reject.get());
        assertEquals(403, assignment.get());
        assertEquals(200, create.get(), "an admin's app may ask for a change in the unit, which an approver decides");
    }

    @Test
    void testUnitViewerCallsUnitToolSetThroughApplication() {
        assign("public/Acme", "viewer", "vi");
        assertEquals(200, callToolSetThroughTheApp("authorization", "azp:vi"));
    }

    @Test
    void testOutsiderIsDeniedUnitToolSetThroughApplication() {
        assertEquals(403, callToolSetThroughTheApp("authorization", "azp:nobody"));
    }

    private Response callToolSet(String header, String credential) {
        return send(HttpMethod.POST, TOOLSET_MCP, null, MCP_REQUEST, "Content-Type", "application/json", header, credential);
    }

    private static TestWebServer mcpServer() {
        return new TestWebServer(9876, request -> TestWebServer.createResponse(200, MCP_RESPONSE, "Content-Type", "application/json"));
    }

    /** Calls the app; returns what its upstream got calling the toolset with the per-request key it received. */
    private int callToolSetThroughTheApp(String header, String credential) {
        try (TestWebServer ignored = mcpServer()) {
            return throughTheApp(header, credential, key -> callToolSet("api-key", key).status());
        }
    }

    private Response listFolderThroughTheApp(String header, String credential, String folder) {
        Response[] listing = new Response[1];
        throughTheApp(header, credential, key -> {
            listing[0] = send(HttpMethod.GET, "/v1/metadata/" + folder, null, null, "api-key", key);
            return listing[0].status();
        });
        return listing[0];
    }

    /** The admin's app calls the inner app with its key; the inner app's upstream calls the toolset with the key it got. */
    private int callToolSetThroughTwoApps(String header, String credential) {
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer ignored = mcpServer(); TestWebServer inner = new TestWebServer(4851)) {
            inner.map(HttpMethod.POST, "/chat/completions", request -> {
                status.set(callToolSet("api-key", request.getHeader("Api-Key")).status());
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-2\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            int outer = throughTheApp(header, credential, key -> send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(INNER_APP), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "api-key", key, "Content-Type", "application/json").status());
            assertEquals(200, outer, "the admin's app calls the inner app");
        }
        assertNotNull(status.get(), "the inner app's upstream made no call with the key");
        return status.get();
    }

    private int listRules(String folder, String key) {
        return send(HttpMethod.POST, "/v1/ops/publication/rule/list", null, new JsonObject().put("url", folder).encode(), "api-key", key).status();
    }

    /** Calls the app; its upstream calls the app again with its key, attaching {@code folder}. */
    private int attachThroughTheApp(String header, String credential, String folder) {
        return throughTheApp(header, credential, key -> send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(APP), null,
                new JsonObject().put("messages", new JsonArray().add(new JsonObject().put("role", "user").put("content", "nested")
                        .put("custom_content", new JsonObject().put("attachments", new JsonArray()
                                .add(new JsonObject().put("type", "text/plain").put("url", folder)))))).encode(),
                "api-key", key, "Content-Type", "application/json").status());
    }

    /** Calls the app; returns what its upstream got doing {@code withKey} with the per-request key it received. */
    private int throughTheApp(String header, String credential, ToIntFunction<String> withKey) {
        AtomicReference<Integer> status = new AtomicReference<>();
        try (TestWebServer app = new TestWebServer(4850)) {
            app.map(HttpMethod.POST, "/chat/completions", request -> {
                if (!request.getBody().readUtf8().contains("nested")) {
                    status.set(withKey.applyAsInt(request.getHeader("Api-Key")));
                }
                return TestWebServer.createResponse(200, "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}",
                        "Content-Type", "application/json");
            });
            Response completion = send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(APP), null,
                    "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", header, credential, "Content-Type", "application/json");
            assertEquals(200, completion.status(), completion.body());
        }
        assertNotNull(status.get(), "the app's upstream made no call with the key");
        return status.get();
    }

    private void assign(String unit, String roleName, String azp) {
        Response response = send(HttpMethod.POST, "/v1/org-units/" + unit + "/role-assignments", null,
                "{\"roleName\": \"%s\", \"subject\": {\"type\": \"claimsPredicate\", \"source\": \"azp\", \"function\": \"EQUAL\", \"targets\": [\"%s\"]}}"
                        .formatted(roleName, azp), "authorization", "admin");
        assertEquals(200, response.status(), response.body());
    }
}
