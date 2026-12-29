# budget-resolution Specification

## Purpose
Which budget pays a JWT caller's call to a model: the effective cost object and where it came from, the budget the
request indicates, the user's default budget, the walk behind `autoBudgetSelection`, and how calls made with a
per-request key resolve the root request's payer.

## Requirements

### Requirement: Effective cost object with a claim path
Where the caller's identity provider sets `costObjectPath`, the effective cost object of a JWT caller's call SHALL be
the token's claim at that path, with source `claim`, else `spendingLimits.defaultCostObject`, with source `default`.
A token without the claim SHALL be bound to `defaultCostObject`. `X-DIAL-COST-OBJECT` SHALL NOT change it.

#### Scenario: Claim present
- **WHEN** `spendingLimits.mode` is `enforce`, the provider sets `costObjectPath`, alice's token carries `IMF`, and
  alice sends `X-DIAL-COST-OBJECT: EDU` with a chat completion to model `m`
- **THEN** the model's analytics row has `cost_object` with `id` `IMF` and `source` `claim`

#### Scenario: Claim missing, header ignored
- **WHEN** the provider sets `costObjectPath`, alice's token carries no claim, alice holds `IMF/TKT-1` (subject
  `sub` equal to alice) and the personal budget `ORG/personal`, and sends `X-DIAL-COST-OBJECT: IMF` with no
  indication
- **THEN** the call is paid by `ORG/personal`, and its row has `cost_object` with `id` `ORG` and `source` `default`

### Requirement: Cost-object header without a claim path
Where the caller's identity provider does not set `costObjectPath`, a JWT caller's root call with
`X-DIAL-COST-OBJECT` and no `X-DIAL-BUDGET` SHALL have the header's value as its effective cost object, with source
`header`; without the header it SHALL be `defaultCostObject`, with source `default`. On a call that carries
`X-DIAL-BUDGET`, `X-DIAL-COST-OBJECT` SHALL be ignored.

#### Scenario: Header scopes the walk
- **WHEN** the provider sets no `costObjectPath`, alice holds `IMF/TKT-1` (subject `sub` equal to alice) and
  `ORG/personal`, and sends `X-DIAL-COST-OBJECT: IMF` with a chat completion to `m`, which `IMF/TKT-1` covers
- **THEN** the call is paid by `IMF/TKT-1`, and its row has `cost_object` with `id` `IMF` and `source` `header`

#### Scenario: Header and indication
- **WHEN** the provider sets no `costObjectPath` and alice sends `X-DIAL-COST-OBJECT: EDU` and
  `X-DIAL-BUDGET: IMF/TKT-1`
- **THEN** the call is paid by `IMF/TKT-1`, and its row has `cost_object` `IMF`

### Requirement: Malformed budget headers refused
On a JWT caller's call to any deployment that is not made with a per-request key, in every `spendingLimits.mode`,
Core SHALL refuse with 400 before calling the deployment: `invalid_cost_object` when `X-DIAL-COST-OBJECT` is not one
path element, `invalid_budget_indication` when `X-DIAL-BUDGET` is not exactly two path elements. Path elements follow
the rules of a policy name, with no `/` and no `%`.

#### Scenario: Indication with one element
- **WHEN** `spendingLimits.mode` is `off` and a JWT caller sends `X-DIAL-BUDGET: TKT-1` with a chat completion to `m`
- **THEN** Core answers 400 with `error.code` `invalid_budget_indication` and does not call the upstream

#### Scenario: Cost object with a slash
- **WHEN** a JWT caller sends `X-DIAL-COST-OBJECT: IMF/eng` with a chat completion to application `app`
- **THEN** Core answers 400 with `error.code` `invalid_cost_object` and does not call `app`

#### Scenario: Malformed header where a claim path is set
- **WHEN** the provider sets `costObjectPath` and a JWT caller sends `X-DIAL-COST-OBJECT: a/b`
- **THEN** Core answers 400 with `error.code` `invalid_cost_object`

### Requirement: Indicated budget's cost object must match
Where the caller's identity provider sets `costObjectPath`, a JWT caller's call whose `X-DIAL-BUDGET` names a cost
object other than the effective one SHALL be refused, in every mode, with 400 `cost_object_mismatch` before calling
the deployment. The message SHALL name the effective cost object and its source.

#### Scenario: Claim missing, indication on the project
- **WHEN** the provider sets `costObjectPath`, alice's token carries no claim and alice sends
  `X-DIAL-BUDGET: IMF/TKT-1` with a chat completion to `m`
- **THEN** Core answers 400 with `error.code` `cost_object_mismatch` and a message naming `ORG` and `default`

#### Scenario: Indication on the claim's cost object
- **WHEN** alice's token carries `IMF` and alice indicates `IMF/default-members`, a budget with the subject
  `[{"source": "sub", "function": "TRUE"}]` that covers `m`
- **THEN** the call is paid by `IMF/default-members`

### Requirement: Indication without a claim path
Where the caller's identity provider does not set `costObjectPath`, the cost object of the budget a call indicates
SHALL be the call's effective cost object, with source `header`, or `default` when it equals `defaultCostObject`.

#### Scenario: Ticket indicated
- **WHEN** the provider sets no `costObjectPath` and alice, who holds `IMF/TKT-1`, indicates it with a chat
  completion to `m`, which it covers
- **THEN** the call is paid by `IMF/TKT-1`, and its row has `cost_object` with `id` `IMF` and `source` `header`

### Requirement: Indicated budget is the payer
When a JWT caller's call to a model indicates a budget, that budget SHALL be the only one that can pay. Core SHALL
refuse with 403 `no_budget` when the caller does not hold it (no such assignment or self-applying policy, another
subject, expired), 403 `budget_not_applicable` when it does not cover the call, and 429 `budget_exhausted` when it is
used up, and SHALL NOT let another budget pay.

#### Scenario: Another person's ticket
- **WHEN** dave, whose token carries `IMF`, indicates `IMF/TKT-1`, whose subject is `sub` equal to alice
- **THEN** Core answers 403 with `error.code` `no_budget`, with the same message as for `IMF/missing`

#### Scenario: Indicated budget does not cover the model
- **WHEN** alice indicates `IMF/TKT-1`, whose `object` is `["strong"]`, and calls `hi-end`
- **THEN** Core answers 403 with `error.code` `budget_not_applicable`, even though `IMF/default-members` covers
  `hi-end`

#### Scenario: Indicated budget used up
- **WHEN** alice indicates `IMF/TKT-1`, which has spent its day amount, and also holds `IMF/default-members` with room
- **THEN** Core answers 429 with `error.code` `budget_exhausted` and a `retry-after`, and `IMF/default-members` is
  not charged

### Requirement: Header cost object does not attest
When the effective cost object has source `header`, a budget SHALL be held by the caller only through a subject rule
other than `TRUE` that matches the caller's claims. This SHALL hold for an indicated budget, the default budget and
the walk.

#### Scenario: Header walk skips a TRUE-only budget
- **WHEN** the provider sets no `costObjectPath`, the only budget on `IMF` is `IMF/default-members`, whose subject is
  only `TRUE`, and alice sends `X-DIAL-COST-OBJECT: IMF` with a chat completion to `m`, which it covers
- **THEN** in `enforce` mode Core answers 403 with `error.code` `no_budget`

#### Scenario: Indicated TRUE-only budget without a claim path
- **WHEN** the provider sets no `costObjectPath` and dave indicates `IMF/default-members`
- **THEN** Core answers 403 with `error.code` `no_budget`

#### Scenario: Header walk reaches a named budget
- **WHEN** the provider sets no `costObjectPath`, alice holds `IMF/TKT-1` (subject `sub` equal to alice) and
  `IMF/default-members`, and sends `X-DIAL-COST-OBJECT: IMF`
- **THEN** the call is paid by `IMF/TKT-1` whatever the priorities of the two

### Requirement: Indication required
When `spendingLimits.budgetMandatory` is `true`, a JWT caller's call to any deployment that is not made with a
per-request key and carries no `X-DIAL-BUDGET` SHALL be refused with 400 `budget_indication_required` before calling
the deployment, in every mode. `budgetMandatory` SHALL default to `false`.

#### Scenario: Unindicated call with the flag on
- **WHEN** `budgetMandatory` is `true`, `spendingLimits.mode` is `off`, and a JWT caller who has a default budget
  calls application `app` without `X-DIAL-BUDGET`
- **THEN** Core answers 400 with `error.code` `budget_indication_required` and does not call `app`

#### Scenario: API key caller with the flag on
- **WHEN** `budgetMandatory` is `true` and an API key calls `m` without `X-DIAL-BUDGET`
- **THEN** the call is not refused for the missing indication

### Requirement: Default budget pays an unindicated call
When a JWT caller's call to a model indicates no budget, the caller's default budget, while they hold it, SHALL pay
when it is on the effective cost object and covers the call. When it does not cover the call, Core SHALL refuse with
403 `default_budget_not_applicable`, even when another budget covers it; used up, with 429 `budget_exhausted`.

#### Scenario: Default pays over a higher-priority budget
- **WHEN** alice's token carries `IMF`, her default is `IMF/default-members` (priority 20) and she also holds
  `IMF/TKT-1` (priority 10), both covering `m`, and she calls `m` without an indication
- **THEN** the call is paid by `IMF/default-members`

#### Scenario: Default does not cover the call
- **WHEN** alice's default `IMF/TKT-1` has `object` `["strong"]`, `IMF/default-members` covers `hi-end`, and she
  calls `hi-end` without an indication
- **THEN** Core answers 403 with `error.code` `default_budget_not_applicable`

#### Scenario: Default used up
- **WHEN** alice's default has spent its month amount and she calls a model it covers without an indication
- **THEN** Core answers 429 with `error.code` `budget_exhausted`, and no other budget is charged

#### Scenario: Default on another cost object
- **WHEN** alice's token carries `IMF`, her default is `EDU/e1`, and she calls `m` without an indication
- **THEN** the default does not pay and the call goes to the walk over `IMF`

#### Scenario: Default withdrawn
- **WHEN** alice's default's assignment has been deleted
- **THEN** her unindicated calls go to the walk

### Requirement: Walk behind autoBudgetSelection
When a JWT caller's call to a model has no indication and no default that is in effect, and
`spendingLimits.autoBudgetSelection` is `true` (the default), the budgets of the effective cost object SHALL pay as
the M1 priority walk picks them. When it is `false`, Core SHALL refuse with 403 `no_budget` and a message asking to
indicate a budget.

#### Scenario: Zero setup
- **WHEN** a JWT caller without a claim and without a default holds `ORG/personal` and calls `m`
- **THEN** the call is paid by `ORG/personal` and charged to the same counters as before this change

#### Scenario: Walk turned off
- **WHEN** `autoBudgetSelection` is `false` and a caller who holds `ORG/personal` and has no default calls `m`
  without an indication
- **THEN** in `enforce` mode Core answers 403 with `error.code` `no_budget` and a message that asks to indicate a
  budget

### Requirement: Calls with a per-request key resolve the root's payer
A call made with a per-request key SHALL ignore `X-DIAL-BUDGET` and `X-DIAL-COST-OBJECT` and resolve the payer from
the root request's indication and effective cost object, as the root would. The root's indication SHALL be resolved
against the config current at each call, so a budget withdrawn after the root request started refuses later calls.

#### Scenario: Application calls a model under the root's indication
- **WHEN** alice indicates `IMF/TKT-1` on a call to application `app`, and `app` calls `m` with its per-request key
- **THEN** `app`'s call to `m` is paid by `IMF/TKT-1`

#### Scenario: Application sends its own indication
- **WHEN** alice calls `app` without an indication, her default is `IMF/default-members`, and `app` calls `m` with
  its per-request key and `X-DIAL-BUDGET: IMF/TKT-1`
- **THEN** `app`'s call to `m` is paid by `IMF/default-members`

#### Scenario: Header cost object carried to the model
- **WHEN** the provider sets no `costObjectPath`, alice sends `X-DIAL-COST-OBJECT: IMF` to `app`, and `app` calls `m`
  with its per-request key
- **THEN** `app`'s call to `m` is paid by alice's budget on `IMF`, and the row of `m` has `cost_object` `IMF` with
  `source` `header`

#### Scenario: Budget withdrawn mid-session
- **WHEN** alice indicates `IMF/TKT-1` on a call to `app`, `app`'s first call to `m` is paid, the admin then deletes
  the assignment `IMF/TKT-1`, and `app` calls `m` again
- **THEN** Core answers `app`'s second call with 403 and `error.code` `no_budget`

### Requirement: API key callers ignore the budget headers
Core SHALL ignore `X-DIAL-BUDGET` and `X-DIAL-COST-OBJECT` on a call authenticated with an unbound API key, whatever
their value, and `X-DIAL-COST-OBJECT` on a call of a bound one.

#### Scenario: Malformed header from an API key
- **WHEN** an unbound API key calls `m` with `X-DIAL-BUDGET: x`
- **THEN** Core does not answer 400 for the header

#### Scenario: Cost object header from a bound key
- **WHEN** a key bound in `IMF` calls `m` with `X-DIAL-COST-OBJECT: EDU`
- **THEN** the call is charged to `IMF`

### Requirement: Bound budget pays a key's calls
In `shadow` and `enforce`, a bound key's calls to a model, and the calls its chain makes with per-request keys,
SHALL be paid only by its bound budget, resolved against the config current at each call. The effective cost object
SHALL be the binding's, with source `key`. Core SHALL refuse with 403 `budget_not_applicable` when the budget does
not cover the call, and 429 `budget_exhausted` when it is used up.

#### Scenario: Project API package without a header
- **WHEN** `spendingLimits.mode` is `enforce` and key `keys/platform/imf-app` of project `platform-team` is bound to
  `{"policy": "IMF/apps", "costObject": "IMF"}`, whose policy has `object` `"*"` and `per` `[]`
- **THEN** the key's chat completion to `m` is paid by `IMF/key:imf-app`, and the row has `cost_object` `IMF` with
  `source` `key`

#### Scenario: Not covered, another budget would
- **WHEN** the bound policy has `object` `["m2"]`, a budget of `IMF` with a `roles` subject matching the key covers
  `m`, and the key calls `m`
- **THEN** Core answers 403 with `error.code` `budget_not_applicable` and `error.message`
  `Budget IMF/key:imf-app does not cover m`

#### Scenario: Used up
- **WHEN** `IMF/key:imf-app` has spent its day amount
- **THEN** the key's call to `m` is answered 429 with `error.code` `budget_exhausted` and a `retry-after`

#### Scenario: Rebound mid-session
- **WHEN** the key calls application `app`, `app`'s first call to `m` is paid, the admin rebinds the key to a policy
  that does not cover `m`, and `app` calls `m` again
- **THEN** Core answers `app`'s second call with 403 and `error.code` `budget_not_applicable`

#### Scenario: Mode off
- **WHEN** `spendingLimits.mode` is `off` and the key is bound
- **THEN** no budget counter is read or charged for the key's calls

### Requirement: Unbound key walked in shadow
In `shadow`, the calls of a key with an id and no `budget` SHALL be checked against the budgets of the key's `project`
whose subject reaches the key, with the priority walk, and logged and metered like a JWT caller's. A key without an id
and, in `off`, every key SHALL NOT be checked.

#### Scenario: Unbound key with a role budget
- **WHEN** `spendingLimits.mode` is `shadow`, key `keys/platform/edu-app` of project `EDU` has no `budget` and holds
  role `edu-apps`, and a budget of `EDU` with the subject `roles` `CONTAIN` `edu-apps` covers `m`
- **THEN** the key's call to `m` succeeds and is charged to that budget

#### Scenario: Unbound key without a budget
- **WHEN** `spendingLimits.mode` is `shadow` and no budget of `EDU` reaches the unbound key
- **THEN** the call succeeds, and `dial_budget_rejections_total` with `reason` `no_budget` and `mode` `shadow` grows
  by one

### Requirement: Budget header on a key's call
On a bound key's call that is not made with a per-request key, in every `spendingLimits.mode`, an `X-DIAL-BUDGET`
other than the key's own instance id SHALL be refused with 400 `budget_mismatch` before calling the deployment.
The key's own id SHALL be accepted. `X-DIAL-COST-OBJECT` SHALL be ignored.

#### Scenario: Header naming another budget
- **WHEN** key `keys/platform/imf-app`, bound in `IMF`, sends `X-DIAL-BUDGET: IMF/TKT-1` with a call to `m`
- **THEN** Core answers 400 with `error.code` `budget_mismatch` and does not call the upstream

#### Scenario: Header naming the bound budget
- **WHEN** the same key sends `X-DIAL-BUDGET: IMF/key:imf-app`
- **THEN** the call is paid by `IMF/key:imf-app`

#### Scenario: Malformed header
- **WHEN** `spendingLimits.mode` is `off` and the same key sends `X-DIAL-BUDGET: x`
- **THEN** Core answers 400 with `error.code` `budget_mismatch`

### Requirement: Standalone caps are checked before the payer
On a JWT caller's call to a model, Core SHALL check every effective standalone cap before it resolves the payer, whether
the payer is indicated, the user's default or found by the walk. When any effective standalone cap has no room in a
window, Core SHALL refuse the call, as the refusal of the spending-refusals capability says, and SHALL NOT read or
charge any budget. A call that no budget can pay, such as a `no_budget` refusal, SHALL still be refused first when a
cap has no room.

#### Scenario: Ceiling refuses an indicated call
- **WHEN** a standalone cap of the cost object `IMF` with `per` `[]` has spent its day amount, and a caller indicates
  `IMF/TKT-1`, which has room
- **THEN** Core answers `429` with `error.code` `cap_exhausted`, and `IMF/TKT-1` is not charged

#### Scenario: Ceiling refuses a default and a walked call
- **WHEN** the same cap is used up and a caller with a default budget, and another without, each send a chat
  completion to a model `IMF` covers
- **THEN** both are refused with `cap_exhausted`

#### Scenario: Cap before no budget
- **WHEN** the company-wide cap is used up and a caller with no budget sends a chat completion
- **THEN** Core answers `429` `cap_exhausted`, not `403` `no_budget`

#### Scenario: Cost-object-free cap counts every cost object
- **WHEN** a company-wide daily cap of $1 has been charged $0.60 through `IMF` and $0.40 through `EDU`
- **THEN** a call through either cost object is refused as `cap_exhausted`

#### Scenario: Room in every cap
- **WHEN** every effective standalone cap has room
- **THEN** the call goes on to the payer ladder as before

### Requirement: Attached caps are checked inside the payer step
Core SHALL treat a budget as used up when any effective attached cap has no room in a window, as when the budget
has none. The walk SHALL then go on to the next candidate; an indicated or default payer SHALL be refused with `429`
`budget_exhausted`, whose `retry-after` SHALL count down to the reset of every used-up window of the host and its caps.
A call the cap does not cover SHALL be paid by the host as before.

#### Scenario: Pool with a cap falls through
- **WHEN** a caller holds a pool budget `IMF/pool` (priority 10) with an attached cap on `strong` that is used up, and
  `IMF/personal` (priority 20) with room, and calls `strong`
- **THEN** the call is paid by `IMF/personal`, and the cap and the pool are not charged

#### Scenario: Indicated host with a used-up cap
- **WHEN** the caller indicates `IMF/pool`
- **THEN** Core answers `429` with `error.code` `budget_exhausted` and a `retry-after`, and no other budget pays

#### Scenario: Call the cap does not cover
- **WHEN** the cap covers `strong` only and the caller calls `medium`
- **THEN** the call is paid by `IMF/pool`

#### Scenario: Cap on one routing-target alias
- **WHEN** a project cap on the alias `claude-opus-vertex` is used up, a caller calls `strong`, which reaches that alias,
  and another call goes to model `m` directly
- **THEN** the first call is refused for the host, and the second is paid by it

#### Scenario: Retry-After covers cap and host
- **WHEN** the host's month window and an attached cap's day window are both used up
- **THEN** the `retry-after` counts down to the later of the two resets

### Requirement: Order of the checks
Core SHALL evaluate the checks of a call in this order: the effective standalone caps, then the payer ladder, with the
attached caps of each payer evaluated while that payer is. The 400 refusals of the ladder SHALL still be answered before
any of them.

#### Scenario: Malformed indication with a used-up cap
- **WHEN** a standalone cap is used up and a caller sends `X-DIAL-BUDGET: x`
- **THEN** Core answers `400` `invalid_budget_indication`

### Requirement: Spent money does not refuse an unpriced model
In `shadow` and `enforce`, on a call to an unpriced model (app-to-model-accounting), Core SHALL NOT check the
standalone caps, and SHALL NOT read the counters of the candidates or of their attached caps. The first candidate of
the payer ladder SHALL be the payer, whether it has room or not. A refusal that comes before any counter is read,
such as `no_budget`, `budget_not_applicable` or a withdrawn key binding, SHALL still be answered.

#### Scenario: Bound budget used up
- **WHEN** `spendingLimits.mode` is `enforce`, `IMF/key:imf-app` bound to key `keys/platform/imf-app` has spent its
  month amount, and the key sends a chat completion to `free`, which has no `pricing`
- **THEN** Core answers `200`, and the row has `cost_object` `IMF`

#### Scenario: Priced model with the same budget
- **WHEN** the same key sends a chat completion to `m`, which has token `pricing` with rates above `0`
- **THEN** Core answers `429` with `error.code` `budget_exhausted`

#### Scenario: Standalone cap used up
- **WHEN** a standalone cap of the cost object `IMF` with `per` `[]` has spent its day amount, and a JWT caller with a
  budget of `IMF` that covers `free` calls `free`
- **THEN** Core answers `200`

#### Scenario: No budget covers the unpriced model
- **WHEN** `spendingLimits.mode` is `enforce` and no budget of the caller's cost object covers `free`
- **THEN** Core answers `403` with `error.code` `no_budget`

#### Scenario: Bound budget does not cover the unpriced model
- **WHEN** the bound policy of `keys/platform/imf-app` has `object` `["m"]` and the key calls `free`
- **THEN** Core answers `403` with `error.code` `budget_not_applicable`

#### Scenario: Walk takes the first candidate
- **WHEN** a JWT caller holds `IMF/pool` (priority 10), used up, and `IMF/personal` (priority 20), with room, both
  covering `free`, and calls `free`
- **THEN** the call is paid by `IMF/pool`

#### Scenario: Shadow logs no would-be rejection
- **WHEN** `spendingLimits.mode` is `shadow` and the bound budget of `keys/platform/imf-app` is used up, and the key
  calls `free`
- **THEN** the call succeeds, and `dial_budget_rejections_total` does not grow
