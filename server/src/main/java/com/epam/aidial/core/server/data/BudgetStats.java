package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.policy.PolicyObjectSet;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;

/**
 * The caller's spend against one budget that applies to them in a cost object; a cost object can hold several. A window without a limit
 * carries the unlimited sentinel in its {@code total}.
 */
@Data
public class BudgetStats {
    private String costObject;
    /** The path of the budget's policy. */
    private String policy;
    /** The assignment's display name, else the policy's, else the budget value {@code <costObject>/<id>}. */
    private String displayName;
    /** The priority of the budget's policy, lower first; absent when the policy sets none. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer priority;
    /** The models the budget's policy covers: {@code "*"} or the sorted deployment names, as the policy API returns them. */
    private PolicyObjectSet object;
    /** The terms of {@code object} as a sorted list, {@code @<package>} for a package; never the deployments inside one. */
    private List<String> packages;
    /** The policy's {@code per}, for an entry that reports one object slice; absent otherwise. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<String> per;
    /** The object the entry's spend is counted for, set with {@code per}; absent otherwise. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String slice;
    private CostItemLimitStats day;
    private CostItemLimitStats month;
}
