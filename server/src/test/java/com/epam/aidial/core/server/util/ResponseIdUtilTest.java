package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.util.RedisUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ResponseIdUtilTest {

    @Test
    public void testCreateResponseId() {
        String result = ResponseIdUtil.createResponseId("gpt-4", "abc123");

        assertEquals("dial_gpt-4_abc123", result);
    }

    @Test
    public void testCreateResponseIdWithUnderscoredDeployment() {
        String result = ResponseIdUtil.createResponseId("my_model", "uuid-xyz");

        assertEquals("dial_my_model_uuid-xyz", result);
    }

    @Test
    public void testGetResponseMappingDescriptor() {
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMappingDescriptor("dial_gpt-4_abc123");

        assertEquals(ResourceTypes.RESPONSE_MAPPING, descriptor.getType());
        assertEquals(ResponseIdUtil.RESPONSE_MAPPINGS_BUCKET, descriptor.getBucketName());
        assertEquals(ResponseIdUtil.RESPONSE_MAPPINGS_BUCKET_LOCATION, descriptor.getBucketLocation());
        assertEquals("gpt-4", descriptor.getParentPath());
        assertEquals("abc123", descriptor.getName());
    }

    @Test
    public void testGetResponseMappingDescriptorRoundTrip() {
        String deploymentName = "gpt-4o";
        String uuid = "550e8400e29b41d4a716446655440000";
        String responseId = ResponseIdUtil.createResponseId(deploymentName, uuid);

        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMappingDescriptor(responseId);

        assertEquals(deploymentName, descriptor.getParentPath());
        assertEquals(uuid, descriptor.getName());
    }

    @Test
    public void testGetResponseMappingDescriptorWithUnderscoredDeployment() {
        // deployment names with underscores: last underscore separates uuid
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMappingDescriptor("dial_my_model_uuid-xyz");

        assertEquals("my_model", descriptor.getParentPath());
        assertEquals("uuid-xyz", descriptor.getName());
    }

    @Test
    public void testGetResponseMappingDescriptorInvalidPrefix() {
        assertThrows(IllegalArgumentException.class,
                () -> ResponseIdUtil.getResponseMappingDescriptor("chatcmpl-abc123"));
    }

    @Test
    public void testGetResponseMappingDescriptorMissingUnderscore() {
        // "dial_" prefix but no trailing underscore beyond prefix
        assertThrows(IllegalArgumentException.class,
                () -> ResponseIdUtil.getResponseMappingDescriptor("dial_nounderscore"));
    }

    @Test
    public void testGetResponseMappingDescriptorEmptyString() {
        assertThrows(IllegalArgumentException.class,
                () -> ResponseIdUtil.getResponseMappingDescriptor(""));
    }

    @Test
    void testGetResponseMetadataDescriptor() {
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor("dial_gpt-4_abc123");

        assertEquals(ResourceTypes.RESPONSE_METADATA, descriptor.getType());
        assertEquals(ResponseIdUtil.RESPONSE_METADATA_BUCKET, descriptor.getBucketName());
        assertEquals(ResponseIdUtil.RESPONSE_METADATA_BUCKET_LOCATION, descriptor.getBucketLocation());
        assertEquals("gpt-4", descriptor.getParentPath());
        assertEquals("abc123", descriptor.getName());
        assertFalse(descriptor.isFolder());
    }

    @ParameterizedTest
    @ValueSource(strings = {"gpt-4o", "my_model", "applications/bucket/my_app"})
    void testMetadataAndLegacyDescriptorRoundTrip(String deploymentName) {
        String uuid = "550e8400e29b41d4a716446655440000";
        String responseId = ResponseIdUtil.createResponseId(deploymentName, uuid);

        assertEquals("dial_" + deploymentName + "_" + uuid, responseId);
        ResourceDescriptor metadata = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
        ResourceDescriptor legacy = ResponseIdUtil.getResponseMappingDescriptor(responseId);
        assertEquals(deploymentName, metadata.getParentPath());
        assertEquals(uuid, metadata.getName());
        assertEquals(metadata.getParentPath(), legacy.getParentPath());
        assertEquals(metadata.getName(), legacy.getName());
        assertEquals(ResourceTypes.RESPONSE_METADATA, metadata.getType());
        assertEquals(ResourceTypes.RESPONSE_MAPPING, legacy.getType());
        assertEquals("response_metadata", metadata.getBucketName());
        assertEquals("response_metadata/", metadata.getBucketLocation());
        assertEquals("response_mappings", legacy.getBucketName());
        assertEquals("response_mappings/", legacy.getBucketLocation());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "chatcmpl-abc123", "dial_", "dial_nounderscore"})
    void testMetadataAndLegacyDescriptorsRejectMalformedIds(String responseId) {
        IllegalArgumentException metadataFailure = assertThrows(IllegalArgumentException.class,
                () -> ResponseIdUtil.getResponseMetadataDescriptor(responseId));
        IllegalArgumentException legacyFailure = assertThrows(IllegalArgumentException.class,
                () -> ResponseIdUtil.getResponseMappingDescriptor(responseId));

        assertEquals("Invalid response id: " + responseId, metadataFailure.getMessage());
        assertEquals(metadataFailure.getMessage(), legacyFailure.getMessage());
    }

    @Test
    void testMetadataAndLegacyDescriptorsRejectNullIds() {
        assertThrows(NullPointerException.class, () -> ResponseIdUtil.getResponseMetadataDescriptor(null));
        assertThrows(NullPointerException.class, () -> ResponseIdUtil.getResponseMappingDescriptor(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dial_gpt-4_", "dial__abc123", "dial_my_model_uuid_with_underscore"})
    void testMetadataDescriptorPreservesLegacyParsingEdges(String responseId) {
        ResourceDescriptor metadata = ResponseIdUtil.getResponseMetadataDescriptor(responseId);
        ResourceDescriptor legacy = ResponseIdUtil.getResponseMappingDescriptor(responseId);

        assertEquals(legacy.getParentPath(), metadata.getParentPath());
        assertEquals(legacy.getName(), metadata.getName());
        assertEquals(legacy.isFolder(), metadata.isFolder());
    }

    @Test
    void testMetadataAndLegacyResourceGroupsAndCacheKeys() {
        ResourceDescriptor legacy = ResponseIdUtil.getResponseMappingDescriptor("dial_my_model_uuid-xyz");
        ResourceDescriptor metadata = ResponseIdUtil.getResponseMetadataDescriptor("dial_my_model_uuid-xyz");

        assertEquals(ResourceTypes.RESPONSE_MAPPING, ResourceTypes.of("response_mappings"));
        assertEquals(ResourceTypes.RESPONSE_METADATA, ResourceTypes.of("response_metadata"));
        assertEquals("response_mapping:response_mappings/response_mappings/my_model/uuid-xyz", RedisUtil.redisKey(legacy, null));
        assertEquals("response_metadata:response_metadata/response_metadata/my_model/uuid-xyz", RedisUtil.redisKey(metadata, null));
        assertNotEquals(RedisUtil.redisKey(legacy, null), RedisUtil.redisKey(metadata, null));
        for (ResourceDescriptor descriptor : new ResourceDescriptor[]{legacy, metadata}) {
            String blobPath = descriptor.getAbsoluteFilePath();
            String group = blobPath.split("/", 3)[1];
            assertEquals(RedisUtil.redisKey(descriptor, null), RedisUtil.redisKey(ResourceTypes.of(group), blobPath, null));
            assertTrue(descriptor.getType().requireCompression());
            assertEquals(TimeUnit.MINUTES.toMillis(5), descriptor.getType().ttl());
            assertFalse(ResourceTypes.EVENT_TYPES.contains(descriptor.getType()));
        }
    }
}
