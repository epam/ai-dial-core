package com.epam.aidial.core.server.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.deser.DeserializationProblemHandler;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * Shared helpers for talking to MCP servers, used by both the Vert.x-based MCP proxy path
 * ({@code McpProxyController}) and the MCP-SDK/java.net.http-based toolset paths
 * ({@code RedirectSafeHttpClient}).
 */
@Slf4j
@UtilityClass
public class McpClientUtils {

    public static final JsonSchemaValidator NOOP_SCHEMA_VALIDATOR =
            (Map<String, Object> schema, Object content) ->
                    JsonSchemaValidator.ValidationResponse.asValid(null);

    public static final McpJsonMapper MCP_JSON_MAPPER = createLenientMcpJsonMapper();

    /**
     * Cap on the number of same-origin redirects to follow for a single MCP request, matching the
     * JDK HttpClient's own default ({@code jdk.httpclient.redirects.retrylimit}).
     */
    public static final int MAX_MCP_REDIRECTS = 5;

    private static final String ADDITIONAL_PROPERTIES_FIELD = "additionalProperties";

    /** How the SDK's {@code McpTransportException} message marks an HTTP 400 response. */
    private static final String SDK_BAD_REQUEST_MARKER = "Status code:400";
    private static final Pattern SUPPORTED_VERSIONS = Pattern.compile("\"supported\"\\s*:\\s*\\[([^\\]]*)]");
    private static final Pattern QUOTED_STRING = Pattern.compile("\"([^\"]+)\"");

    /**
     * The SDK's transport builder defaults to endpoint "/mcp", and since it resolves as an absolute-path
     * reference, it replaces (rather than appends to) the base URI's path - silently dropping any path
     * configured on the endpoint. Splitting origin/path here and always setting endpoint(...) explicitly
     * ensures the configured endpoint is what actually gets requested.
     */
    public static HttpClientStreamableHttpTransport.Builder transportBuilder(String endpoint) {
        URI uri = URI.create(endpoint);
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (uri.getRawQuery() != null) {
            path = path + "?" + uri.getRawQuery();
        }
        String origin = uri.getScheme() + "://" + uri.getRawAuthority();
        return HttpClientStreamableHttpTransport.builder(origin).endpoint(path);
    }

    /**
     * True if {@code a} and {@code b} share the same scheme, host, and (resolved) port - used to
     * decide whether a redirect may be followed with the original request's headers intact, since
     * auth headers (Authorization, API keys) must never be forwarded to a different origin.
     */
    public static boolean isSameOrigin(URI a, URI b) {
        return a.getHost() != null && b.getHost() != null
                && a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && resolvePort(a) == resolvePort(b);
    }

    public static int resolvePort(URI uri) {
        int port = uri.getPort();
        return port != -1 ? port : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    /**
     * Opens an {@link McpSyncClient} against {@code endpoint}, runs the MCP initialize handshake,
     * executes {@code action}, then closes the client.
     *
     * <p>If the server rejects initialize with a 400 that lists the protocol versions it supports, the handshake is
     * retried once on a new client offering only the newest of them that we also support, and {@code action} runs on
     * that client (issue #2506). Any other failure, a 401/403 included, and any failure of {@code action} are thrown
     * as they are, without a retry.
     *
     * <p>{@code clientBuilder} is passed to the transport so it reuses a shared
     * {@link java.net.http.HttpClient} instead of spawning a new one per call (issue #1754).
     *
     * <p>The caller is responsible for catching {@link Exception} and mapping it to an appropriate
     * HTTP error — e.g. detecting
     * {@link io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException}
     * for 401/403 passthrough.
     */
    public static <T> T withSyncClient(String endpoint, Duration timeout,
            HttpClient.Builder clientBuilder,
            RequestCustomizer requestCustomizer, McpAction<T> action) throws Exception {
        return withSyncClient(endpoint, timeout, null, clientBuilder, requestCustomizer, action);
    }

    /**
     * Same as {@link #withSyncClient(String, Duration, HttpClient.Builder, RequestCustomizer, McpAction)}, but also
     * bounds the initialize handshake. {@code timeout} alone does not: the SDK waits for initialize under its own
     * initialization timeout, which otherwise stays at its default.
     *
     * @param initializationTimeout how long to wait for initialize; {@code null} keeps the SDK default
     */
    public static <T> T withSyncClient(String endpoint, Duration timeout, @Nullable Duration initializationTimeout,
            HttpClient.Builder clientBuilder,
            RequestCustomizer requestCustomizer, McpAction<T> action) throws Exception {
        try (McpSyncClient client = openInitializedClient(endpoint, timeout, initializationTimeout, clientBuilder,
                requestCustomizer)) {
            return action.apply(client);
        }
    }

    /**
     * The SDK sends its newest protocol version in the MCP-Protocol-Version header of {@code initialize}, before any
     * negotiation, so a server that accepts only older versions rejects the handshake itself.
     */
    private static McpSyncClient openInitializedClient(String endpoint, Duration timeout,
            @Nullable Duration initializationTimeout, HttpClient.Builder clientBuilder, RequestCustomizer requestCustomizer) {
        HttpClientStreamableHttpTransport transport = buildTransport(endpoint, clientBuilder, requestCustomizer, null);
        try {
            return initializeOrClose(buildClient(transport, timeout, initializationTimeout));
        } catch (RuntimeException e) {
            List<String> offeredVersions = transport.protocolVersions();
            // the SDK puts the newest of its versions in the header
            String rejectedVersion = Collections.max(offeredVersions);
            String fallbackVersion = resolveFallbackVersion(e, offeredVersions, rejectedVersion);
            if (fallbackVersion == null) {
                throw e;
            }
            log.info("MCP server {} rejected protocol version {}, retrying initialize with {}",
                    describeEndpoint(endpoint), rejectedVersion, fallbackVersion);
            HttpClientStreamableHttpTransport fallback = buildTransport(endpoint, clientBuilder, requestCustomizer, fallbackVersion);
            return initializeOrClose(buildClient(fallback, timeout, initializationTimeout));
        }
    }

    /**
     * @param protocolVersion the only version to offer; {@code null} keeps the SDK's versions
     */
    private static HttpClientStreamableHttpTransport buildTransport(String endpoint, HttpClient.Builder clientBuilder,
            RequestCustomizer requestCustomizer, @Nullable String protocolVersion) {
        HttpClientStreamableHttpTransport.Builder builder = transportBuilder(endpoint)
                .clientBuilder(clientBuilder)
                .jsonMapper(MCP_JSON_MAPPER)
                .httpRequestCustomizer((request, method, ep, body, ctx) -> requestCustomizer.customize(request, body));
        if (protocolVersion != null) {
            builder.supportedProtocolVersions(List.of(protocolVersion));
        }
        return builder.build();
    }

    private static McpSyncClient buildClient(HttpClientStreamableHttpTransport transport, Duration timeout,
            @Nullable Duration initializationTimeout) {
        McpClient.SyncSpec spec = McpClient.sync(transport)
                .clientInfo(new McpSchema.Implementation("DIAL", "1.0"))
                .requestTimeout(timeout)
                .jsonSchemaValidator(NOOP_SCHEMA_VALIDATOR);
        if (initializationTimeout != null) {
            spec.initializationTimeout(initializationTimeout);
        }
        return spec.build();
    }

    private static McpSyncClient initializeOrClose(McpSyncClient client) {
        try {
            client.initialize();
            return client;
        } catch (RuntimeException e) {
            try {
                client.close();
            } catch (RuntimeException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }
    }

    /** The endpoint without userinfo or query, either of which may carry a credential. */
    private static String describeEndpoint(String endpoint) {
        URI uri = URI.create(endpoint);
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort()) + uri.getRawPath();
    }

    /**
     * The newest of {@code offeredVersions}, other than {@code rejectedVersion}, that a 400 response to
     * {@code initialize} lists under {@code "supported"}, or null. The SDK keeps the response body only in the
     * exception message.
     */
    @Nullable
    private static String resolveFallbackVersion(Throwable error, List<String> offeredVersions, String rejectedVersion) {
        for (Throwable t : ExceptionUtils.getThrowableList(error)) {
            String message = t.getMessage();
            if (!(t instanceof McpTransportException) || message == null || !message.contains(SDK_BAD_REQUEST_MARKER)) {
                continue;
            }
            Matcher supported = SUPPORTED_VERSIONS.matcher(message);
            if (!supported.find()) {
                return null;
            }
            Matcher version = QUOTED_STRING.matcher(supported.group(1));
            String best = null;
            while (version.find()) {
                String candidate = version.group(1);
                if (offeredVersions.contains(candidate) && !candidate.equals(rejectedVersion)
                        && (best == null || candidate.compareTo(best) > 0)) {
                    best = candidate;
                }
            }
            return best;
        }
        return null;
    }

    @FunctionalInterface
    public interface McpAction<T> {
        T apply(McpSyncClient client) throws Exception;
    }

    @FunctionalInterface
    public interface RequestCustomizer {
        void customize(HttpRequest.Builder builder, String body);
    }

    private static McpJsonMapper createLenientMcpJsonMapper() {
        ObjectMapper mapper = new ObjectMapper();
        // JSON Schema allows `additionalProperties` to be a boolean OR a schema object,
        // but the MCP SDK models it as Boolean. Coerce object/array values to null so a
        // single non-conforming field does not fail the whole tools/list response (#1561).
        mapper.addHandler(new DeserializationProblemHandler() {
            @Override
            public Object handleUnexpectedToken(DeserializationContext ctxt, JavaType targetType,
                    JsonToken t, JsonParser p, String failureMsg) throws IOException {
                if (targetType.hasRawClass(Boolean.class)
                        && (t == JsonToken.START_OBJECT || t == JsonToken.START_ARRAY)
                        && ADDITIONAL_PROPERTIES_FIELD.equals(p.currentName())) {
                    p.skipChildren();
                    return null;
                }
                return super.handleUnexpectedToken(ctxt, targetType, t, p, failureMsg);
            }
        });
        return new JacksonMcpJsonMapper(mapper);
    }
}
