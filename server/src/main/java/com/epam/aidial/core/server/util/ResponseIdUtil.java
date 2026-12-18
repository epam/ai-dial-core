package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;

import java.util.Base64;

@UtilityClass
public class ResponseIdUtil {
    public static final String RESPONSE_METADATA_BUCKET = "response_mappings";
    public static final String RESPONSE_METADATA_BUCKET_LOCATION = RESPONSE_METADATA_BUCKET + "/";
    public static final String BACKGROUND_JOB_BUCKET = "background_jobs";
    public static final String BACKGROUND_JOB_BUCKET_LOCATION = BACKGROUND_JOB_BUCKET + "/";
    public static final String RESPONSE_ID_PREFIX = "dialenc_";
    public static final String METADATA_FILE = "metadata.json";

    public String createResponseId(String deploymentName, String originalId) {
        return createResponseId(deploymentName, originalId, null);
    }

    @SneakyThrows
    public String createResponseId(String deploymentName, String originalId, String upstreamId) {
        ObjectNode payload = ProxyUtil.MAPPER.createObjectNode();
        payload.put("d", deploymentName);
        payload.put("o", originalId);
        if (upstreamId != null) {
            payload.put("u", upstreamId);
        }
        return RESPONSE_ID_PREFIX + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(ProxyUtil.MAPPER.writeValueAsBytes(payload));
    }

    public record DecodedResponseId(String deploymentName, String originalId, String upstreamId) { }

    public DecodedResponseId decodeResponseId(String responseId) {
        try {
            if (responseId == null || !responseId.startsWith(RESPONSE_ID_PREFIX)) {
                throw new IllegalArgumentException();
            }
            JsonNode payload = ProxyUtil.MAPPER.readTree(Base64.getUrlDecoder()
                    .decode(responseId.substring(RESPONSE_ID_PREFIX.length())));
            if (!payload.path("d").isTextual() || !payload.path("o").isTextual()
                    || payload.has("u") && !payload.path("u").isTextual()) {
                throw new IllegalArgumentException();
            }
            return new DecodedResponseId(payload.path("d").asText(), payload.path("o").asText(), payload.path("u").asText(null));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid response id: " + responseId, e);
        }
    }

    public ResourceDescriptor getResponseMetadataDescriptor(String dialResponseId) {
        decodeResponseId(dialResponseId);
        String relativePath = dialResponseId + "/" + METADATA_FILE;
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.RESPONSE_METADATA, RESPONSE_METADATA_BUCKET, RESPONSE_METADATA_BUCKET_LOCATION, relativePath);
    }

    public ResourceDescriptor getBackgroundJobDescriptor(String jobId) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.BACKGROUND_JOB, BACKGROUND_JOB_BUCKET, BACKGROUND_JOB_BUCKET_LOCATION, jobId);
    }
}
