# budget-subjects Specification Delta

## Purpose

Whom a budget's subject rules reach: JWT callers through their claims and roles, and API key callers through their
key id and the key's roles; and which writes may create a rule on the `key` source.

## ADDED Requirements

### Requirement: Key subject source
A subject rule with `source` `key` SHALL match an API key caller whose key id meets the rule, with the functions and
case rules of the other sources. A key's id is `keys/platform/<name>`. The rule SHALL reach a call made with a
per-request key of a chain the key started, as the root key.

#### Scenario: Bound key reached by its binding
- **WHEN** key `keys/platform/imf-app` has `"budget": {"policy": "IMF/apps", "costObject": "IMF"}` and calls model `m`,
  which policy `IMF/apps` covers
- **THEN** the call is paid by `IMF/key:imf-app`, whose subject is `key` `EQUAL` `keys/platform/imf-app`

#### Scenario: Application called by the key
- **WHEN** the same key calls application `app`, and `app` calls `m` with its per-request key
- **THEN** `app`'s call to `m` is paid by `IMF/key:imf-app`

### Requirement: Key rules never reach a JWT caller
A subject rule with `source` `key` SHALL NOT match a JWT caller, or a call made with a per-request key of a chain a
JWT caller started, whatever the token's claims.

#### Scenario: Token with a claim named key
- **WHEN** alice's token carries `IMF` and the claim `key` with value `keys/platform/imf-app`, she holds no budget of
  `IMF`, and she sends `X-DIAL-BUDGET: IMF/key:imf-app` with a call to `m`
- **THEN** in `enforce` mode Core answers 403 with `error.code` `no_budget`

### Requirement: Key callers match only key and roles rules
For an API key caller, a subject rule SHALL match only when its `source` is `key`, or `roles` matched against the
key's `role` and `roles`. A rule on any other source, `TRUE` included, SHALL NOT match a key caller.

#### Scenario: Role rule reaches users and keys
- **WHEN** `spendingLimits.mode` is `shadow`, a budget of `IMF` has the subject
  `[{"source": "roles", "function": "CONTAIN", "targets": ["imf-apps"]}]`, unbound key `keys/platform/imf-app` of
  project `IMF` has `roles` `["imf-apps"]`, and alice, whose token carries `IMF` and the role `imf-apps`, holds no
  other budget
- **THEN** the key's call to a covered model and alice's are both charged to that budget, the key's to its
  `key:imf-app` row

#### Scenario: Claim rule does not reach a key
- **WHEN** `spendingLimits.mode` is `shadow`, the only budget of `IMF` has the subject
  `[{"source": "sub", "function": "TRUE"}]`, and unbound key `keys/platform/imf-app` of project `IMF` calls `m`
- **THEN** the call succeeds, no budget is charged, and `dial_budget_rejections_total` with `reason` `no_budget` and
  `mode` `shadow` grows by one

### Requirement: Only a key's binding writes a key rule
Core SHALL answer `422` and write nothing to a policy or assignment write, by `PUT` or in a manifest, whose
`subject` has a rule with `source` `key`, and to an assignment write whose id starts with `key:`. Such a record found
in storage on a rebuild SHALL be an invalid entity under `config.onInvalidEntity`.

#### Scenario: Assignment naming a key
- **WHEN** an admin sends `PUT /v1/policy_assignments/IMF/a1` with policy `IMF/apps` and the subject
  `[{"source": "key", "function": "EQUAL", "targets": ["keys/platform/imf-app"]}]`
- **THEN** Core answers `422` with a message saying that a key is bound through the key's `budget`, and writes nothing

#### Scenario: Manifest with a key rule
- **WHEN** an admin applies a manifest with a `Policy` whose `subject` is `[{"source": "key", "function": "TRUE"}]`
- **THEN** that entity's result is a `422` failure and the policy is not stored

#### Scenario: Reserved assignment id
- **WHEN** an admin sends `PUT /v1/policy_assignments/IMF/key:imf-app` with a valid assignment for a user subject
- **THEN** Core answers `422` and writes nothing

#### Scenario: Role rule still accepted
- **WHEN** an admin assigns a policy to the subject `[{"source": "roles", "function": "CONTAIN", "targets": ["imf-apps"]}]`
- **THEN** Core answers `200`
