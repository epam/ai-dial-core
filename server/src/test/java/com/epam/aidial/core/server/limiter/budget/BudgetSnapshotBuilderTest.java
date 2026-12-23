package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.policy.CostObjectIndex;
import com.epam.aidial.core.config.policy.Policy;
import com.epam.aidial.core.config.policy.PolicyAssignment;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.data.BudgetSnapshot;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.CalendarWindowCalculator;
import com.epam.aidial.core.server.service.policy.PolicyRecordCodec;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BudgetSnapshotBuilderTest {

    private static final long NOW = Instant.parse("2026-12-23T12:00:00Z").toEpochMilli();
    private static final Policy POLICY = PolicyRecordCodec.readPolicy("""
            { "priority": 10, "kind": "budget", "quantity": "cost", "object": "*", "per": ["subject"], "cost": { "day": 10.50, "month": 500 } }""");
    private static final PolicyAssignment ASSIGNMENT = PolicyRecordCodec.readAssignment("""
            { "policy": "grant", "costObject": "IMF", "subject": [ { "source": "sub", "function": "TRUE" } ] }""");

    @Test
    void testUpdatedAtIsTheLatestOfTheRecordsAndNullWhenOneIsUnknown() {
        assertEquals("1970-01-01T00:00:02Z", updatedAt(Map.of(ResourceTypes.POLICY, Map.of("grant", 1000L),
                ResourceTypes.POLICY_ASSIGNMENT, Map.of("IMF/a", 2000L))));
        assertEquals("1970-01-01T00:00:03Z", updatedAt(Map.of(ResourceTypes.POLICY, Map.of("grant", 3000L),
                ResourceTypes.POLICY_ASSIGNMENT, Map.of("IMF/a", 2000L))));
        assertNull(updatedAt(Map.of(ResourceTypes.POLICY, Map.of("grant", 3000L))));
        assertNull(updatedAt(Map.of(ResourceTypes.POLICY_ASSIGNMENT, Map.of("IMF/a", 2000L))));
    }

    @Test
    void testAmountsHaveOneSpelling() {
        Policy readBack = PolicyRecordCodec.readPolicy(PolicyRecordCodec.write(POLICY));
        readBack.getCost().setMonth(new BigDecimal("5E+2"));

        BudgetSnapshot.Limits written = build(POLICY, ASSIGNMENT, Map.of(), Map.of()).budgets().get(0).limits();
        BudgetSnapshot.Limits read = build(readBack, ASSIGNMENT, Map.of(), Map.of()).budgets().get(0).limits();

        assertEquals(written, read);
        assertEquals("500", read.month().toString());
        assertEquals("10.5", read.day().toString());
    }

    @Test
    void testHugeAmountKeepsItsExponent() {
        Policy huge = PolicyRecordCodec.readPolicy(PolicyRecordCodec.write(POLICY));
        huge.getCost().setMonth(new BigDecimal("10E+999999998"));

        assertEquals("1E+999999999", build(huge, ASSIGNMENT, Map.of(), Map.of()).budgets().get(0).limits().month().toString());
    }

    @Test
    void testFileKeysWithoutIdAreCountedUnlessMigrated() {
        Key withId = new Key();
        withId.setId("keys/platform/named");
        Key migrated = new Key();
        migrated.setId("keys/platform/migrated");
        migrated.setKey("migrated-secret");
        Map<String, Key> keys = Map.of("named-secret", withId, "plain-secret", new Key(), "migrated-secret", new Key(),
                "keys/platform/migrated", migrated);

        assertEquals(1, build(POLICY, ASSIGNMENT, Map.of(), keys).counts().fileKeysWithoutId());
    }

    @Test
    void testWindowRange() {
        List<BudgetSnapshot.Window> windows = BudgetSnapshotBuilder.listWindows(NOW, new RateLimitSchedule());
        List<String> days = names(windows, "day");
        List<String> months = names(windows, "month");

        assertEquals("2025-12-01", days.get(0));
        assertEquals("2027-01-31", days.get(days.size() - 1));
        assertEquals("2025-12", months.get(0));
        assertEquals("2027-01", months.get(13));
        assertEquals(14, months.size());
    }

    @Test
    void testMonthBeforeItsResetIsStillThePreviousOne() {
        RateLimitSchedule schedule = schedule("UTC", "06:00");

        List<String> months = names(BudgetSnapshotBuilder.listWindows(Instant.parse("2026-12-01T05:59:00Z").toEpochMilli(), schedule), "month");

        assertEquals("2025-11", months.get(0));
        assertEquals("2026-12", months.get(13));
    }

    @Test
    void testDaylightSavingDays() {
        List<BudgetSnapshot.Window> windows = BudgetSnapshotBuilder.listWindows(NOW, schedule("Europe/Warsaw", "00:00"));
        Map<String, Long> hours = windows.stream().filter(window -> window.period().equals("day"))
                .collect(Collectors.toMap(BudgetSnapshot.Window::name, BudgetSnapshotBuilderTest::hoursOf));

        assertEquals(23, hours.get("2026-03-29"));
        assertEquals(25, hours.get("2026-10-25"));
        assertEquals(24, hours.get("2026-10-26"));
    }

    @Test
    void testResetInsideTheSkippedHourLeavesNoGap() {
        List<BudgetSnapshot.Window> windows = BudgetSnapshotBuilder.listWindows(NOW, schedule("Europe/Warsaw", "02:30"));

        for (int i = 1; i < windows.size(); i++) {
            if (windows.get(i).period().equals(windows.get(i - 1).period())) {
                assertEquals(windows.get(i - 1).end(), windows.get(i).start());
            }
        }
        BudgetSnapshot.Window skipped = windows.stream().filter(window -> window.name().equals("2026-03-29")).findFirst().orElseThrow();
        assertEquals("2026-03-29T01:30:00Z", skipped.start());
        assertEquals("2026-03-30T00:30:00Z", skipped.end());
    }

    @Test
    void testWindowsStartWhereTheCountersDo() {
        // not a reset time that a zone can skip: the counters then restart twice within the hour
        for (RateLimitSchedule schedule : List.of(new RateLimitSchedule(), schedule("Europe/Warsaw", "06:00"), schedule("America/New_York", "00:00"))) {
            for (BudgetSnapshot.Window window : BudgetSnapshotBuilder.listWindows(NOW, schedule)) {
                CalendarPeriod period = window.period().equals("day") ? CalendarPeriod.DAY : CalendarPeriod.MONTH;
                long start = Instant.parse(window.start()).toEpochMilli();
                assertEquals(start, CalendarWindowCalculator.currentPeriodStart(period, start, schedule), window::toString);
                assertEquals(start, CalendarWindowCalculator.currentPeriodStart(period, Instant.parse(window.end()).toEpochMilli() - 1, schedule),
                        window::toString);
            }
        }
    }

    private static String updatedAt(Map<ResourceTypes, Map<String, Long>> editTimes) {
        return build(POLICY, ASSIGNMENT, editTimes, Map.of()).budgets().get(0).updatedAt();
    }

    private static BudgetSnapshot build(Policy policy, PolicyAssignment assignment, Map<ResourceTypes, Map<String, Long>> editTimes,
                                        Map<String, Key> keys) {
        Config config = new Config();
        config.setPackages(Map.of());
        config.setKeys(new HashMap<>(keys));
        config.setCostObjectIndex(CostObjectIndex.build(Map.of("grant", policy), Map.of("IMF/a", assignment), Map.of()));
        return BudgetSnapshotBuilder.build(new ConfigState(config, null, Map.of(), null, editTimes, Instant.EPOCH), NOW);
    }

    private static RateLimitSchedule schedule(String timezone, String resetTime) {
        RateLimitSchedule schedule = new RateLimitSchedule();
        schedule.setTimezone(timezone);
        schedule.setResetTime(resetTime);
        return schedule;
    }

    private static long hoursOf(BudgetSnapshot.Window window) {
        return Duration.between(Instant.parse(window.start()), Instant.parse(window.end())).toHours();
    }

    private static List<String> names(List<BudgetSnapshot.Window> windows, String period) {
        return windows.stream().filter(window -> window.period().equals(period)).map(BudgetSnapshot.Window::name).toList();
    }
}
