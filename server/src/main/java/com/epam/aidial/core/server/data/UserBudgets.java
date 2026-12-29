package com.epam.aidial.core.server.data;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * The body of {@code GET /v1/user/budgets}: the budgets the caller can indicate with {@code X-DIAL-BUDGET}.
 *
 * @param autoBudgetSelection {@code spendingLimits.autoBudgetSelection}
 * @param budgetMandatory     {@code spendingLimits.budgetMandatory}
 * @param defaultBudget       the {@code budget} of the caller's default, {@code null} when none is held
 * @param costObject          the cost object the caller's model calls are charged to, as in {@code GET /v1/user/limits};
 *                            absent when spending limits are off or the root caller is an API key
 * @param budgets             one entry per budget instance the caller holds, by cost object, priority and id
 */
public record UserBudgets(boolean autoBudgetSelection, boolean budgetMandatory, String defaultBudget,
                          @JsonInclude(JsonInclude.Include.NON_NULL)
                          @JsonPropertyDescription("The cost object whose budgets the caller's model calls are charged to: only the `budgets`"
                                  + " entries with this `costObject` can pay them. Absent when spending limits are off or the caller is an API key.")
                          String costObject,
                          List<Budget> budgets) {

    /**
     * One budget instance the caller holds. A window set is {@code windows}, or {@code slices} when {@code per} has
     * {@code object}; never both.
     *
     * @param budget      the exact {@code X-DIAL-BUDGET} value, {@code <costObject>/<id>}
     * @param policy      the path of the budget's policy; it can change while {@code budget} stays
     * @param priority    the priority of the policy
     * @param packages    the terms of the policy's {@code object}, never the deployments inside a package
     * @param isDefault   whether it is the caller's own default
     * @param windows     the spend in the slice the caller draws on
     * @param caps        the standalone caps that reach the caller in the cost object and the caps attached to the budget
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Budget(String budget, String displayName, String costObject,
                         @JsonPropertyDescription("The path of the budget's policy. It changes when the assignment is pointed at another policy, `budget` does not.")
                         String policy,
                         @JsonPropertyDescription("The priority of the budget's policy, lower first.") Integer priority, List<String> packages,
                         @JsonProperty("default") boolean isDefault, List<String> per, Windows windows, List<Slice> slices,
                         List<Cap> caps) {
    }

    /**
     * A cap that reaches the caller.
     *
     * @param cap      the id of the cap
     * @param attached whether the cap hangs on the budget of the entry, not on the cost object
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Cap(String cap, String displayName, boolean attached, List<String> packages, List<String> per,
                      Windows windows, List<Slice> slices) {
    }

    /**
     * The day and month windows of a slice, with the unlimited sentinel in the {@code total} of a window without a limit.
     */
    public record Windows(CostItemLimitStats day, CostItemLimitStats month) {
    }

    /**
     * The windows of one object a budget or cap keeps its own spend for.
     */
    public record Slice(String slice, Windows windows) {
    }
}
