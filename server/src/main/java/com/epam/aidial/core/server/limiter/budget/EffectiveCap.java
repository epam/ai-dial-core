package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.policy.BudgetInstance;

import javax.annotation.Nullable;

/**
 * A cap that is effective for one call: checked before the call and, when a budget pays, charged after it.
 *
 * @param cap    the cap instance, standalone or attached to the payer
 * @param object the matched object of the call, the slice the cap counts when its {@code per} has {@code object}
 */
public record EffectiveCap(BudgetInstance cap, @Nullable String object) {
}
