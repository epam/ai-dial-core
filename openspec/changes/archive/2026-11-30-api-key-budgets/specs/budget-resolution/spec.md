# budget-resolution Specification Delta

## ADDED Requirements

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

## MODIFIED Requirements

### Requirement: API key callers ignore the budget headers
Core SHALL ignore `X-DIAL-BUDGET` and `X-DIAL-COST-OBJECT` on a call authenticated with an unbound API key, whatever
their value, and `X-DIAL-COST-OBJECT` on a call of a bound one.

#### Scenario: Malformed header from an API key
- **WHEN** an unbound API key calls `m` with `X-DIAL-BUDGET: x`
- **THEN** Core does not answer 400 for the header

#### Scenario: Cost object header from a bound key
- **WHEN** a key bound in `IMF` calls `m` with `X-DIAL-COST-OBJECT: EDU`
- **THEN** the call is charged to `IMF`
