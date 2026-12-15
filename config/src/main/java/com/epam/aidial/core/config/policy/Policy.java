package com.epam.aidial.core.config.policy;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.util.List;

/**
 * What a budget or a cap covers and how much it allows. {@code subject} and {@code costObject} are pinned here
 * or by each {@link PolicyAssignment} that references the policy, never by both: a budget pinning both
 * applies by itself, and so does a cap pinning its subject.
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class Policy {
    /**
     * Path of the policy under {@code policies}; when set it must match the path of the request.
     */
    private String id;
    /** Optional label for user-facing budget stats; does not identify the policy. */
    private String displayName;
    private Integer priority;
    private PolicyKind kind;
    private PolicyQuantity quantity;
    private PolicyObjectSet object;
    private List<String> per;
    private PolicyAmounts cost;
    private List<PolicySubjectRule> subject;
    private String costObject;

    // Reserved for later releases: parsed, then rejected by the validator.
    private JsonNode attachedTo;
    private JsonNode harness;
    private JsonNode broker;
    private JsonNode packages;

    /**
     * A budget applies by itself when it pins both subject and cost object; a cap, when it pins its subject, with or
     * without a cost object.
     */
    @JsonIgnore
    public boolean isSelfApplying() {
        return subject != null && (costObject != null || kind == PolicyKind.CAP);
    }
}
