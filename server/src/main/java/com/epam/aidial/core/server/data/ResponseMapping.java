package com.epam.aidial.core.server.data;

import com.epam.aidial.core.server.util.EncryptedToolParameters;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResponseMapping {
    String upstreamResponseId;
    String upstreamKey;
    String deploymentName;
    String initiatorBucket;
    // the name a stored answer read back carries in its model: the router whose decision chose the deployment, or the alias it was called through
    @JsonInclude(JsonInclude.Include.NON_NULL)
    String router;
    // the parameters the request's tools mark encrypted, stamped in the function calls of the stored answer read back; null when none
    @JsonInclude(JsonInclude.Include.NON_NULL)
    EncryptedToolParameters encryptedToolParameters;
}
