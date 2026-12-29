## MODIFIED Requirements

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

## ADDED Requirements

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
