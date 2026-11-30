package com.epam.aidial.core.server.util;

import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import lombok.experimental.UtilityClass;

@UtilityClass
public class ResponseIdUtil {
    public static final String RESPONSE_METADATA_BUCKET = "response_metadata";
    public static final String RESPONSE_METADATA_BUCKET_LOCATION = RESPONSE_METADATA_BUCKET + "/";
    public static final String RESPONSE_MAPPINGS_BUCKET = "response_mappings";
    public static final String RESPONSE_MAPPINGS_BUCKET_LOCATION = RESPONSE_MAPPINGS_BUCKET + "/";
    public static final String BACKGROUND_JOB_BUCKET = "background_jobs";
    public static final String BACKGROUND_JOB_BUCKET_LOCATION = BACKGROUND_JOB_BUCKET + "/";
    public static final String RESPONSE_ID_PREFIX = "dial_";

    public String createResponseId(String deploymentName, String uuid) {
        return RESPONSE_ID_PREFIX + deploymentName + "_" + uuid;
    }

    public ResourceDescriptor getResponseMetadataDescriptor(String dialResponseId) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.RESPONSE_METADATA, RESPONSE_METADATA_BUCKET, RESPONSE_METADATA_BUCKET_LOCATION, getResponseRelativePath(dialResponseId));
    }

    public ResourceDescriptor getResponseMappingDescriptor(String dialResponseId) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.RESPONSE_MAPPING, RESPONSE_MAPPINGS_BUCKET, RESPONSE_MAPPINGS_BUCKET_LOCATION, getResponseRelativePath(dialResponseId));
    }

    private String getResponseRelativePath(String dialResponseId) {
        if (!dialResponseId.startsWith(RESPONSE_ID_PREFIX)) {
            throw new IllegalArgumentException("Invalid response id: " + dialResponseId);
        }
        int underscore = dialResponseId.lastIndexOf('_');
        if (underscore < RESPONSE_ID_PREFIX.length()) {
            throw new IllegalArgumentException("Invalid response id: " + dialResponseId);
        }
        String deploymentName = dialResponseId.substring(RESPONSE_ID_PREFIX.length(), underscore);
        String uuid = dialResponseId.substring(underscore + 1);
        return deploymentName + "/" + uuid;
    }

    public ResourceDescriptor getBackgroundJobDescriptor(String jobId) {
        return ResourceDescriptorFactory.fromDecoded(
                ResourceTypes.BACKGROUND_JOB, BACKGROUND_JOB_BUCKET, BACKGROUND_JOB_BUCKET_LOCATION, jobId);
    }
}
