# budget-discovery Specification

## Purpose
What `GET /v1/user/budgets` returns: the budgets a caller can indicate with `X-DIAL-BUDGET`, with their windows and
caps, so a client can offer them before a session starts.

## Requirements

### Requirement: Budgets the caller holds
`GET /v1/user/budgets` SHALL answer 200 with `budgets[]`, one entry per cost budget instance the caller holds in any
cost object: its subject matches the caller and its assignment has not expired. It SHALL list no other instance, take
no parameter, and not paginate. Entries SHALL be ordered by cost object, then priority, then id.

#### Scenario: Project default and ticket
- **WHEN** a user holds budget `projA/eng-alice` and a ticket budget `projB/t-17`, and has set `projA/eng-alice` as
  their default
- **THEN** `budgets` has both, ordered `projA/eng-alice`, `projB/t-17`, and only the first has `default` `true`

#### Scenario: Expired and other people's budgets
- **WHEN** a user's assignment has expired, or a budget's subject does not match them
- **THEN** it is not listed

#### Scenario: Unresolvable instance
- **WHEN** a policy that a user's assignment names no longer exists or is skipped as invalid
- **THEN** the answer is still 200 and does not list that instance

#### Scenario: No budgets
- **WHEN** a caller holds no budget, or `spendingLimits.mode` is `off`
- **THEN** the answer is 200 with `budgets` `[]`

### Requirement: Entry fields
Each entry SHALL carry `budget`, the exact `X-DIAL-BUDGET` value (`<costObject>/<id>`); `displayName`; `costObject`;
`policy` and `priority` of the budget's policy; `packages`; `default`; `per`; and `windows`: `day` and `month`, each
`{total, used, resetsAt}` as in `budgets[]` of `GET /v1/user/limits`, for the slice the caller draws on. A budget with
`per` containing `object` SHALL carry `slices` instead of `windows`: one `{slice, windows}` for each object slice.

#### Scenario: Budget value is the header value
- **WHEN** a caller reads the entry for assignment `projA/eng-alice`
- **THEN** `budget` is `projA/eng-alice`, and a call with `X-DIAL-BUDGET: projA/eng-alice` is paid by that budget
- **Test:** `BudgetDiscoveryApiTest.testProjectDefaultAndTicketAreListedWithTheDefaultMarked`

#### Scenario: Windows of the caller's slice
- **WHEN** a budget with `per` `["subject"]` has $4 of $10 spent by the caller and $9 by another user
- **THEN** the entry's `windows.day.used` is 4 and `total` is 10
- **Test:** `BudgetDiscoveryApiTest.testWindowsAreTheCallersSlice`

#### Scenario: Per-object budget
- **WHEN** a budget with `per` `["object"]` covers `strong` and `medium` and only `strong` has spent
- **THEN** the entry has no `windows` and has `slices` for `strong` and `medium`, each with its own `windows`
- **Test:** `BudgetDiscoveryApiTest.testPerObjectBudgetHasSlices`

#### Scenario: Policy and priority
- **WHEN** a caller holds assignments `projA/eng-alice` of policy `project` with priority 10 and `projA/t-1` of policy
  `ticket` with priority 20
- **THEN** the first entry has `policy` `project` and `priority` 10, and the second has `policy` `ticket` and `priority` 20
- **Test:** `BudgetDiscoveryApiTest.testEntryNamesItsPolicyAndPriority`

#### Scenario: Two assignments of one policy
- **WHEN** a caller holds `projA/a` and `projA/b`, both of policy `project`, and `projA/b` is then pointed at policy `team`
- **THEN** the entries keep their `budget` values, `projA/b` reports `policy` `team`, and its spend is unchanged
- **Test:** `BudgetDiscoveryApiTest.testRepointedAssignmentKeepsItsBudgetAndSpend`

### Requirement: Packages are named, never expanded
`packages` SHALL be the policy's `object` terms as written, sorted: `@<package>` for a package reference, a deployment
name for a deployment, `*` for every deployment. Core SHALL NOT read a package record to build it, and no response
field SHALL name a deployment that is only a member of a package.

#### Scenario: Package and deployment
- **WHEN** a budget's `object` is `["gpt-6-luna", "@engineering"]` and package `engineering` holds `weak` and `strong`
- **THEN** `packages` is `["@engineering", "gpt-6-luna"]`, and `weak` and `strong` appear nowhere in the answer

#### Scenario: Dangling package reference
- **WHEN** a listed budget's `object` names `@retired` and no package `retired` is stored
- **THEN** `packages` has `@retired` and the answer is 200

### Requirement: Default marker
`default` SHALL be `true` on the entry whose `budget` equals the caller's own default budget, and `false` on every
other. A default the caller no longer holds SHALL mark nothing. An API key caller and a per-request key SHALL see `false`
on every entry.

#### Scenario: Default withdrawn
- **WHEN** a user's stored default is an assignment that has since expired
- **THEN** no entry has `default` `true`, and `defaultBudget` is `null`

#### Scenario: Application with a per-request key
- **WHEN** an application calls the endpoint with its per-request key
- **THEN** `budgets` is the root user's, and every `default` is `false`

### Requirement: Caps of an entry
Each entry SHALL carry `caps[]`: the standalone caps that are effective for the caller in the entry's cost object
(those of the cost object and those of none) and the caps attached to the entry's budget. A cap is listed when its
subject matches the caller and it has not expired, whatever the model. Each cap SHALL carry `cap` (its id),
`displayName`, `attached` (`true` for an attached cap), `packages`, `per`, and `windows` or `slices` as an entry does.

#### Scenario: Attached and standalone caps
- **WHEN** a caller's budget has an attached month cap and the cost object has a standalone day cap that reaches the
  caller
- **THEN** the entry's `caps` has both, the first with `attached` `true`

#### Scenario: Cap of another subject
- **WHEN** a standalone cap's subject does not match the caller
- **THEN** it is not in `caps`

### Requirement: Top-level settings
The answer SHALL carry `autoBudgetSelection` and `budgetMandatory`, the values of `spendingLimits`, and `defaultBudget`,
the `budget` of the caller's default or `null`.

#### Scenario: Settings echoed
- **WHEN** `autoBudgetSelection` is `false`, `budgetMandatory` is `true` and the caller has no default
- **THEN** the answer has those two values and `defaultBudget` `null`

### Requirement: Key callers
For an API key caller `budgets` SHALL have the key's bound budget while the key holds it, and its caps; an unbound key
SHALL get `[]`. For a per-request key it SHALL be the list of the caller that started the chain.

#### Scenario: Key bound to a budget
- **WHEN** a key bound to `IMF/apps` calls the endpoint
- **THEN** `budgets` has one entry, `IMF/key:<name>`, with the key's own windows

#### Scenario: Key without a binding
- **WHEN** a key with no binding calls the endpoint
- **THEN** the answer is 200 with `budgets` `[]`

### Requirement: Authentication
`GET /v1/user/budgets` SHALL answer 401 without valid credentials, work in every `spendingLimits.mode`, and take
no part in any call's budget check.

#### Scenario: No credentials
- **WHEN** a client sends the request without a token or a key
- **THEN** the answer is 401

#### Scenario: Counters unreadable
- **WHEN** the budget counters cannot be read
- **THEN** the answer is 500 and carries no partial list

### Requirement: Caller's cost object
The answer SHALL carry a top-level `costObject`, the cost object the caller's model calls are charged to, with the
meaning and the conditions of `costObject` in `GET /v1/user/limits`: present when spending limits are `shadow` or
`enforce` and the root caller has a JWT, absent when spending limits are `off` or the root caller is an API key.

#### Scenario: Token with a project claim
- **WHEN** `spendingLimits.mode` is `enforce` and a caller whose token carries project `projA` holds budgets in `projA` and `projB`
- **THEN** `costObject` is `projA`, and `budgets` lists both cost objects
- **Test:** `BudgetDiscoveryApiTest.testCostObjectIsTheCallersChargedOne`

#### Scenario: Token without a project claim
- **WHEN** `defaultCostObject` is `PERSONAL` and a caller whose token carries no project calls the endpoint
- **THEN** `costObject` is `PERSONAL`
- **Test:** `BudgetDiscoveryApiTest.testCostObjectFallsBackToTheDefault`

#### Scenario: No cost object
- **WHEN** spending limits are `off`, or an API key calls the endpoint
- **THEN** the answer has no `costObject`
- **Test:** `BudgetDiscoveryApiTest.testNoCostObjectWhenSpendingLimitsOff`; `BudgetDiscoveryApiTest.testNoCostObjectForAnApiKey`
