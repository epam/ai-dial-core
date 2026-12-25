package com.epam.aidial.core.server.config;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Router;
import com.epam.aidial.core.server.plugin.PluginRegistry;
import com.epam.aidial.core.server.security.ApiKeyStore;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.annotation.Nullable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
public class FileConfigStoreTest {

    @Mock
    private Vertx vertx;

    @Mock
    private ApiKeyStore apiKeyStore;

    @Test
    public void testLoad_ArrayMergeStrategy_Overwrite() {
        FileConfigStore fileConfigStore = new FileConfigStore(vertx, prepareSettings(true), apiKeyStore, PluginRegistry.EMPTY, List.of());
        Set<String> expectedUserRoles = Set.of("second_role1");

        Config config = fileConfigStore.get();

        Set<String> actualUserRoles = config.getModels().get("testModel").getUserRoles();
        assertEquals(expectedUserRoles, actualUserRoles);
    }

    @Test
    public void testLoad_ArrayMergeStrategy_Concat() {
        FileConfigStore fileConfigStore = new FileConfigStore(vertx, prepareSettings(false), apiKeyStore, PluginRegistry.EMPTY, List.of());
        Set<String> expectedUserRoles = Set.of("first_role1", "second_role1");

        Config config = fileConfigStore.get();

        Set<String> actualUserRoles = config.getModels().get("testModel").getUserRoles();
        assertEquals(expectedUserRoles, actualUserRoles);
    }

    @Test
    public void testLoad_DefaultArrayMergeStrategy_Concat() {
        FileConfigStore fileConfigStore = new FileConfigStore(vertx, prepareSettings(null), apiKeyStore, PluginRegistry.EMPTY, List.of());
        Set<String> expectedUserRoles = Set.of("first_role1", "second_role1");

        Config config = fileConfigStore.get();

        Set<String> actualUserRoles = config.getModels().get("testModel").getUserRoles();
        assertEquals(expectedUserRoles, actualUserRoles);
    }

    @Test
    public void testLoad_OnlyValidToolSets() {
        FileConfigStore fileConfigStore = new FileConfigStore(vertx, prepareSettings(null), apiKeyStore, PluginRegistry.EMPTY, List.of());
        Set<String> expectedToolSetNames = Set.of("toolset-1_2");

        Config config = fileConfigStore.get();

        Set<String> actualToolSetNames = config.getToolsets().keySet();
        assertEquals(1, actualToolSetNames.size());
        assertEquals(expectedToolSetNames, actualToolSetNames);
    }

    @ParameterizedTest
    @CsvSource({
            "canonical-key.config.json, keys/platform/my-key",
            "canonical-key-empty-bucket.config.json, keys//my-key",
            "canonical-key-trailing-slash.config.json, keys/platform/"
    })
    public void testLoad_RejectsCanonicalShapedFileKey(String fixture, String expectedKey) {
        JsonObject settings = new JsonObject();
        settings.put("files", new JsonArray(List.of(
                "com/epam/aidial/core/server/config/" + fixture)));
        settings.put("reload", 1000);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()));
        assertTrue(error.getMessage().contains(expectedKey), error.getMessage());
        assertTrue(error.getMessage().contains("canonical-ID shape"), error.getMessage());
    }

    @ParameterizedTest
    @CsvSource({
            "service-accounts.config.json, serviceAccounts",
            "service-accounts-snake.config.json, service_accounts"
    })
    public void testServiceAccountsInFileRefused(String fixture, String field) {
        JsonObject settings = new JsonObject();
        settings.put("files", new JsonArray(List.of("com/epam/aidial/core/server/config/" + fixture)));
        settings.put("reload", 1000);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()));

        assertTrue(error.getMessage().contains("'" + field + "'"), error.getMessage());
        assertTrue(error.getMessage().contains("/v1/service_accounts"), error.getMessage());
    }

    @Test
    public void testFileKeyWithServiceAccountIdRefused() {
        JsonObject settings = new JsonObject();
        settings.put("files", new JsonArray(List.of("com/epam/aidial/core/server/config/key-with-service-account-id.config.json")));
        settings.put("reload", 1000);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()));

        assertTrue(error.getMessage().contains("keys/sa-3f2c9e1a-0000-4000-8000-000000000001/imf-ci"), error.getMessage());
    }

    @Test
    public void testInitialOnReloadCallbacksFiredOnInitialLoad() {
        AtomicReference<Config> seen = new AtomicReference<>();
        Consumer<Config> callback = seen::set;

        FileConfigStore fileConfigStore = new FileConfigStore(
                vertx, prepareSettings(null), apiKeyStore, PluginRegistry.EMPTY, List.of(callback));

        Config loaded = fileConfigStore.get();
        assertNotNull(seen.get());
        assertSame(loaded, seen.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testBadOrgUnitRolesKeepThePreviousConfig(@TempDir Path dir) throws Exception {
        String roles = """
                {"orgUnitRoles": {"auditor": {"description": "x", "permissions": [{"actions": ["read"], "pathPattern": "%s"}]}}}
                """;
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, roles.formatted("files/**"));
        FileConfigStore store = new FileConfigStore(vertx,
                new JsonObject().put("files", new JsonArray().add(file.toString())).put("reload", 1000), apiKeyStore, PluginRegistry.EMPTY, List.of());
        ArgumentCaptor<Handler<Long>> periodic = ArgumentCaptor.forClass(Handler.class);
        verify(vertx).setPeriodic(eq(1000L), eq(1000L), periodic.capture());
        Config before = store.get();

        Files.writeString(file, roles.formatted("file/**"));
        assertThrows(IllegalArgumentException.class, store::reload);
        periodic.getValue().handle(1L);
        assertSame(before, store.get());

        Files.writeString(file, roles.formatted("prompts/**"));
        periodic.getValue().handle(2L);
        assertEquals("prompts/**", store.get().getOrgUnitRoles().get("auditor").getPermissions().get(0).getPathPattern());
    }

    @Test
    public void testLoad_RouterWithInterfaces() {
        JsonObject settings = new JsonObject()
                .put("files", new JsonArray().add("dial-config/routers.json"))
                .put("reload", 1000);

        Config config = new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()).get();

        Router router = assertInstanceOf(Router.class, config.selectDeployment("r1"));
        assertEquals("r1", router.getName());
        assertEquals(Set.of("analysts"), router.getUserRoles());
        assertEquals(Set.of("openaiChatCompletions", "openaiEmbeddings", "anthropicMessages"), router.getInterfaces().keySet());
    }

    @Test
    public void testLoad_RouterInDecisionMode() {
        JsonObject settings = new JsonObject()
                .put("files", new JsonArray().add("dial-config/router-decision.json"))
                .put("reload", 1000);

        Config config = new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()).get();

        Router r1 = config.getRouters().get("r1");
        assertEquals(Router.Mode.DECISION, r1.getMode());
        assertNull(r1.getDecision());
        assertNull(config.getRouters().get("r2").getMode());
        assertEquals(Boolean.TRUE, config.getRouters().get("r3").getDecision().getBody());
        assertEquals(200L, config.getRouters().get("r-slow").getDecision().getTimeoutMs());
    }

    @Test
    public void testLoad_RouterWithUpstreamsRejected(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, """
                {"routers": {"r1": {"baseUrl": "http://router", "upstreams": [{"endpoint": "http://x"}]}}}
                """);

        Exception error = assertThrows(Exception.class, () -> new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()));
        assertTrue(rootMessage(error).contains("upstreams"), rootMessage(error));
    }

    @Test
    public void testLoad_RouterNameTakenByModelRejected(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, """
                {"models": {"x": {"endpoint": "http://model/chat"}},
                 "routers": {"x": {"baseUrl": "http://router", "interfaces": {"openaiChatCompletions": {}}}}}
                """);

        Exception error = assertThrows(Exception.class, () -> new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()));
        assertTrue(rootMessage(error).contains("duplicate is found x"), rootMessage(error));
    }

    @Test
    public void testLoad_EmptyFileRejected(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("aidial.config.json"), "");

        assertThrows(Exception.class, () -> new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()));
    }

    @Test
    public void testLoad_SectionRepeatedInOneFileMerges(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("aidial.config.json"), "{\"roles\": {\"r1\": {}}, \"roles\": {\"r2\": {}}}");

        Config config = new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()).get();

        assertTrue(config.getRoles().keySet().containsAll(Set.of("r1", "r2")), config.getRoles().keySet().toString());
    }

    @Test
    public void testOverlayPluginIdReplacesBaseType(@TempDir Path dir) throws Exception {
        Path base = Files.writeString(dir.resolve("base.json"),
                "{\"plugins\": {\"p1\": {\"type\": \"test-echo\", \"settings\": {\"greeting\": \"hi\"}}}}");
        Path overlay = Files.writeString(dir.resolve("overlay.json"), "{\"plugins\": {\"p1\": {\"pluginId\": \"test-origin\"}}}");
        JsonObject settings = new JsonObject().put("files", new JsonArray().add(base.toString()).add(overlay.toString())).put("reload", 1000);

        Config config = new FileConfigStore(vertx, settings, apiKeyStore, PluginRegistry.EMPTY, List.of()).get();

        assertEquals("test-origin", config.getPlugins().get("p1").getPluginId());
        assertEquals("hi", config.getPlugins().get("p1").getSettings().path("greeting").asText());
    }

    @Test
    public void testLoad_FileKeyWithIdLoads(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, """
                {"keys": {"proxyKey1": {"id": "keys/platform/imf-app", "project": "IMF", "role": "basic"},
                          "proxyKey2": {"project": "EDU", "role": "basic"}}}
                """);

        Config config = new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()).get();

        assertEquals("keys/platform/imf-app", config.getKeys().get("proxyKey1").getId());
        assertNull(config.getKeys().get("proxyKey2").getId());
    }

    @ParameterizedTest
    @CsvSource({"imf-app", "keys/platform/a/b", "keys/public/imf-app", "keys/platform/a%20b"})
    public void testLoad_MalformedKeyIdRejected(String id, @TempDir Path dir) throws Exception {
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, """
                {"keys": {"proxyKey1": {"id": "%s", "project": "IMF", "role": "basic"}}}
                """.formatted(id));

        Exception error = assertThrows(Exception.class, () -> new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()));
        assertTrue(rootMessage(error).contains(id), rootMessage(error));
    }

    @Test
    public void testLoad_TwoFileKeysWithOneIdRejected(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("aidial.config.json");
        Files.writeString(file, """
                {"keys": {"k1": {"id": "keys/platform/imf-app", "project": "IMF", "role": "basic"},
                          "k2": {"id": "keys/platform/imf-app", "project": "IMF", "role": "basic"}}}
                """);

        Exception error = assertThrows(Exception.class, () -> new FileConfigStore(vertx, fileSettings(file), apiKeyStore, PluginRegistry.EMPTY, List.of()));
        assertTrue(rootMessage(error).contains("keys/platform/imf-app"), rootMessage(error));
        assertTrue(!rootMessage(error).contains("k1") && !rootMessage(error).contains("k2"), "the secret must not be named");
    }

    private static JsonObject fileSettings(Path file) {
        return new JsonObject().put("files", new JsonArray().add(file.toString())).put("reload", 1000);
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return String.valueOf(cause.getMessage());
    }

    private static JsonObject prepareSettings(@Nullable Boolean overwriteArrays) {
        JsonObject settings = new JsonObject();

        settings.put("files", new JsonArray(
                List.of(
                        "com/epam/aidial/core/server/config/first.config.json",
                        "com/epam/aidial/core/server/config/second.config.json"
                ))
        );
        settings.put("reload", 1000);

        if (overwriteArrays != null) {
            settings.put("jsonMergeStrategy", new JsonObject().put("overwriteArrays", overwriteArrays));
        }

        return settings;
    }
}
