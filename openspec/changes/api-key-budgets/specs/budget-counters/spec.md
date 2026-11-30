# budget-counters Specification Delta

## ADDED Requirements

### Requirement: A key's counter rows
For a key caller, the per-key folder of the counter rows of `["subject"]` and `["subject", "object"]` budgets SHALL
be `key:<key id>`, one path element, and the pool and object shapes SHALL use `_` as for users. A JWT user's id SHALL
NOT share a row with a key, even when it is spelled `key:<key id>`.

#### Scenario: Subject-shape row of a bound key
- **WHEN** key `keys/platform/imf-app`, bound to a `["subject"]` policy in `IMF`, is charged for a call to model `m`
- **THEN** the row is at `IMF/budgets/key:imf-app/<per-key>/m/costs`, where `<per-key>` is the one path element
  `key:keys/platform/imf-app`, its `/` percent-encoded

#### Scenario: User spelled like a key
- **WHEN** a JWT user whose id is `key:keys/platform/imf-app` and key `keys/platform/imf-app` are charged to the same
  `["subject"]` budget
- **THEN** they do not share a row

### Requirement: Rows of a key binding are kept
The sweep SHALL treat a budget instance `<costObject>/key:<name>` as live while a blob or file key with the id
`keys/platform/<name>` is bound in `<costObject>`, and SHALL apply the closed-window rule to its rows otherwise.

#### Scenario: Bound key, windows closed
- **WHEN** key `keys/platform/imf-app` is bound in `IMF` and both windows of a row of `IMF/key:imf-app` have closed
- **THEN** the row is kept

#### Scenario: Key deleted, windows closed
- **WHEN** the key has been deleted and both windows of a row of `IMF/key:imf-app` have closed
- **THEN** the row is removed by the next sweep that reaches it

## MODIFIED Requirements

### Requirement: Shadow rejections name the user
In `shadow` mode a call that `enforce` would reject SHALL be logged with its reason, user, cost object and model. For
a key caller the log SHALL name the key id, or the key's project when it has no id, in place of the user.

#### Scenario: Would-be rejection
- **WHEN** a JWT caller has no budget that can pay in `shadow` mode
- **THEN** the call succeeds and an INFO line names the user, the cost object and the model

#### Scenario: Would-be rejection of a key
- **WHEN** the bound budget of key `keys/platform/imf-app` is used up in `shadow` mode
- **THEN** the call succeeds and an INFO line names `keys/platform/imf-app`, the cost object and the model

### Requirement: Role cost limit is off for user callers in enforce mode
When `spendingLimits.mode` is `enforce`, Core SHALL NOT check the role `costLimit` on a call that carries a user's
claims (a JWT, or a per-request key of a chain a JWT user started), or that an API key started (the key, or a
per-request key of its chain), whatever the deployment. Token and request limits SHALL still apply. Every caller in
`off` and `shadow` SHALL keep the role `costLimit`. The role cost record SHALL still be charged.

#### Scenario: Application called with the role cost limit reached
- **WHEN** `spendingLimits.mode` is `enforce`, a JWT user has spent their whole role day cost limit and has a budget
  with room, and calls an application through `POST /openai/v1/chat/completions`, which calls a model with its
  per-request key
- **THEN** Core answers both the application's call to the model and the user's call to the application with 200

#### Scenario: API key caller of an application
- **WHEN** `spendingLimits.mode` is `enforce` and an API key that has spent its whole role day cost limit, and whose
  bound budget has room, calls an application that calls a model with its per-request key
- **THEN** Core answers both calls with 200

#### Scenario: API key caller in shadow
- **WHEN** `spendingLimits.mode` is `shadow` and an API key that has spent its whole role day cost limit calls a model
- **THEN** Core answers 429
