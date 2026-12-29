package com.epam.aidial.core.server.data;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Limits and rolling usage for the deployments of the authenticated caller, keyed by deployment id.
 *
 * <p>The top-level cost stats are the caller's money budget and the spend against it: {@code Role.costLimit}
 * has no deployment key and usage accumulates in a single {@code limits/costs} document, so the budget cannot
 * be scoped to a deployment. A per-deployment {@code *CostStats} is that deployment's attributed spend against
 * no cap, so its {@code total} carries the unlimited sentinel.
 */
@Data
public class UserLimitStats {
    /**
     * The id of a deployment the caller can access, mapped to that deployment's limits and rolling usage.
     * The value is the same {@link LimitStats} that {@code GET /v1/deployments/{deployment_name}/limits}
     * returns, except for its {@code *CostStats}: there they are the caller's global budget, here they are
     * the spend attributed to this deployment against the unlimited sentinel.
     */
    private Map<String, LimitStats> deployments = new LinkedHashMap<>();
    private CostItemLimitStats minuteCostStats;
    private CostItemLimitStats dayCostStats;
    private CostItemLimitStats weekCostStats;
    private CostItemLimitStats monthCostStats;
    @JsonPropertyDescription("The cost object whose budgets the caller's model calls are charged to: only the `budgets` entries"
            + " with this `costObject` can be charged. Absent when spending limits are off or the caller is an API key.")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String costObject;
    /**
     * Deprecated: read {@code GET /v1/user/budgets}, which lists the same budgets with their instance ids, default marks and caps.
     * Every budget that applies to the caller, in each cost object where they have a matching assignment, the
     * default cost object included, by cost object and then by policy priority. Empty when spending limits are off or the caller is an API key.
     * Only the entries of {@link #costObject} are charged for the caller's model calls.
     */
    @JsonPropertyDescription("Deprecated: use `GET /v1/user/budgets`, which lists the same budgets with their instance ids, policies,"
            + " priorities, default marks and caps. Still returned unchanged; it will be removed in a later release.")
    private List<BudgetStats> budgets = new ArrayList<>();
}
