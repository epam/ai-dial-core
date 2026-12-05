package com.epam.aidial.core.server;

import com.epam.aidial.core.server.config.JarEchoPluginProvider;
import com.epam.aidial.core.server.config.TestOriginPluginProvider;
import com.epam.aidial.core.server.plugin.ContextProbePluginProvider;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin loaded from a plugin directory serves a chat completion: its code, what it schedules on Vert.x and the
 * answers of its host calls run under its own loader, with the request's locals, and its answer reaches the client.
 */
class PluginContextApiTest extends ResourceBaseTest {

    // Written once and kept: the plugin class loader holds the jar open as long as the JVM runs
    private static final Path PLUGINS_DIR = pluginsDir();

    @Override
    protected JsonObject additionalSettingsOverrides() {
        return new JsonObject().put("plugins", new JsonObject().put("dir", PLUGINS_DIR.toString()));
    }

    @Test
    @SneakyThrows
    void testPluginCodeAndItsAsyncWorkRunUnderItsLoaderWithRequestLocals() {
        verify(adminPut("/v1/plugins/platform/origin", "{\"pluginId\": \"" + TestOriginPluginProvider.ID + "\"}"), 200);
        verify(adminPut("/v1/models/platform/probe-target", """
                {"type": "chat", "interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://origin"}}}
                """), 200);
        verify(adminPut("/v1/plugins/platform/probe", """
                {"pluginId": "%s", "settings": {"target": "probe-target"}}
                """.formatted(ContextProbePluginProvider.ID)), 200);
        verify(adminPut("/v1/models/platform/probe-model", """
                {"type": "chat", "interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://probe"}}}
                """), 200);

        Response response = send(HttpMethod.POST, "/openai/deployments/probe-model/chat/completions", null,
                "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}", "content-type", "application/json");

        assertEquals(200, response.status(), response.body());
        JsonNode seen = ProxyUtil.MAPPER.readTree(response.body());
        for (String loader : new String[] {"createLoader", "createTimerLoader", "handleLoader", "timerLoader", "blockingLoader",
                                           "callAnswerLoader", "callBodyLoader"}) {
            assertTrue(seen.path(loader).asBoolean(), loader + " in " + seen);
        }
        // create runs on the plugin's base context, which holds no request; handle and its async work hold its locals
        assertFalse(seen.path("createRequestLocal").asBoolean(), seen.toString());
        assertFalse(seen.path("createTimerRequestLocal").asBoolean(), seen.toString());
        assertTrue(seen.path("handleRequestLocal").asBoolean(), seen.toString());
        assertTrue(seen.path("timerRequestLocal").asBoolean(), seen.toString());
        assertTrue(seen.path("blockingRequestLocal").asBoolean(), seen.toString());
        // on Core's blocking threads: asyncTaskExecutor.useVirtualThreads is true by default
        assertTrue(seen.path("blockingVirtual").asBoolean(), seen.toString());
        assertTrue(seen.path("answerOnCallContext").asBoolean(), seen.toString());
        assertEquals(200, seen.path("callStatus").asInt(), seen.toString());
        // the plugin's code sees the request's trace, the one Core reports to the client
        String traceId = header(response.headers(), Proxy.HEADER_DIAL_TRACE_ID);
        if (traceId != null) {
            assertEquals(traceId, seen.path("handleTraceId").asText(), seen.toString());
        }
    }

    private Response adminPut(String path, String body) {
        return send(HttpMethod.PUT, path, null, body, "authorization", "admin");
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue)
                .findFirst().orElse(null);
    }

    private static Path pluginsDir() {
        try {
            Path dir = Files.createTempDirectory("dial-plugins");
            Path jar = dir.resolve("probe/context").resolve("context-probe.jar");
            Files.createDirectories(jar.getParent());
            JarEchoPluginProvider.writeJar(jar, ContextProbePluginProvider.class.getName());
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
