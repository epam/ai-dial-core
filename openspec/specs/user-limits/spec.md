# user-limits Specification

## Purpose
Describe what `GET /v1/user/limits` and `GET /v1/user/usage` return about the caller's own spend: the budgets that
match them in every cost object with their labels, models, spend and reset times, the cost object their model calls
are charged to, and the legacy role cost statistics.

## Requirements

### Requirement: Budgets in the user stats
`GET /v1/user/limits` and `GET /v1/user/usage` SHALL return `budgets[]`, one entry per budget that matches the caller,
each with its `costObject`, `policy`, `displayName`, `priority`, `object` (as the policy API returns it: `"*"`, a
package reference, or a sorted list of names and package references), `packages`, and `day` and `month` as `{total, used, resetsAt}`, and SHALL list only budgets whose subject matches the caller's claims. The `deployments` and `*CostStats` fields SHALL
NOT change.

#### Scenario: Several budgets in one cost object
- **WHEN** a caller matches two budgets in one project
- **THEN** `budgets` has two entries with that `costObject`, ordered by priority, each with its own `policy` and totals

#### Scenario: Entries of every cost object of the caller
- **WHEN** a caller has matching budgets in two projects and in the default cost object
- **THEN** `budgets` has three entries with the totals of those budgets, ordered by cost object

#### Scenario: Budget of another subject
- **WHEN** a budget's subject does not match the caller
- **THEN** it is not listed

#### Scenario: No budgets for an API key
- **WHEN** an API key calls the endpoint
- **THEN** `budgets` is empty, there is no `costObject`, and the other fields are as before

#### Scenario: Budget for every model
- **WHEN** the caller matches a budget whose policy has `object` `"*"`
- **THEN** its entry has `object` `"*"`

#### Scenario: Budget for listed models
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-4o", "claude-opus"]`
- **THEN** its entry has `object` `["claude-opus", "gpt-4o"]`

#### Scenario: Budget for a package
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-6-luna", "@engineering"]`
- **THEN** its entry has `object` `["@engineering", "gpt-6-luna"]`, not the members of `engineering`

#### Scenario: Packages never expand
- **WHEN** the caller matches a budget whose policy has `object` `["gpt-6-luna", "@engineering"]` and package
  `engineering` holds `weak` and `strong`
- **THEN** its entry has `packages` `["@engineering", "gpt-6-luna"]` and `weak` and `strong` are not in the answer

### Requirement: Slices in the user stats
`used` of a `budgets[]` entry SHALL be the spend of the slice the caller draws on: their own for `["subject"]`, the pool's
for `[]`. A budget with `per` `["object"]` or `["subject", "object"]` SHALL have one entry per object slice instead, with
`per` and `slice` (the object's name) added: an entry for each deployment its `object` names, a package replaced by its
members, and for `"*"` one for each object that has spent in the current windows.

#### Scenario: Pool
- **WHEN** two callers match a `[]` budget and the first has spent $2 of it
- **THEN** the second caller's entry shows `used` $2, and has no `per` and no `slice`

#### Scenario: Object slices
- **WHEN** a caller matches a `["object"]` budget of `@tiers` = `["strong", "medium"]`, with $120 spent through
  `strong` and nothing through `medium`
- **THEN** `budgets` has two entries of that policy, `strong` with `used` 120 and `medium` with `used` 0, each with
  `per` `["object"]` and its `slice`

#### Scenario: Subject and object slices
- **WHEN** Alice and Bob match a `["subject", "object"]` budget and Alice has spent through `strong`
- **THEN** Bob's `strong` entry shows `used` 0 and Alice's shows her spend

#### Scenario: Slices of a wildcard budget
- **WHEN** a caller matches a `["object"]` budget with `object` `"*"` and has spent only through `m`
- **THEN** `budgets` has one entry of that policy, with `slice` `m`; a budget naming deployments or a package has an
  entry for each of them, spent or not

### Requirement: Reset instant without usage
`resetsAt` SHALL be the end of the current day or month in the rate-limit schedule, also when the caller has no
counter yet, and `used` SHALL then be 0.

#### Scenario: Budget never charged
- **WHEN** the caller has a budget with no spend
- **THEN** `used` is 0 and `resetsAt` is the next period start of the schedule

### Requirement: Legacy cost stats stay
The top-level `*CostStats` and the per-deployment stats SHALL keep reporting the role-based cost limit.

#### Scenario: Budget present
- **WHEN** the caller has a budget
- **THEN** `dayCostStats` and `monthCostStats` are still present

### Requirement: Budget display name
Each budget's `displayName` SHALL be its assignment's non-blank display name, else its policy's non-blank display
name, each unchanged, else the budget value `<costObject>/<id>` that `GET /v1/user/budgets` returns as `budget`. A name
that is absent, null, empty or whitespace-only counts as not set. The same rule SHALL apply to assigned and
self-applying policies on both user stats endpoints.

#### Scenario: Named assigned budgets
- **WHEN** a caller has two assigned budgets with configured policy names in one cost object
- **THEN** both endpoints return each configured name with its corresponding policy and preserve priority order

#### Scenario: Named self-applying budget
- **WHEN** a caller matches a self-applying policy with a configured name
- **THEN** both endpoints return that name for the budget

#### Scenario: Missing or blank policy name
- **WHEN** a matching policy has an absent, null, empty or whitespace-only display name and its assignment has none
- **THEN** both endpoints return the budget value as `displayName`, not the policy path

#### Scenario: Assignment name wins
- **WHEN** an assignment has `displayName` "Alice's budget" and its policy has `displayName` "Engineering Pro"
- **THEN** both endpoints return "Alice's budget"

#### Scenario: Blank assignment name
- **WHEN** an assignment's `displayName` is whitespace-only and its policy is named "Engineering Pro"
- **THEN** both endpoints return "Engineering Pro"

#### Scenario: Neither is named
- **WHEN** neither the assignment nor the policy has a non-blank display name
- **THEN** both endpoints return the budget value, `projA/eng-alice` for assignment `projA/eng-alice`

### Requirement: Budget rename preserves spend
Changing only a policy's display name SHALL update the name in subsequent user stats responses without changing
the budget's identifiers, accumulated spend, limits, ordering or reset times within the same windows.

#### Scenario: Rename after a charge
- **WHEN** a budget has accumulated spend and an admin changes only its policy's display name
- **THEN** both endpoints return the new name with the same policy, cost object, priority and window statistics

### Requirement: Caller's cost object in the user stats
`GET /v1/user/limits` and `GET /v1/user/usage` SHALL return a top-level `costObject` when spending limits are `shadow`
or `enforce` and the root caller has a JWT: the token's project claim, or `spendingLimits.defaultCostObject` when it
has none. The root caller is the caller itself, or for a per-request key the caller that started the chain. It SHALL
be absent when the root caller is an API key and when spending limits are `off`.

#### Scenario: Token with a project claim
- **WHEN** `spendingLimits.mode` is `shadow` and a caller whose token carries project `projA` and who matches budgets
  in `projA`, `projB` and the default cost object calls the endpoint
- **THEN** `costObject` is `projA`, and `budgets` still lists all three cost objects

#### Scenario: Enforce mode
- **WHEN** `spendingLimits.mode` is `enforce` and a caller whose token carries project `projA` calls the endpoint
- **THEN** `costObject` is `projA`

#### Scenario: Token without a project claim
- **WHEN** `spendingLimits.mode` is `shadow`, `defaultCostObject` is `PERSONAL` and a caller whose token carries no
  project calls the endpoint
- **THEN** `costObject` is `PERSONAL`

#### Scenario: No matching budget
- **WHEN** `spendingLimits.mode` is `shadow` and a caller whose token carries project `projA` matches no budget
- **THEN** `costObject` is `projA` and `budgets` is empty

#### Scenario: API key caller
- **WHEN** `spendingLimits.mode` is `shadow` and an API key whose key sets a project calls the endpoint
- **THEN** the response has no `costObject` and `budgets` is empty

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and a caller whose token carries project `projA` calls the endpoint
- **THEN** the response has no `costObject`

#### Scenario: Application called by a user
- **WHEN** `spendingLimits.mode` is `shadow` and an application, called by a user whose token carries project `projA`,
  calls the endpoint with its per-request key
- **THEN** `costObject` is `projA`

#### Scenario: Application called by an API key
- **WHEN** `spendingLimits.mode` is `shadow` and an application, called with an API key whose key sets a project,
  calls the endpoint with its per-request key
- **THEN** the response has no `costObject` and `budgets` is empty

### Requirement: Budgets in the user stats are deprecated
The OpenAPI document SHALL mark `budgets[]` of `GET /v1/user/limits` and `GET /v1/user/usage` as deprecated in favour
of `GET /v1/user/budgets`. Both routes SHALL keep returning it, and `costObject`, unchanged.

#### Scenario: Still returned
- **WHEN** a caller who holds a budget calls `GET /v1/user/limits` or `GET /v1/user/usage`
- **THEN** `budgets` has the entry with the fields the "Budgets in the user stats" requirement lists
- **Test:** `UserBudgetsApiTest` (the existing scenarios of that requirement)
