package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.SpendingLimitMode;

import javax.annotation.Nullable;

/**
 * What the pre-call budget check found for one model call of a JWT caller, written to the call's analytics row.
 *
 * @param costObject  the cost object the call is charged to; null in {@code off} mode
 * @param outcome     null in {@code off} mode and when a budget counter could not be read
 * @param payer       the budget that pays, set with {@link Outcome#PAID} only
 * @param packageName the name, without {@code @}, of the package through which the budget that decided covers the call: the
 *                    payer of a {@link Outcome#PAID} outcome, the budget or cap behind an {@link Outcome#EXHAUSTED} one; null
 *                    when no package does
 * @param keyId       with an exhausted outcome and a package, the id of the API key whose bound budget decided the refusal;
 *                    null otherwise
 */
public record BudgetCheck(SpendingLimitMode mode, @Nullable String costObject, @Nullable Outcome outcome, @Nullable BudgetPayer payer,
                          @Nullable String packageName, @Nullable String keyId) {

    public static final BudgetCheck OFF = new BudgetCheck(SpendingLimitMode.OFF, null, null, null);

    public BudgetCheck(SpendingLimitMode mode, @Nullable String costObject, @Nullable Outcome outcome, @Nullable BudgetPayer payer) {
        this(mode, costObject, outcome, payer, null, null);
    }

    /**
     * The check of a call in {@code shadow} or {@code enforce} mode before a budget counter is read: no outcome yet.
     */
    public static BudgetCheck started(SpendingLimitMode mode, String costObject) {
        return new BudgetCheck(mode, costObject, null, null);
    }

    public BudgetCheck paidBy(BudgetPayer payer, @Nullable String packageName) {
        return new BudgetCheck(mode, costObject, Outcome.PAID, payer, packageName, null);
    }

    public BudgetCheck noBudget() {
        return new BudgetCheck(mode, costObject, Outcome.NO_BUDGET, null);
    }

    /**
     * The key is kept only with a package: a refusal with no package names no key.
     */
    public BudgetCheck exhausted(@Nullable String packageName, @Nullable String keyId) {
        return new BudgetCheck(mode, costObject, Outcome.EXHAUSTED, null, packageName, packageName == null ? null : keyId);
    }

    /** True when the check refused the call: {@code enforce} mode, and no budget pays. */
    public boolean isRefusal() {
        return mode == SpendingLimitMode.ENFORCE && (outcome == Outcome.NO_BUDGET || outcome == Outcome.EXHAUSTED);
    }

    public enum Outcome {
        PAID("paid"),
        NO_BUDGET("no_budget"),
        EXHAUSTED("exhausted");

        private final String value;

        Outcome(String value) {
            this.value = value;
        }

        public String toValue() {
            return value;
        }
    }
}
