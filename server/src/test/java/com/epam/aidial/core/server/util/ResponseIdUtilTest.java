package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ResponseIdUtilTest {

    private static String encode(String json) {
        return ResponseIdUtil.RESPONSE_ID_PREFIX
                + Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {"gpt-4", "my_model", "applications/bucket/my_app", "dial_x_y"})
    void testRoundTrip(String deploymentName) {
        String id = ResponseIdUtil.wrapResponseId("upstream-1", "resp_abc", deploymentName);

        assertTrue(id.startsWith("dialenc_"));
        assertFalse(id.contains("/"));
        assertFalse(id.contains("="));
        ResponseIdUtil.ResponseIdParts parts = ResponseIdUtil.unwrapResponseId(id);
        assertNotNull(parts);
        assertEquals("upstream-1", parts.upstreamId());
        assertEquals("resp_abc", parts.originResponseId());
        assertEquals(deploymentName, parts.deploymentName());
    }

    @Test
    void testPayloadFieldNames() {
        String id = ResponseIdUtil.wrapResponseId("u1", "o1", "d1");
        String json = new String(Base64.getUrlDecoder().decode(id.substring("dialenc_".length())), StandardCharsets.UTF_8);

        assertEquals("{\"u\":\"u1\",\"o\":\"o1\",\"d\":\"d1\"}", json);
    }

    @Test
    void testIdWithoutUpstream() {
        String id = ResponseIdUtil.wrapResponseId(null, "resp_abc", "applications/bucket/my_app");
        String json = new String(Base64.getUrlDecoder().decode(id.substring("dialenc_".length())), StandardCharsets.UTF_8);

        assertEquals("{\"o\":\"resp_abc\",\"d\":\"applications/bucket/my_app\"}", json);
        ResponseIdUtil.ResponseIdParts parts = ResponseIdUtil.unwrapResponseId(id);
        assertNotNull(parts);
        assertNull(parts.upstreamId());
        assertEquals("resp_abc", parts.originResponseId());
        assertEquals("applications/bucket/my_app", parts.deploymentName());
        assertNotNull(ResponseIdUtil.getResponseMetadataDescriptor(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "a/b", "dial_x_y", "dial_gpt-4_abc123", "resp_1", "", "dialenc_", "dialenc_!!!notbase64",
            "dialenc_e30", "dialenc_bm90LWpzb24"})
    void testNotAResponseId(String id) {
        assertNull(ResponseIdUtil.unwrapResponseId(id));
        assertThrows(IllegalArgumentException.class, () -> ResponseIdUtil.getResponseMetadataDescriptor(id));
    }

    @Test
    void testNullIdIsNotAResponseId() {
        assertNull(ResponseIdUtil.unwrapResponseId(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"u\":\"u\",\"d\":\"d\"}", "{\"u\":\"u\",\"o\":\"o\"}", "{\"d\":\"d\"}",
            "{\"u\":1,\"o\":\"o\",\"d\":\"d\"}", "{\"u\":null,\"o\":\"o\",\"d\":\"d\"}", "[]", "\"text\""})
    void testPayloadMissingAKey(String json) {
        assertNull(ResponseIdUtil.unwrapResponseId(encode(json)));
    }

    @Test
    void testMetadataDescriptor() {
        String id = ResponseIdUtil.wrapResponseId("u1", "o1", "applications/bucket/my_app");

        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(id);

        assertEquals(ResourceTypes.RESPONSE_METADATA, descriptor.getType());
        assertEquals("response_metadata", descriptor.getBucketName());
        assertEquals("response_metadata/", descriptor.getBucketLocation());
        assertEquals(id, descriptor.getParentPath());
        assertEquals("metadata.json", descriptor.getName());
    }

    @Test
    void testOldResourceGroupIsGone() {
        assertThrows(IllegalArgumentException.class, () -> ResourceTypes.of("response_mappings"));
        assertEquals(ResourceTypes.RESPONSE_METADATA, ResourceTypes.of("response_metadata"));
    }
}
