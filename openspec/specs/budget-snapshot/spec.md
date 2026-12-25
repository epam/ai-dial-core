# budget-snapshot Specification

## Purpose
What `GET /v1/admin/spending-limits` returns: every budget, cap and package of the running config in one answer, with
edit times and reset windows, so that an analytics service can copy them. Also who may read it.

## Requirements

### Requirement: Snapshot of the running config
`GET /v1/admin/spending-limits` SHALL answer `200` with `formatVersion` `1`, `configBuiltAt`, `spendingLimits`,
`resetSchedule`, `counts`, `budgets`, `packages` and `windows`, all taken from one state of the config the instance holds
in memory. It SHALL take no parameter and not paginate. `spendingLimits` SHALL be `{mode, defaultCostObject}` and
`resetSchedule` `{timezone, weekStartDay, resetTime}`, as in effect.

#### Scenario: Edit visible at once
- **WHEN** an admin changes a policy's `cost.month` from 200 to 300 with a `PUT` and then reads the snapshot
- **THEN** every budget of that policy has `limits.month` 300

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and a budget is assigned
- **THEN** the snapshot lists the budget, and `spendingLimits.mode` is `off`

#### Scenario: Nothing configured
- **WHEN** no policy, assignment or package exists
- **THEN** Core answers `200` with `budgets` `[]`, `packages` `[]`, and `counts.budgets`, `counts.caps` and
  `counts.packages` 0

### Requirement: Every field is present
Each object of the snapshot SHALL carry all of its fields, with `null` where there is no value. Every time Core sets
SHALL be an ISO-8601 string in UTC ending in `Z`. `budgets` and `packages` SHALL be ordered by `id` and `name`, and
`windows` by `period` and `start`.

#### Scenario: Monthly budget without expiry
- **WHEN** a policy limits only the month and its assignment has no `expiresAt`
- **THEN** the entry has `limits.day` `null` and `expiresAt` `null`, both present in the body

#### Scenario: Same config, same records
- **WHEN** the snapshot is read twice with no config change in between
- **THEN** `budgets` and `packages` are identical in both answers

### Requirement: Budget entry
`budgets` SHALL have one entry per budget and cap in effect in any cost object, expired ones included: `id`, `kind`
(`budget` or `cap`), `origin` (`assignment`, `policy` or `key`), `costObject`, `policy`, `keyId`, `displayName`,
`priority`, `quantity`, `objects`, `per`, `limits` (`{day, month}`), `subject`, `attachedTo`, `expiresAt` and
`updatedAt`. `id` SHALL be the assignment path that the analytics log names, or the policy path when there is none.

#### Scenario: Assigned budget
- **WHEN** policy `project` with `cost` `{"day": 10, "month": 200}` is assigned at `projA/eng-alice`
- **THEN** an entry has `id` `projA/eng-alice`, `kind` `budget`, `origin` `assignment`, `costObject` `projA`, `policy`
  `project`, `keyId` `null` and `limits` `{"day": 10, "month": 200}`

#### Scenario: Self-applying policy
- **WHEN** policy `projA/team` pins both `subject` and `costObject`
- **THEN** an entry has `id` and `policy` `projA/team`, and `origin` `policy`

#### Scenario: Budget of a key
- **WHEN** key `keys/platform/imf-app` is bound to policy `IMF/apps` in cost object `IMF`
- **THEN** an entry has `id` `IMF/key:imf-app`, `origin` `key` and `keyId` `keys/platform/imf-app`

#### Scenario: File key moved to the API
- **WHEN** `POST /v1/admin/config/file/migrate` moves a bound file key with an `id` to the API
- **THEN** the next snapshot lists its budget once, with the edit time of the API's key

#### Scenario: Caps
- **WHEN** one cap is attached to budget `projA/eng-alice` and another pins no cost object
- **THEN** both are listed with `kind` `cap`, the first with `attachedTo` `projA/eng-alice`, the second with `costObject`
  and `attachedTo` `null`

#### Scenario: Expired budget
- **WHEN** an assignment's `expiresAt` has passed
- **THEN** its entry is listed with that `expiresAt`

#### Scenario: Withdrawn budget
- **WHEN** the policy that a key is bound to is deleted
- **THEN** the snapshot has no entry for that key

### Requirement: Packages are listed apart
`objects` of a budget SHALL be the policy's `object` as a sorted list: `@<package>`, a deployment name, or `*`. It SHALL
NOT expand a package. `packages` SHALL have one entry per package: `name`, `deployments` (sorted) and `updatedAt`.

#### Scenario: Budget over a package
- **WHEN** a policy has `object` `["gpt-6-luna", "@engineering"]` and package `engineering` holds `weak` and `strong`
- **THEN** the budget's `objects` is `["@engineering", "gpt-6-luna"]`, and `packages` has `engineering` with
  `deployments` `["strong", "weak"]`

#### Scenario: Package edited
- **WHEN** an admin adds a member to `engineering`
- **THEN** the package's `updatedAt` moves and the budget's `updatedAt` does not

### Requirement: Time of the last edit
`updatedAt` of a budget SHALL be the latest stored edit time among the records it is made of: its policy, and its
assignment or its key. It SHALL be `null` when one of them has no stored edit time, as a key of a config file has none.
Every instance SHALL report the same `updatedAt` for the same stored records.

#### Scenario: Policy edited after the assignment
- **WHEN** an assignment is written, and its policy is changed later
- **THEN** the budget's `updatedAt` is the time of the policy's change

#### Scenario: Unchanged by a rebuild
- **WHEN** the config is reloaded with `POST /v1/ops/config/reload` and no record changed
- **THEN** every `updatedAt` is as before

#### Scenario: Edit made on another instance
- **WHEN** another instance writes a policy and this one takes the change from its event
- **THEN** both report the same `updatedAt` for the policy's budgets

#### Scenario: Edit in an applied batch
- **WHEN** an admin changes a policy with `POST /v1/admin/apply`
- **THEN** the budget's `updatedAt` moves to the time of that change

#### Scenario: Budget of a file key
- **WHEN** a key of a config file with an `id` is bound to a policy
- **THEN** its entry has `updatedAt` `null`

### Requirement: Age of the config
`configBuiltAt` SHALL be the time the instance started its last successful full rebuild of the config. A failed rebuild
and a single-record change SHALL NOT move it.

#### Scenario: Successful reload
- **WHEN** `POST /v1/ops/config/reload` succeeds
- **THEN** `configBuiltAt` is later than before

#### Scenario: Failed rebuild
- **WHEN** `config.onInvalidEntity` is `abort`, a malformed policy blob is written straight to storage, and the reload
  answers `500`
- **THEN** the snapshot still answers `200` with the last good budgets, and `configBuiltAt` is unchanged

#### Scenario: Single edit
- **WHEN** an admin changes one policy with a `PUT`
- **THEN** the snapshot shows the change and `configBuiltAt` is unchanged

### Requirement: Day and month windows
`windows` SHALL list every day and month window from the month 12 months before the current one to the end of the next
month, by the reset schedule in effect: `{period, name, start, end}`, `period` `day` or `month`, `name` the local date
(`2026-12-23`) or month (`2026-12`) in which the window starts. Each window SHALL end where the next of its period starts.

#### Scenario: Range
- **WHEN** the snapshot is read in December 2026 in the default time zone
- **THEN** the month windows are `2025-12` to `2027-01`, 14 of them, and the day windows are `2025-12-01` to `2027-01-31`

#### Scenario: Daylight saving
- **WHEN** `rateLimitSchedule.timezone` is `Europe/Warsaw`
- **THEN** each day window starts at local midnight, one window lasts 23 hours, one lasts 25 hours, and no two windows of
  one period overlap or leave a gap

#### Scenario: Reset time
- **WHEN** `rateLimitSchedule` is `{"timezone": "UTC", "resetTime": "06:00"}`
- **THEN** the day window `2026-12-23` starts at `2026-12-23T06:00:00Z` and the month window `2026-12` at
  `2026-12-01T06:00:00Z`

### Requirement: No secrets
The snapshot SHALL NOT contain a key's secret, nor the map key of a config-file key, which is its secret. File keys
without an `id` SHALL only be counted.

#### Scenario: File key without an id
- **WHEN** a config file declares a key with secret `file-secret-1` and no `id`
- **THEN** the body does not contain `file-secret-1`, and `counts.fileKeysWithoutId` counts the key

#### Scenario: Bound keys
- **WHEN** a key of the API and a key of a config file, each with an `id`, are bound to budgets
- **THEN** the body contains both `keyId`s and neither secret

### Requirement: Record counts
`counts` SHALL carry `budgets` and `caps`, the entries of each `kind`; `packages`; `fileKeysWithoutId`, leaving out a file
key whose secret a key of the API also holds; and `skippedRecords`, the policies, assignments, packages and keys that the
config left out as invalid.

#### Scenario: Skipped policy
- **WHEN** `config.onInvalidEntity` is `skip` and one stored policy is malformed
- **THEN** the snapshot leaves out its budgets and `counts.skippedRecords` is at least 1

#### Scenario: Counts match the lists
- **WHEN** the snapshot lists two budgets, one cap and one package
- **THEN** `counts` has `budgets` 2, `caps` 1 and `packages` 1

### Requirement: Who may read the snapshot
Core SHALL answer the snapshot to an admin, as config-store defines it, and to a caller, user or API key, that matches
`access.budgetReader.rules`. Without that setting, or with an empty list, only admins SHALL read it. A per-request key
SHALL NOT read it. Anyone else SHALL get `403` `Forbidden`.

#### Scenario: Reader key
- **WHEN** `access.budgetReader.rules` matches role `budget-reader` and an API key with that role reads the snapshot
- **THEN** Core answers `200`

#### Scenario: A reader is not an admin
- **WHEN** the same key sends `GET /v1/admin/health/config` or `GET /v1/policies/platform/project`
- **THEN** Core answers `403`

#### Scenario: Setting left out
- **WHEN** `access.budgetReader` is not set and a caller with role `budget-reader` reads the snapshot
- **THEN** Core answers `403`

#### Scenario: Application of a reader
- **WHEN** a user with role `budget-reader` calls an application, which reads the snapshot with its per-request key
- **THEN** Core answers `403`

#### Scenario: Empty admin rules
- **WHEN** `access.admin.rules` is `[]`, `access.budgetReader` is not set, and any caller reads the snapshot
- **THEN** Core answers `403`
