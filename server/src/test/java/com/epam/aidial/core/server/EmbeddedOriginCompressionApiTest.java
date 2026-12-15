package com.epam.aidial.core.server;

import com.epam.aidial.core.server.config.TestOriginPluginProvider;
import com.epam.aidial.core.server.util.ProxyUtil;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End to end, a compressed answer of a plugin is one Core's code can read: it parses the SSE and counts the tokens. The
 * decoding itself, encoding by encoding, is pinned where Core's code reads a plugin's answer, in
 * {@code EmbeddedProxyRequestDecodingTest}. The plugin {@code test-origin} compresses its answer as the client's
 * {@code X-Test-Encode} header says.
 */
public class EmbeddedOriginCompressionApiTest extends ResourceBaseTest {

    private static final String MODEL = "chat-gpt-35-turbo";
    private static final String COMPLETIONS = "/openai/deployments/" + MODEL + "/chat/completions";
    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String STREAM_BODY = "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";

    @BeforeEach
    void resetTestOrigin() {
        TestOriginPluginProvider.reset();
    }

    // deployment-origin "Compressed streamed answer from a plugin"
    @Test
    void testCompressedStreamParsedAndCounted() {
        modelServedByPlugin();

        HttpResponse<byte[]> response = post(COMPLETIONS, STREAM_BODY, "X-Test-Encode", "gzip");

        assertEquals(200, response.statusCode());
        String events = asClientReads(response);
        assertTrue(events.contains("\"content\":\"ok\""), events);
        assertTrue(events.contains("\"content\":\"!\""), events);
        assertTrue(events.contains("[DONE]"), events);
        awaitAnalyticsRows(1);
        assertEquals(15, usedMinuteTokens(), "the tokens of the compressed stream");
    }

    // deployment-origin "Compressed answer from a plugin"
    @Test
    void testCompressedAnswerCounted() {
        modelServedByPlugin();

        HttpResponse<byte[]> response = post(COMPLETIONS, CHAT_BODY, "X-Test-Encode", "deflate");

        assertEquals(200, response.statusCode());
        String answer = asClientReads(response);
        assertTrue(answer.contains("\"content\":\"ok\""), answer);
        awaitAnalyticsRows(1);
        assertEquals(15, usedMinuteTokens(), "the tokens of the compressed answer");
    }

    // deployment-origin "Encoding Core does not decode"
    @Test
    void testOtherEncodingRelayedAsIs() {
        modelServedByPlugin();
        HttpResponse<byte[]> plain = post(COMPLETIONS, CHAT_BODY);

        HttpResponse<byte[]> response = post(COMPLETIONS, CHAT_BODY, "X-Test-Encode", "br");

        assertEquals(200, response.statusCode());
        assertEquals("br", response.headers().firstValue("Content-Encoding").orElse(null));
        assertArrayEquals(plain.body(), response.body());
    }

    // deployment-origin "Compressed stream cut short"
    @Test
    void testCutStreamCutsTheClientOff() {
        modelServedByPlugin();

        assertCutOff("gzip-truncated");
    }

    // deployment-origin "Second gzip member"
    @Test
    void testSecondGzipMemberParsedAndCounted() {
        modelServedByPlugin();

        HttpResponse<byte[]> response = post(COMPLETIONS, STREAM_BODY, "X-Test-Encode", "gzip-concatenated");

        assertEquals(200, response.statusCode());
        String events = asClientReads(response);
        assertTrue(events.contains("\"content\":\"ok\""), events);
        assertTrue(events.contains("\"content\":\"!\""), events);
        assertTrue(events.contains("[DONE]"), events);
        awaitAnalyticsRows(1);
        assertEquals(15, usedMinuteTokens(), "the tokens in the second gzip member");
        assertEquals(0, TestOriginPluginProvider.CANCELLED.get());
    }

    // deployment-origin "Second gzip member cut short"
    @Test
    void testCutSecondGzipMemberCutsTheClientOff() {
        modelServedByPlugin();

        assertCutOff("gzip-concatenated-truncated");
    }

    /**
     * The client's response ends without the end of its chunked body, and the plugin's answer is cancelled.
     */
    private void assertCutOff(String encoding) {
        IOException error = assertThrows(IOException.class, () -> sendRaw(COMPLETIONS, STREAM_BODY, "X-Test-Encode", encoding));

        assertFalse(error instanceof HttpTimeoutException, "Core must end the response: " + error);
        awaitCondition(() -> TestOriginPluginProvider.CANCELLED.get() > 0);
    }

    private void modelServedByPlugin() {
        verify(adminPut("/v1/plugins/platform/p1", "{\"pluginId\": \"" + TestOriginPluginProvider.ID + "\", \"settings\": {}}"), 200);
        verify(adminPut("/v1/models/platform/" + MODEL, """
                {"type": "chat", "interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://p1"}}}
                """), 200);
    }

    private Response adminPut(String path, String body) {
        return send(HttpMethod.PUT, path, null, body, "authorization", "admin");
    }

    @SneakyThrows
    private int usedMinuteTokens() {
        Response limits = send(HttpMethod.GET, "/v1/deployments/" + MODEL + "/limits", null, null);
        verify(limits, 200);
        return ProxyUtil.MAPPER.readTree(limits.body()).path("minuteTokenStats").path("used").asInt();
    }

    /**
     * A POST with exactly the headers given, and a body the client does not decode.
     */
    @SneakyThrows
    private HttpResponse<byte[]> post(String path, String body, String... headers) {
        return sendRaw(path, body, headers);
    }

    private HttpResponse<byte[]> sendRaw(String path, String body, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + serverPort + path))
                .header("api-key", "proxyKey1")
                .header("content-type", "application/json")
                .timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    /**
     * The body as a client reads it: decoded when Core relays it as gzip, the one encoding this test's plugin answers
     * with that a client could get back.
     */
    @SneakyThrows
    private static String asClientReads(HttpResponse<byte[]> response) {
        String encoding = response.headers().firstValue("Content-Encoding").orElse("identity");
        if (encoding.equals("identity")) {
            return new String(response.body(), StandardCharsets.UTF_8);
        }
        assertEquals("gzip", encoding, "an encoding the client did not ask for");
        try (GZIPInputStream stream = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
