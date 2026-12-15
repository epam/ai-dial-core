package com.epam.aidial.core.server.mcp;

import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpClientUtilsTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String SUPPORTED_2025_03_26 = "{\"supported\":[\"2025-03-26\"],\"requested\":\"2025-11-25\"}";
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*(\"[^\"]*\"|\\d+)");

    private MockWebServer server;
    private McpHttpClientBuilder httpClientBuilder;
    private final List<String> initializeHeaders = new CopyOnWriteArrayList<>();
    private final List<String> initializeBodies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        McpHttpClientBuilder.Settings settings = new McpHttpClientBuilder.Settings();
        settings.setConnectTimeout(5000);
        httpClientBuilder = new McpHttpClientBuilder(settings);
    }

    @AfterEach
    void tearDown() throws Exception {
        httpClientBuilder.close();
        server.shutdown();
    }

    @Test
    void retriesInitializeWithTheVersionTheServerSupports() throws Exception {
        server.setDispatcher(strictServer(SUPPORTED_2025_03_26));

        List<McpSchema.Tool> tools = listTools();

        assertEquals(1, tools.size());
        assertEquals("echo", tools.getFirst().name());
        assertEquals(List.of("2025-11-25", "2025-03-26"), initializeHeaders);
        assertTrue(initializeBodies.get(1).contains("\"protocolVersion\":\"2025-03-26\""), initializeBodies.get(1));
    }

    @Test
    void retriesWithTheNewestVersionBothSidesSupport() throws Exception {
        server.setDispatcher(mcpServer(400, "{\"supported\":[\"2025-03-26\",\"2025-06-18\",\"2024-11-05\",\"2099-01-01\"]}",
                (body, version) -> !"2025-06-18".equals(version)));

        listTools();

        assertEquals(List.of("2025-11-25", "2025-06-18"), initializeHeaders);
    }

    @Test
    void retriesOnlyOnce() {
        server.setDispatcher(mcpServer(400, SUPPORTED_2025_03_26, (body, version) -> true));

        assertThrows(Exception.class, this::listTools);
        assertEquals(List.of("2025-11-25", "2025-03-26"), initializeHeaders);
    }

    @Test
    void doesNotRetryWhenTheServerListsOnlyTheRejectedVersion() {
        server.setDispatcher(strictServer("{\"supported\":[\"2025-11-25\"]}"));

        assertThrows(Exception.class, this::listTools);
        assertEquals(List.of("2025-11-25"), initializeHeaders);
    }

    @Test
    void doesNotRetryWhenTheServerListsNoSupportedVersion() {
        server.setDispatcher(strictServer("{}"));

        assertThrows(Exception.class, this::listTools);
        assertEquals(List.of("2025-11-25"), initializeHeaders);
    }

    @Test
    void doesNotRetryWhenTheServerSupportsNoVersionWeKnow() {
        server.setDispatcher(strictServer("{\"supported\":[\"2023-01-01\"]}"));

        assertThrows(Exception.class, this::listTools);
        assertEquals(List.of("2025-11-25"), initializeHeaders);
    }

    @Test
    void doesNotRetryWhenInitializeIsUnauthorized() {
        server.setDispatcher(mcpServer(401, SUPPORTED_2025_03_26, (body, version) -> true));

        Exception error = assertThrows(Exception.class, this::listTools);

        assertNotNull(ExceptionUtils.throwableOfType(error, McpHttpClientTransportAuthorizationException.class));
        assertEquals(List.of("2025-11-25"), initializeHeaders);
    }

    @Test
    void doesNotRetryWhenTheActionFails() {
        server.setDispatcher(mcpServer(400, SUPPORTED_2025_03_26, (body, version) -> body.contains("\"method\":\"tools/list\"")));

        Exception error = assertThrows(Exception.class, this::listTools);

        assertNotNull(ExceptionUtils.throwableOfType(error, McpTransportException.class));
        assertEquals(List.of("2025-11-25"), initializeHeaders);
    }

    private List<McpSchema.Tool> listTools() throws Exception {
        return McpClientUtils.withSyncClient(server.url("/mcp").toString(), TIMEOUT, TIMEOUT,
                httpClientBuilder.httpClientBuilder(), (builder, body) -> { },
                client -> client.listTools().tools());
    }

    /**
     * Answers only requests whose MCP-Protocol-Version header is 2025-03-26, as a server that speaks just that
     * version and rejects any other header value with 400 does.
     */
    private Dispatcher strictServer(String errorData) {
        return mcpServer(400, errorData, (body, version) -> !"2025-03-26".equals(version));
    }

    private Dispatcher mcpServer(int rejectStatus, String errorData, BiPredicate<String, String> rejects) {
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String body = request.getBody().readString(StandardCharsets.UTF_8);
                String version = request.getHeader("MCP-Protocol-Version");
                if (body.contains("\"method\":\"initialize\"")) {
                    initializeHeaders.add(version);
                    initializeBodies.add(body);
                }
                if ("GET".equals(request.getMethod())) {
                    return new MockResponse().setResponseCode(405);
                }
                if (rejects.test(body, version)) {
                    return json(rejectStatus, """
                            {"error":{"code":-32022,"message":"Bad Request: The MCP-Protocol-Version header value '%s' is not supported.",\
                            "data":%s},"jsonrpc":"2.0"}""".formatted(version, errorData));
                }
                if ("DELETE".equals(request.getMethod())) {
                    return new MockResponse().setResponseCode(200);
                }
                if (body.contains("\"method\":\"initialize\"")) {
                    return json(200, """
                            {"jsonrpc":"2.0","id":%s,"result":{"protocolVersion":"%s","capabilities":{"tools":{}},\
                            "serverInfo":{"name":"strict","version":"1.0"}}}""".formatted(id(body), version));
                }
                if (body.contains("\"method\":\"notifications/initialized\"")) {
                    return new MockResponse().setResponseCode(202);
                }
                if (body.contains("\"method\":\"tools/list\"")) {
                    return json(200, """
                            {"jsonrpc":"2.0","id":%s,"result":{"tools":[{"name":"echo","inputSchema":{"type":"object"}}]}}"""
                            .formatted(id(body)));
                }
                return new MockResponse().setResponseCode(400);
            }
        };
    }

    private static MockResponse json(int status, String body) {
        return new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static String id(String body) {
        Matcher matcher = ID.matcher(body);
        return matcher.find() ? matcher.group(1) : "null";
    }
}
