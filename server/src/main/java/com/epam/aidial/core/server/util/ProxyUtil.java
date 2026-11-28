package com.epam.aidial.core.server.util;

import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.function.BaseRequestFunction;
import com.epam.aidial.core.server.function.request.ReceivedBody;
import com.epam.aidial.core.server.proxy.ProxyResponse;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.buffer.ByteBufInputStream;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.net.SocketAddress;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;

@UtilityClass
@Slf4j
public class ProxyUtil {
    // Default response mapper. No introspector override here: @JsonProperty(WRITE_ONLY) on every
    // @EncryptedField is honored, dropping the field from serialized output. BLOB_MAPPER below
    // overrides to READ_WRITE so the blob-write path can persist the ciphertext.
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
            .build();

    private static final MultiMap TRACE_HEADERS = MultiMap.caseInsensitiveMultiMap()
            .add("traceparent", "whatever")
            .add("tracestate", "whatever");
    private static MultiMap HOP_BY_HOP_HEADERS = baseHopByHopHeaders();
    public static final String METADATA_PREFIX = "metadata/";

    /**
     * Rebuilds the hop-by-hop header set from the built-in defaults plus the configured additions.
     * Safe to call more than once (e.g. from tests) - each call replaces the previous set rather than appending to it.
     */
    public static void init(ProxySettings settings) {
        MultiMap headers = baseHopByHopHeaders();
        for (String header : settings.additionalHopByHopHeaders()) {
            headers.add(header, "whatever");
        }
        HOP_BY_HOP_HEADERS = headers;
    }

    private static MultiMap baseHopByHopHeaders() {
        return MultiMap.caseInsensitiveMultiMap()
                .add(HttpHeaders.CONNECTION, "whatever")
                .add(HttpHeaders.KEEP_ALIVE, "whatever")
                .add(HttpHeaders.HOST, "whatever")
                .add(HttpHeaders.PROXY_AUTHENTICATE, "whatever")
                .add(HttpHeaders.PROXY_AUTHORIZATION, "whatever")
                .add("te", "whatever")
                .add("trailer", "whatever")
                .add(HttpHeaders.TRANSFER_ENCODING, "whatever")
                .add(HttpHeaders.UPGRADE, "whatever")
                .add(HttpHeaders.CONTENT_LENGTH, "whatever")
                .add(Proxy.HEADER_API_KEY, "whatever")
                .add(Proxy.HEADER_X_API_KEY, "whatever");
    }

    public static void copyHeaders(MultiMap from, MultiMap to) {
        copyHeaders(from, to, MultiMap.caseInsensitiveMultiMap());
    }

    public static void copyHeaders(MultiMap from, MultiMap to, MultiMap excludeHeaders) {
        for (Map.Entry<String, String> entry : from.entries()) {
            String key = entry.getKey();
            String value = entry.getValue();

            if (!HOP_BY_HOP_HEADERS.contains(key) && !TRACE_HEADERS.contains(key) && !excludeHeaders.contains(key)) {
                to.add(key, value);
            }
        }
    }

    public static void setOverrideNameHeader(MultiMap headers, Deployment deployment) {
        if (deployment == null) {
            return;
        }
        String overrideName = deployment.getOverrideName();
        if (overrideName != null) {
            headers.set(Proxy.HEADER_OVERRIDE_NAME, overrideName);
        }
    }

    public static int contentLength(HttpServerRequest request, int defaultValue) {
        return contentLength(request.headers(), defaultValue);
    }

    public static int contentLength(ProxyResponse request, int defaultValue) {
        MultiMap header = request.headers();
        return contentLength(header, defaultValue);
    }

    private static int contentLength(MultiMap header, int defaultValue) {
        String text = header.get(HttpHeaders.CONTENT_LENGTH);
        if (text != null) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                // ignore
            }
        }
        return defaultValue;
    }

    public static <T> T convertToObject(Buffer json, Class<T> clazz) {
        try {
            String text = json.toString(StandardCharsets.UTF_8);
            return MAPPER.readValue(text, clazz);
        } catch (Throwable e) {
            throw new IllegalArgumentException("Failed to parse json: " + e.getMessage());
        }
    }

    @Nullable
    public static <T> T convertToObject(String payload, TypeReference<T> type) {
        if (payload == null) {
            return null;
        }
        try {
            return MAPPER.readValue(payload, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Nullable
    public static <T> T convertToObject(String payload, Class<T> clazz) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(payload, clazz);
        } catch (JsonProcessingException e) {
            log.warn("Failed to convert payload to the object", e);
            if (e instanceof MismatchedInputException mismatchedInputException && mismatchedInputException.getPath() != null && !mismatchedInputException.getPath().isEmpty()) {
                String property = pathOf(mismatchedInputException);
                if (e instanceof UnrecognizedPropertyException) {
                    throw new IllegalArgumentException("Unrecognized property '%s'".formatted(property));
                }
                if (mismatchedInputException.getOriginalMessage().startsWith("Missing required creator property")) {
                    throw new IllegalArgumentException("Missing required property '%s'".formatted(property));
                }
                throw new IllegalArgumentException("Invalid value for property '%s'".formatted(property));
            }
            throw new IllegalArgumentException("Provided payload do not match required schema");
        }
    }

    @Nullable
    public static <T> T convertToObject(byte[] payload, Class<T> clazz) {
        if (payload == null) {
            return null;
        }
        try {
            return MAPPER.readValue(payload, clazz);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String pathOf(JsonMappingException e) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference reference : e.getPath()) {
            if (reference.getFieldName() != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(reference.getFieldName());
            } else if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            }
        }
        return path.toString();
    }

    @Nullable
    public static String convertToString(Object data) {
        if (data == null) {
            return null;
        }

        try {
            return MAPPER.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Parses the payload into a JSON tree for {@link #hasTopLevelField(JsonNode, String...)} checks,
     * so a body probed for several fields is parsed once. Returns null for blank or unparseable payloads.
     */
    public static JsonNode parseTree(String payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readTree(payload);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    /**
     * Returns true if the JSON payload is an object containing any of the given top-level field names.
     * Lets a write path tell "field omitted" apart from "field sent (even empty)", which a deserialized
     * POJO cannot. Returns false for null or non-object payloads.
     */
    public static boolean hasTopLevelField(JsonNode payload, String... fieldNames) {
        if (payload == null || !payload.isObject()) {
            return false;
        }
        for (String fieldName : fieldNames) {
            if (payload.has(fieldName)) {
                return true;
            }
        }
        return false;
    }

    public static <T> boolean processChain(T item, List<BaseRequestFunction<T>> chain) {
        boolean result = false;
        for (BaseRequestFunction<T> fn : chain) {
            if (fn.apply(item)) {
                result = true;
            }
        }
        return result;
    }

    public static EtagHeader etag(HttpServerRequest request) {
        return EtagHeader.fromHeader(request.getHeader(HttpHeaders.IF_MATCH), request.getHeader(HttpHeaders.IF_NONE_MATCH), request.method().name());
    }

    public record MetadataQuery(String token, int limit, boolean recursive) {
    }

    public static MetadataQuery metadataQuery(HttpServerRequest request) {
        String token = request.getParam("token");
        int limit = Integer.parseInt(request.getParam("limit", "100"));
        boolean recursive = Boolean.parseBoolean(request.getParam("recursive", "false"));
        if (limit < 0 || limit > 1000) {
            throw new IllegalArgumentException("Limit is out of allowed range");
        }
        return new MetadataQuery(token, limit, recursive);
    }

    public String generateReference() {
        return UUID.randomUUID().toString();
    }

    @Nullable
    public String getClientIpAddress(HttpServerRequest request, int proxyCount) {
        String val = request.getHeader("X-Forwarded-For");
        if (StringUtils.isEmpty(val) || proxyCount == 0) {
            return getRealClientRemoteAddress(request);
        }
        String[] ips = val.split(",");
        int index = ips.length - proxyCount;
        if (index < 0) {
            return getRealClientRemoteAddress(request);
        }
        return ips[index];
    }

    @Nullable
    private String getRealClientRemoteAddress(HttpServerRequest request) {
        SocketAddress socketAddress = request.connection().remoteAddress(true);
        if (socketAddress == null || !socketAddress.isInetSocket()) {
            return null;
        }
        return socketAddress.host();
    }

    public void copyResponse(HttpServerResponse response, ProxyResponse proxyResponse) {
        response.setStatusCode(proxyResponse.statusCode());
        copyHeaders(proxyResponse.headers(), response.headers());
    }

    public void handleChunkedResponse(HttpServerResponse response, ProxyResponse proxyResponse) {
        response.setChunked(true);
        copyResponse(response, proxyResponse);
        String contentType = proxyResponse.getHeader(HttpHeaders.CONTENT_TYPE);
        if (Strings.CI.contains(contentType, "text/event-stream")) {
            response.putHeader("X-Accel-Buffering", "no");
        }
    }

    /**
     * Parses the request's body at a controller's parse site, and sets it as the request's body. A pass Core serves
     * in process (an origin plugin's call, or an alias pass's to its target) already has the body: it is taken as it
     * is, and only the body's timestamp is set, as the chain sets the body when it serialises it. As for bytes, the
     * timestamp is the first parse's: a router's fallback candidate parsing a copy of the body is not a second read.
     */
    public ReceivedBody parseRequestBody(ProxyContext context, Buffer body) throws IOException {
        ReceivedBody call = context.getCallBody();
        if (call != null) {
            if (context.getRequestBodyTimestamp() == 0) {
                context.setRequestBodyTimestamp(System.currentTimeMillis());
            }
            return call;
        }
        context.setRequestBodyWithTimestamp(body);
        return ReceivedBody.parse(body);
    }

    public ObjectNode parseObject(Buffer buffer) throws IOException {
        try (InputStream stream = new ByteBufInputStream(buffer.getByteBuf())) {
            JsonNode node = ProxyUtil.MAPPER.readTree(stream);
            if (!node.isObject()) {
                throw new IllegalArgumentException("Invalid json object");
            }
            return (ObjectNode) node;
        }
    }
}
