## MODIFIED Requirements

### Requirement: Spending limits in the analytics row
When Core checks the limits of a call to a model by a JWT caller, or by an API key that budgets check, it SHALL
write, in that model's row, right after
`project`, a `spending_limits` object with `mode` (`off`, `shadow` or `enforce`). In `shadow` and `enforce` it SHALL
also carry `cost_object` (the cost object the call is charged to) and `outcome`: `paid` when a budget pays,
`no_budget` when the check refuses with a 403 code, or `exhausted` when the budget that would pay, or a cap, is used up.

#### Scenario: Enforce mode
- **WHEN** `spendingLimits.mode` is `enforce`, a caller whose token carries project `projA` has one budget, policy
  `projA-a1` assigned at `projA/a1`, and sends a Messages request to model `claude-spend`
- **THEN** the model's row has `spending_limits` with `mode` `enforce`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same caller sends the same request
- **THEN** the model's row has `spending_limits` with `mode` `shadow`, `cost_object` `projA` and `outcome` `paid`

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and a caller with a budget assignment calls the model
- **THEN** the row has `spending_limits` with `mode` `off` and no other key

#### Scenario: No budget in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller whose token has no project claim has no budget
- **THEN** the call succeeds and its row has `spending_limits` with `cost_object` `ORG` and `outcome` `no_budget`,
  while `project.id` is empty

#### Scenario: Indicated budget not covering in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller indicates a budget that does not cover the model they call
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `no_budget`

#### Scenario: Every budget used up in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the caller's only budget is used up
- **THEN** the call succeeds and its row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Every budget used up in enforce mode
- **WHEN** `spendingLimits.mode` is `enforce` and the caller's only budget is used up
- **THEN** Core refuses the call with 429, and the model's row has `spending_limits` with `outcome` `exhausted`

#### Scenario: Key paid by its bound budget
- **WHEN** `spendingLimits.mode` is `enforce` and key `keys/platform/imf-app`, bound to policy `IMF/apps` in `IMF`,
  calls the model
- **THEN** the model's row has `spending_limits` with `cost_object` `IMF`, `outcome` `paid`, `policy` `IMF/apps` and
  `assignment` `IMF/key:imf-app`, and `cost_object` with `source` `key`

## ADDED Requirements

### Requirement: Package of the budget in the analytics row
When `spending_limits.outcome` is `paid` or `exhausted`, `spending_limits` SHALL also carry `package`, right after
`outcome`: the name, without `@`, of the package through which the budget that decided covers the call. For `paid` that
is the budget that pays; for `exhausted`, the budget or cap whose window sets the refusal's `retry-after`. It SHALL be
written in `shadow` mode too, and in the error row of an `enforce` refusal, which Core writes while
`analytics.collectFailedRequests` is on.

#### Scenario: Budget used up, covered through a package
- **WHEN** `spendingLimits.mode` is `enforce`, a caller's only budget has `object` `"@engineering"` =
  `["weak", "strong"]` and is used up, and the caller sends a chat completion to `weak`
- **THEN** Core answers 429 with `error.code` `budget_exhausted`, and the error row has `spending_limits` with
  `outcome` `exhausted` and `package` `engineering`, in that order

#### Scenario: Budget pays through a package
- **WHEN** `spendingLimits.mode` is `enforce`, a caller's budget has `object` `"@engineering"` = `["m"]` and room, and
  the caller sends a chat completion to `m`
- **THEN** the row has `spending_limits` with `outcome` `paid`, `package` `engineering`, `policy` and `assignment`, in
  that order

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same budget is used up
- **THEN** the call succeeds and the model's row has `spending_limits` with `outcome` `exhausted` and `package`
  `engineering`

#### Scenario: Covered through an alias
- **WHEN** a used-up budget has `object` `"@tiers"` = `["strong"]` and the caller calls `strong`, an alias that
  reaches model `m`
- **THEN** the row has `package` `tiers`

#### Scenario: Attached cap used up
- **WHEN** a budget with `object` `"*"` has an attached cap with `object` `"@opus"` = `["strong"]` that is used up,
  and no other budget pays a call to `strong`
- **THEN** the row has `package` `opus`

#### Scenario: Standalone cap used up
- **WHEN** a standalone cap with `object` `"@opus"` = `["strong"]` is used up and a call to `strong` is refused with
  `cap_exhausted`
- **THEN** the row has `outcome` `exhausted` and `package` `opus`

#### Scenario: Two used-up budgets
- **WHEN** a caller's budget `projA/a` with `object` `"@pa"` is used up for the day and `projA/b` with `object`
  `"@pb"` is used up for the month, and both cover the call
- **THEN** the row has `package` `pa`, the budget that can pay again first

#### Scenario: Refusal through a router's last candidate
- **WHEN** a router has one candidate left and a used-up budget with `object` `"@engineering"` refuses it
- **THEN** the row of the refusal answer has `package` `engineering`

### Requirement: No package in the row of a budget
`spending_limits` SHALL carry no `package` when the budget that decided has `object` `"*"`, lists the call's matched
object (see budget-coverage) by name, or has no package that contains it, and SHALL carry none when `outcome` is
`no_budget`. When several packages of its `object` contain the matched object, `package` SHALL be the first by name. A
standalone cap used up in `shadow` mode sets no outcome, so its row has no `package`.

#### Scenario: Every deployment
- **WHEN** the used-up budget has `object` `"*"`
- **THEN** the row has `outcome` `exhausted` and no `package`

#### Scenario: Deployment listed by name
- **WHEN** the used-up budget has `object` `["@engineering", "weak"]`, `engineering` contains `weak`, and the caller
  calls `weak`
- **THEN** the row has no `package`

#### Scenario: Two packages contain the matched object
- **WHEN** the used-up budget has `object` `["@zeta", "@alpha"]` and both contain the called deployment
- **THEN** the row has `package` `alpha`

#### Scenario: No budget
- **WHEN** `spendingLimits.mode` is `enforce` and no budget covers the call, so Core refuses it with `no_budget`
- **THEN** the error row has `outcome` `no_budget` and no `package`

#### Scenario: Budget pays
- **WHEN** a budget with `object` `"*"` pays the call
- **THEN** the row has `outcome` `paid`, `policy` and `assignment`, and no `package`

#### Scenario: Standalone cap in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow`, a standalone cap with `object` `"@opus"` = `["m"]` is used up, and a
  budget pays a call to `m`
- **THEN** the call succeeds and the row has `outcome` `paid` and no `package`
