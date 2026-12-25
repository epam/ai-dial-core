package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.RateLimitSchedule;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.math.BigDecimal;
import java.util.List;

/**
 * The body of {@code GET /v1/admin/spending-limits}: every budget, cap and package of the config an instance holds in memory. A field
 * without a value is written as {@code null}, never left out, so that a reader can tell a missing field from an empty one.
 */
public record BudgetSnapshot(
        @JsonPropertyDescription("The version of this format; it changes when a reader has to.") int formatVersion,
        @JsonPropertyDescription("When this instance started its last successful full rebuild of the config, ISO-8601 in UTC. It stops moving while"
                + " rebuilds fail; a single edit does not move it.")
        String configBuiltAt,
        Settings spendingLimits,
        @JsonPropertyDescription("The time zone and time of day at which the day and month windows reset.") RateLimitSchedule resetSchedule,
        Counts counts,
        @JsonPropertyDescription("The budgets and caps of every cost object, by `id`.") List<Budget> budgets,
        @JsonPropertyDescription("The packages, by `name`.") List<Package> packages,
        @JsonPropertyDescription("The day and month windows from 12 months before the current month to the end of the next one, by the current"
                + " `resetSchedule`.")
        List<Window> windows) {

    public static final int FORMAT_VERSION = 1;

    public record Settings(@JsonPropertyDescription("`off`, `shadow` or `enforce`; the budgets are listed in every mode.") String mode,
                           String defaultCostObject) {
    }

    public record Counts(int budgets, int caps, int packages,
                         @JsonPropertyDescription("Keys of the config files without an `id`: they are not named anywhere in the answer.")
                         int fileKeysWithoutId,
                         @JsonPropertyDescription("Policies, assignments, packages and keys that the config left out as invalid.")
                         int skippedRecords) {
    }

    public record Budget(
            @JsonPropertyDescription("The assignment path as the analytics log has it, or the policy path when there is no assignment.") String id,
            @JsonPropertyDescription("`budget` or `cap`.") String kind,
            @JsonPropertyDescription("`assignment`, `policy` for a policy that applies by itself, or `key` for the budget of an API key.") String origin,
            @JsonPropertyDescription("`null` for a cap that counts every cost object.") String costObject,
            String policy,
            @JsonPropertyDescription("The id of the bound API key, `null` unless `origin` is `key`.") String keyId,
            String displayName,
            @JsonPropertyDescription("`null` for a cap.") Integer priority,
            String quantity,
            @JsonPropertyDescription("What the budget covers: `@<package>`, a deployment name, or `*`. A package is not expanded.") List<String> objects,
            List<String> per,
            Limits limits,
            List<SubjectRule> subject,
            @JsonPropertyDescription("The `id` of the budget a cap hangs on.") String attachedTo,
            String expiresAt,
            @JsonPropertyDescription("The last edit among the policy and the assignment or key, ISO-8601 in UTC; `null` for a key of a config file.")
            String updatedAt) {
    }

    /** The amounts of the calendar windows; {@code null} for a window that is not limited. */
    public record Limits(BigDecimal day, BigDecimal month) {
    }

    public record SubjectRule(String source, String function, List<String> targets) {
    }

    public record Package(String name, List<String> deployments, String updatedAt) {
    }

    public record Window(@JsonPropertyDescription("`day` or `month`.") String period,
                         @JsonPropertyDescription("The local date (`2026-12-23`) or month (`2026-12`) in which the window starts.") String name,
                         @JsonPropertyDescription("ISO-8601 in UTC, inclusive.") String start,
                         @JsonPropertyDescription("ISO-8601 in UTC, exclusive: the start of the next window.") String end) {
    }
}
