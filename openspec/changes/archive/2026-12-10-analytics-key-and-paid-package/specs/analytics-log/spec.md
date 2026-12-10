## RENAMED Requirements

- FROM: `### Requirement: Package of an exhausted budget in the analytics row`
- TO: `### Requirement: Package of the budget in the analytics row`

- FROM: `### Requirement: No package in the row of an exhausted budget`
- TO: `### Requirement: No package in the row of a budget`

## MODIFIED Requirements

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

### Requirement: Key of an exhausted bound budget in the analytics row
When `spending_limits` carries `package` for a refusal by an API key's bound budget (in `shadow` mode, one that would
refuse), the row SHALL also carry `keyId`: the key's id, never its secret. It SHALL be a string at the top level, right after `user`,
not inside `spending_limits`. It SHALL be absent for a JWT caller, an unbound key, a standalone cap, a refusal with no
`package`, and an `outcome` other than `exhausted`. A per-request key SHALL name the key that started the chain.

#### Scenario: Bound key's budget used up through a package
- **WHEN** `spendingLimits.mode` is `enforce`, key `keys/platform/imf-app` is bound to a policy whose `object` is
  `"@engineering"` = `["m"]`, the key's budget is used up, and the key sends a chat completion to `m`
- **THEN** Core answers 429 with `error.code` `budget_exhausted`, and the error row has `spending_limits` with
  `outcome` `exhausted` and `package` `engineering`, and `"user":{...},"keyId":"keys/platform/imf-app"` after it, in that
  order

#### Scenario: Per-request key
- **WHEN** a caller's call to an application is made with the key of `keys/platform/imf-app`, and the application's call to
  `m` with its per-request key is refused by that key's used-up budget through a package
- **THEN** the application's call row has `keyId` `keys/platform/imf-app`

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same key's budget is used up
- **THEN** the call succeeds and the model's row has `package` and `keyId`

#### Scenario: Bound key with no package
- **WHEN** the key's used-up bound budget has `object` `"*"`
- **THEN** the row has `outcome` `exhausted` and no `package` or `keyId`

#### Scenario: Bound key refused by a standalone cap
- **WHEN** a standalone cap with `object` `"@opus"` = `["m"]` over the key's cost object is used up, and the key's bound
  budget has room, and the key sends a chat completion to `m`
- **THEN** Core answers 429 with `error.code` `cap_exhausted`, and the error row has `package` `opus` and no `keyId`,
  because the cap is not the key's own budget

#### Scenario: JWT caller
- **WHEN** a JWT caller's budget with `object` `"@engineering"` is used up
- **THEN** the row has `package` `engineering` and no `keyId`

#### Scenario: Unbound key in shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and an unbound key's walked budget with `object` `"@engineering"` is used up
- **THEN** the row has `outcome` `exhausted` and `package` `engineering`, and no `keyId`

#### Scenario: Budget pays
- **WHEN** a key's bound budget pays the call
- **THEN** the row has `outcome` `paid` and no `keyId`
