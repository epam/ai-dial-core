package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;

import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

@UtilityClass
public class ResponseIdUtil {
    public static final String RESPONSE_METADATA_BUCKET = "response_metadata";
    public static final String RESPONSE_METADATA_BUCKET_LOCATION = RESPONSE_METADATA_BUCKET + "/";
    public static final String RESPONSE_METADATA_FILE = "metadata.json";
    public static final String BACKGROUND_JOB_BUCKET = "background_jobs";
    public static final String BACKGROUND_JOB_BUCKET_LOCATION = BACKGROUND_JOB_BUCKET + "/";
    public static final String RESPONSE_ID_PREFIX = "dialenc_";

    private static final Pattern STORABLE_ID = Pattern.compile("[A-Za-z0-9._~=-]+");

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    /**
     * What a response id carries: the upstream that served the response (null when the deployment has no configured
     * upstreams), the origin's own id and the deployment.
     */
    public record ResponseIdParts(@Nullable String upstreamId, String originResponseId, String deploymentName) {
    }

    /**
     * An id without an upstream carries a random "n" instead, so every hop of such a deployment gets an id of its own,
     * which has no record yet, whatever id its origin gives.
     *
     * @param upstreamId the configured upstream that served the response, or null for a deployment without configured
     *                   upstreams: its only upstream is made from its endpoint, which must not reach the client
     */
    @SneakyThrows
    public String wrapResponseId(@Nullable String upstreamId, String originResponseId, String deploymentName) {
        ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
        if (upstreamId == null) {
            payload.put("n", UUID.randomUUID().toString().replace("-", ""));
        } else {
            payload.put("u", upstreamId);
        }
        payload.put("o", originResponseId);
        payload.put("d", deploymentName);
        return RESPONSE_ID_PREFIX + ENCODER.encodeToString(ProxyUtil.MAPPER.writeValueAsBytes(payload));
    }

    /**
     * @return the parts of a response id, or null when the text is not a response id of Core
     */
    @Nullable
    public ResponseIdParts unwrapResponseId(@Nullable String responseId) {
        if (responseId == null || !responseId.startsWith(RESPONSE_ID_PREFIX)) {
            return null;
        }
        try {
            byte[] decoded = DECODER.decode(responseId.substring(RESPONSE_ID_PREFIX.length()));
            JsonNode payload = ProxyUtil.MAPPER.readTree(decoded);
            if (!payload.isObject()) {
                return null;
            }
            String upstreamId = text(payload, "u");
            String originResponseId = text(payload, "o");
            String deploymentName = text(payload, "d");
            // "u" and "n" may be absent, but when present they must be text
            if ((upstreamId == null && payload.has("u")) || (text(payload, "n") == null && payload.has("n"))
                    || originResponseId == null || deploymentName == null) {
                return null;
            }
            return new ResponseIdParts(upstreamId, originResponseId, deploymentName);
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private String text(JsonNode payload, String field) {
        JsonNode node = payload.path(field);
        return node.isTextual() ? node.asText() : null;
    }

    /**
     * Whether a response id can name the folder of its metadata: an interceptor may hand out an id of its own, so the id
     * need not be one of Core, but it must be one path element that cannot leave the bucket, made of characters that
     * every blob provider keeps as they are.
     */
    public boolean isStorableId(@Nullable String responseId) {
        return responseId != null && STORABLE_ID.matcher(responseId).matches()
                && !".".equals(responseId) && !"..".equals(responseId);
    }

    /**
     * The id must be storable (see {@link #isStorableId}): nothing else may become a part of a blob key.
     */
    public ResourceDescriptor getResponseMetadataDescriptor(String dialResponseId) {
        if (!isStorableId(dialResponseId)) {
            throw new IllegalArgumentException("Invalid response id: " + dialResponseId);
        }
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.RESPONSE_METADATA, RESPONSE_METADATA_BUCKET, RESPONSE_METADATA_BUCKET_LOCATION,
                dialResponseId + "/" + RESPONSE_METADATA_FILE);
    }

    public ResourceDescriptor getBackgroundJobDescriptor(String jobId) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.BACKGROUND_JOB, BACKGROUND_JOB_BUCKET, BACKGROUND_JOB_BUCKET_LOCATION, jobId);
    }
}
