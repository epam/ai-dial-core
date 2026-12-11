package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.SpendingLimitMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BudgetCheckTest {

    private static final BudgetCheck STARTED = BudgetCheck.started(SpendingLimitMode.ENFORCE, "projA");

    @Test
    void exhaustedKeepsThePackageAndTheKey() {
        BudgetCheck check = STARTED.exhausted("engineering", "keys/platform/imf-app");

        assertEquals(BudgetCheck.Outcome.EXHAUSTED, check.outcome());
        assertEquals("engineering", check.packageName());
        assertEquals("keys/platform/imf-app", check.keyId());
    }

    @Test
    void exhaustedWithoutPackageDropsTheKey() {
        BudgetCheck check = STARTED.exhausted(null, "keys/platform/imf-app");

        assertEquals(BudgetCheck.Outcome.EXHAUSTED, check.outcome());
        assertNull(check.packageName());
        assertNull(check.keyId());
    }
}
