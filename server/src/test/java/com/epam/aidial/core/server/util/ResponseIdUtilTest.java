package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class ResponseIdUtilTest {
    @Test
    void responseIdIncludesOriginalIdAndConfiguredUpstream() {
        String id = ResponseIdUtil.createResponseId("my_model/部署", "resp_original_123", "upstream-1");
        String json = new String(Base64.getUrlDecoder().decode(id.substring("dialenc_".length())), StandardCharsets.UTF_8);
        assertEquals("{\"d\":\"my_model/部署\",\"o\":\"resp_original_123\",\"u\":\"upstream-1\"}", json);
        ResponseIdUtil.DecodedResponseId decoded = ResponseIdUtil.decodeResponseId(id);
        assertEquals("my_model/部署", decoded.deploymentName());
        assertEquals("resp_original_123", decoded.originalId());
        assertEquals("upstream-1", decoded.upstreamId());
    }

    @Test
    void applicationIdOmitsUpstream() {
        String id = ResponseIdUtil.createResponseId("app", "original");
        String json = new String(Base64.getUrlDecoder().decode(id.substring("dialenc_".length())), StandardCharsets.UTF_8);
        assertEquals("{\"d\":\"app\",\"o\":\"original\"}", json);
        assertNull(ResponseIdUtil.decodeResponseId(id).upstreamId());
    }

    @Test
    void metadataDescriptorUsesEncodedIdFolder() {
        String id = ResponseIdUtil.createResponseId("model", "original", "upstream");
        ResourceDescriptor descriptor = ResponseIdUtil.getResponseMetadataDescriptor(id);
        assertEquals(ResourceTypes.RESPONSE_METADATA, descriptor.getType());
        assertEquals(ResponseIdUtil.RESPONSE_METADATA_BUCKET, descriptor.getBucketName());
        assertEquals(ResponseIdUtil.RESPONSE_METADATA_BUCKET_LOCATION, descriptor.getBucketLocation());
        assertEquals(id, descriptor.getParentPath());
        assertEquals("metadata.json", descriptor.getName());
    }

    @Test
    void invalidIdsAreRejectedWithoutLegacyCompatibility() {
        for (String id : new String[] {"", "dial_model_old", "chatcmpl-id", "dialenc_garbage", "dialenc_e30",
                "dialenc_eyJkIjoxLCJvIjoiaWQifQ", "dialenc_eyJkIjoiZCIsIm8iOiJpZCIsInUiOjF9"}) {
            assertThrows(IllegalArgumentException.class, () -> ResponseIdUtil.decodeResponseId(id));
            assertThrows(IllegalArgumentException.class, () -> ResponseIdUtil.getResponseMetadataDescriptor(id));
        }
        assertThrows(IllegalArgumentException.class, () -> ResponseIdUtil.decodeResponseId(null));
    }
}
