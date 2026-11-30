package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.policy.BudgetInstance;

import javax.annotation.Nullable;

/**
 * The budget that pays for one call, picked by the pre-call check and charged after the call.
 *
 * @param object the matched object of the call, the slice the cost is charged to when the budget's {@code per} has
 *               {@code object}; it is set whatever the {@code per}
 */
public record BudgetPayer(String costObject, BudgetInstance instance, String userId, @Nullable String object) {
}
