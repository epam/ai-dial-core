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

### Requirement: API key in the analytics row
When a call is made by an API key that has an `id`, its row SHALL carry `keyId`: the key's id, such as
`keys/platform/imf-app`, never its secret. It SHALL be a string at the top level, right after `user`, in every
`spendingLimits.mode` and in error rows. A per-request key SHALL name the key that started the chain, and the row of a
background job the key of the request that started it. The row of a JWT caller and of a key with no `id` SHALL have no `keyId`.

#### Scenario: Bound key
- **WHEN** key `keys/platform/imf-app`, bound to a budget, sends a chat completion to `m` and the budget pays
- **THEN** the model's row has `"user":{...},"keyId":"keys/platform/imf-app"`, in that order, and its `spending_limits`
  has no key

#### Scenario: Unbound key
- **WHEN** `spendingLimits.mode` is `shadow` and an unbound key `keys/platform/edu-app` sends a chat completion
- **THEN** the row has `keyId` `keys/platform/edu-app`

#### Scenario: Per-request key
- **WHEN** key `keys/platform/imf-app` calls application `app`, and `app` calls model `m` with its per-request key
- **THEN** the rows of both passes have `keyId` `keys/platform/imf-app`

#### Scenario: Refused call
- **WHEN** the budget of key `keys/platform/imf-app` is used up and the key sends a chat completion
- **THEN** Core answers 429, and the error row has `keyId` `keys/platform/imf-app`

#### Scenario: Spending limits off
- **WHEN** `spendingLimits.mode` is `off` and key `keys/platform/imf-app` sends a chat completion
- **THEN** the row has `keyId` `keys/platform/imf-app`

#### Scenario: Background job
- **WHEN** key `keys/platform/imf-app` starts a background Responses job and the job ends
- **THEN** the job's row has `keyId` `keys/platform/imf-app`

#### Scenario: JWT caller
- **WHEN** a caller signed in with a JWT sends a chat completion
- **THEN** the row has no `keyId`

#### Scenario: Key with no id
- **WHEN** a key defined with no `id` sends a chat completion
- **THEN** the row has no `keyId`
