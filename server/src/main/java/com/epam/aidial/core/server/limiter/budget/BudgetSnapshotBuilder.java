package com.epam.aidial.core.server.limiter.budget;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Key;
import com.epam.aidial.core.config.RateLimitSchedule;
import com.epam.aidial.core.config.SpendingLimits;
import com.epam.aidial.core.config.policy.BudgetInstance;
import com.epam.aidial.core.config.policy.PolicyAmounts;
import com.epam.aidial.core.config.policy.PolicyAssignmentValidator;
import com.epam.aidial.core.config.policy.PolicySubjectRule;
import com.epam.aidial.core.server.config.ConfigState;
import com.epam.aidial.core.server.data.BudgetSnapshot;
import com.epam.aidial.core.server.limiter.CalendarPeriod;
import com.epam.aidial.core.server.limiter.CalendarWindowCalculator;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import lombok.experimental.UtilityClass;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * Builds the {@link BudgetSnapshot} of one published config. In memory, but linear in the number of budgets: call it off the event loop.
 */
@UtilityClass
public class BudgetSnapshotBuilder {

    /** The usage log that the snapshot is joined with is kept for a year, so the windows reach back over all of it. */
    private static final int PAST_MONTHS = 12;
    private static final List<ResourceTypes> RECORD_TYPES = List.of(ResourceTypes.POLICY, ResourceTypes.POLICY_ASSIGNMENT,
            ResourceTypes.PACKAGE, ResourceTypes.PROJECT_KEY);

    public BudgetSnapshot build(ConfigState state, long timestamp) {
        Config config = state.config();
        // a self-applying policy may be named like the budget of a key, so the id alone does not order them
        List<BudgetSnapshot.Budget> budgets = config.getCostObjectIndex().listInstances().stream()
                .map(instance -> toBudget(state, instance))
                .sorted(Comparator.comparing(BudgetSnapshot.Budget::id).thenComparing(BudgetSnapshot.Budget::origin))
                .toList();

        List<BudgetSnapshot.Package> packages = config.getPackages().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new BudgetSnapshot.Package(entry.getKey(), entry.getValue().getDeployments().stream().sorted().toList(),
                        formatTime(state.findEditTime(ResourceTypes.PACKAGE, entry.getKey()))))
                .toList();

        int caps = (int) budgets.stream().filter(budget -> budget.kind().equals("cap")).count();
        int skipped = RECORD_TYPES.stream().mapToInt(type -> state.invalidEntities().getOrDefault(type, Map.of()).size()).sum();
        SpendingLimits limits = config.getSpendingLimits();
        return new BudgetSnapshot(BudgetSnapshot.FORMAT_VERSION, state.builtAt().toString(),
                new BudgetSnapshot.Settings(limits.getMode().toValue(), limits.getDefaultCostObject()), config.getRateLimitSchedule(),
                new BudgetSnapshot.Counts(budgets.size() - caps, caps, packages.size(), countFileKeysWithoutId(config.getKeys()), skipped),
                budgets, packages, listWindows(timestamp, config.getRateLimitSchedule()));
    }

    /**
     * The day and month windows from {@link #PAST_MONTHS} months before the current one to the end of the next. A window ends where the
     * next one starts, so they leave no gap when daylight saving moves a start.
     */
    static List<BudgetSnapshot.Window> listWindows(long timestamp, RateLimitSchedule schedule) {
        ZoneId zone = ZoneId.of(schedule.getTimezone());
        LocalTime resetTime = LocalTime.parse(schedule.getResetTime());
        long monthStart = CalendarWindowCalculator.currentPeriodStart(CalendarPeriod.MONTH, timestamp, schedule);
        YearMonth current = YearMonth.from(Instant.ofEpochMilli(monthStart).atZone(zone));
        YearMonth first = current.minusMonths(PAST_MONTHS);
        YearMonth end = current.plusMonths(2);
        List<BudgetSnapshot.Window> windows = new ArrayList<>();
        for (LocalDate day = first.atDay(1); day.isBefore(end.atDay(1)); day = day.plusDays(1)) {
            windows.add(new BudgetSnapshot.Window("day", day.toString(), formatStart(day, resetTime, zone), formatStart(day.plusDays(1), resetTime, zone)));
        }
        for (YearMonth month = first; month.isBefore(end); month = month.plusMonths(1)) {
            windows.add(new BudgetSnapshot.Window("month", month.toString(), formatStart(month.atDay(1), resetTime, zone),
                    formatStart(month.plusMonths(1).atDay(1), resetTime, zone)));
        }
        return windows;
    }

    private static String formatStart(LocalDate day, LocalTime resetTime, ZoneId zone) {
        return day.atTime(resetTime).atZone(zone).toInstant().toString();
    }

    private static BudgetSnapshot.Budget toBudget(ConfigState state, BudgetInstance instance) {
        int folderEnd = instance.id().indexOf('/');
        // only a cap that pins no cost object lies outside the folder of one
        String costObject = folderEnd < 0 ? null : instance.id().substring(0, folderEnd);
        String keyId = resolveKeyId(instance);
        String origin = keyId != null ? "key" : instance.assignment() != null ? "assignment" : "policy";
        return new BudgetSnapshot.Budget(instance.id(), instance.policy().getKind().getValue(), origin, costObject, instance.policyPath(), keyId,
                instance.displayName(), instance.policy().getPriority(), instance.policy().getQuantity().getValue(), instance.packages(),
                instance.policy().getPer(), toLimits(instance.policy().getCost()), toSubject(instance.subject()), instance.attachedTo(),
                instance.assignment() == null ? null : instance.assignment().getExpiresAt(), formatTime(resolveEditTime(state, instance, keyId)));
    }

    /**
     * Only a key's binding derives an instance with a rule on the key; the name {@code key:<name>} alone could be that of a policy.
     */
    @Nullable
    private static String resolveKeyId(BudgetInstance instance) {
        if (instance.assignment() == null || instance.subject() == null) {
            return null;
        }
        return instance.subject().stream()
                .filter(rule -> PolicyAssignmentValidator.KEY_SOURCE.equals(rule.getSource()))
                .map(rule -> rule.getTargets().get(0))
                .findFirst().orElse(null);
    }

    /**
     * The latest edit of the records behind the budget, or {@code null} when that of one is unknown: the known one could date the budget to
     * before its last change.
     */
    @Nullable
    private static Long resolveEditTime(ConfigState state, BudgetInstance instance, @Nullable String keyId) {
        Long policyTime = state.findEditTime(ResourceTypes.POLICY, instance.policyPath());
        if (instance.assignment() == null) {
            return policyTime;
        }
        Long grantTime = keyId != null
                ? state.findEditTime(ResourceTypes.PROJECT_KEY, keyId)
                : state.findEditTime(ResourceTypes.POLICY_ASSIGNMENT, instance.id());
        return policyTime == null || grantTime == null ? null : (Long) Math.max(policyTime, grantTime);
    }

    private static BudgetSnapshot.Limits toLimits(PolicyAmounts amounts) {
        return new BudgetSnapshot.Limits(normalize(amounts.getDay()), normalize(amounts.getMonth()));
    }

    /**
     * The same text for equal amounts: a record read back from storage has 5E+2 where the instance that wrote it has 500.
     */
    @Nullable
    private static BigDecimal normalize(@Nullable BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        BigDecimal stripped = amount.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    @Nullable
    private static List<BudgetSnapshot.SubjectRule> toSubject(@Nullable List<PolicySubjectRule> subject) {
        return subject == null ? null : subject.stream()
                .map(rule -> new BudgetSnapshot.SubjectRule(rule.getSource(), rule.getFunction().name(), rule.getTargets()))
                .toList();
    }

    @Nullable
    private static String formatTime(@Nullable Long millis) {
        return millis == null ? null : Instant.ofEpochMilli(millis).toString();
    }

    /**
     * A file key's map key is its secret. A key whose secret a key of the API also holds has been migrated, and that one stands for it.
     */
    private static int countFileKeysWithoutId(Map<String, Key> keysByMapKey) {
        Set<String> apiSecrets = new HashSet<>();
        keysByMapKey.forEach((mapKey, key) -> {
            if (mapKey.startsWith(Key.ID_PREFIX)) {
                apiSecrets.add(key.getKey());
            }
        });
        return (int) keysByMapKey.entrySet().stream()
                .filter(entry -> !entry.getKey().startsWith(Key.ID_PREFIX) && entry.getValue().getId() == null && !apiSecrets.contains(entry.getKey()))
                .count();
    }
}
