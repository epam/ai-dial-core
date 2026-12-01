# budget-counters Specification

## Purpose
The stored spend counters of budgets: when a counter row of a retired budget is removed, how the sweep is paged, and how Core reports a missing personal budget and a shadow-mode rejection.

## Requirements

### Requirement: Counters of a retired budget are removed
Core SHALL delete a budget counter row when both its day and month windows have closed and no assignment and no
self-applying policy is stored for its budget instance, and SHALL NOT delete any other row.

#### Scenario: Withdrawn budget, windows open
- **WHEN** an assignment is deleted and the month window of a row has not closed
- **THEN** the row is kept and still counts toward the user's usage

#### Scenario: Withdrawn budget, windows closed
- **WHEN** no assignment exists for a budget instance and both windows of its row have closed
- **THEN** the row is removed by the next sweep that reaches it

#### Scenario: Live assignment
- **WHEN** an assignment, including an updated one, is stored for the budget instance
- **THEN** its rows are kept whatever their windows

#### Scenario: Expired assignment
- **WHEN** the assignment's `expiresAt` has passed and both windows of a row have closed
- **THEN** the row is removed

#### Scenario: Self-applying policy
- **WHEN** a policy that pins both subject and cost object is stored at the budget instance path
- **THEN** its rows are kept whatever their windows

#### Scenario: Row outside the counter layout
- **WHEN** a `limit` resource does not have the layout of a counter row
- **THEN** it is not touched

### Requirement: Sweep is paged
Each sweep tick SHALL claim one page of rows by advancing a shared cursor under a brief cluster lock, so that no two ticks claim the same page in a pass, and SHALL continue from the previous cursor.

#### Scenario: More rows than a page
- **WHEN** the rows outnumber `budgetCounterSweep.batch`
- **THEN** successive ticks remove all the eligible rows

### Requirement: Missing personal budget is reported
When `spendingLimits.mode` is `shadow` or `enforce` and `defaultCostObject` has no unexpired cost budget, Core SHALL log a
warning on each config rebuild and report `dial_budget_personal_missing` as 1, and SHALL NOT refuse to start or to load the config.

#### Scenario: Mode off
- **WHEN** the mode is `off`
- **THEN** no warning is logged and the gauge is 0

#### Scenario: No personal budget
- **WHEN** the mode is `shadow` or `enforce` and only other cost objects have budgets
- **THEN** the gauge is 1

#### Scenario: Personal budget present
- **WHEN** the default cost object has an unexpired cost budget
- **THEN** the gauge is 0

#### Scenario: Personal budget expired
- **WHEN** the only budget of the default cost object has expired
- **THEN** the gauge is 1

### Requirement: Shadow rejections name the user
In `shadow` mode a call that `enforce` would reject SHALL be logged with its reason, user, cost object and model. For
a key caller the log SHALL name the key id in place of the user.

#### Scenario: Would-be rejection
- **WHEN** a JWT caller has no budget that can pay in `shadow` mode
- **THEN** the call succeeds and an INFO line names the user, the cost object and the model

#### Scenario: Would-be rejection of a key
- **WHEN** the bound budget of key `keys/platform/imf-app` is used up in `shadow` mode
- **THEN** the call succeeds and an INFO line names `keys/platform/imf-app`, the cost object and the model

### Requirement: Coding client routes charge the budget
When `spendingLimits.mode` is `shadow` or `enforce`, a JWT caller's call to a model through `POST /anthropic/v1/messages`, `POST /openai/v1/responses` or `POST /openai/responses` SHALL be charged in full to the counter of the budget that pays for it, as calls on the other model routes are. The role cost record SHALL still be charged too.

#### Scenario: Enforce mode
- **WHEN** a caller with one budget in their cost object sends a Messages request that costs $0.50
- **THEN** the budget's `day.used` and `month.used` in `GET /v1/user/usage` grow by $0.50

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and the same caller sends a Responses request that costs $0.50
- **THEN** the budget's `day.used` grows by $0.50 and the role `dayCostStats.used` grows by $0.50 too

#### Scenario: Fall-through to the next budget
- **WHEN** the first budget that covers the model is exhausted and the second has room
- **THEN** the call's cost is charged to the second budget only

#### Scenario: Translated deployment
- **WHEN** a caller sends a Responses request to a translated deployment
- **THEN** the outer request charges no budget counter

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

### Requirement: Policy per shapes
A budget policy's `per` SHALL be one of `["subject"]`, `[]`, `["object"]` or `["subject", "object"]`, given in that
order. Core SHALL refuse any other value, a repeated element and an unknown element with `422`, and SHALL write
nothing. A policy without `per` SHALL still be refused as before.

#### Scenario: Pool accepted
- **WHEN** an admin writes a budget policy with `"per": []`
- **THEN** Core answers `200` and `GET` of the policy returns `"per": []`

#### Scenario: Object shapes accepted
- **WHEN** an admin writes a budget policy with `"per": ["object"]`, and another with `"per": ["subject", "object"]`
- **THEN** Core answers `200` for both

#### Scenario: Unsupported shape
- **WHEN** an admin writes a budget policy with `"per": ["object", "subject"]`, `["subject", "subject"]` or
  `["project"]`
- **THEN** Core answers `422` with a message naming the four allowed shapes

#### Scenario: Missing per
- **WHEN** an admin writes a budget policy without `per`
- **THEN** Core answers `422` with `per is required`

### Requirement: Counter rows follow the per shape
Core SHALL keep the spend of a budget instance in rows `<costObject>/budgets/<instance>/<per-key>[/<object>]/<model>/costs`.
The per-key is the subject for `["subject"]` and `["subject", "object"]`, and `_` otherwise. The matched object folder is
present for `["object"]` and `["subject", "object"]` only. A subject id equal to `_` SHALL NOT share a row with the
pool, and the rows of `["subject"]` SHALL keep the path they have today.

#### Scenario: Subject shape unchanged
- **WHEN** a caller with a `["subject"]` budget is charged for a call to model `m`
- **THEN** the row is at `<costObject>/budgets/<instance>/<subject>/m/costs`, as before this change

#### Scenario: Pool row
- **WHEN** a caller with a `[]` budget is charged for a call to model `m`
- **THEN** the row is at `<costObject>/budgets/<instance>/_/m/costs`

#### Scenario: Object row
- **WHEN** a caller with a `["object"]` budget calls `strong`, which reaches model `m`, and the budget's object is
  `@tiers`, a package holding `strong`
- **THEN** the row is at `<costObject>/budgets/<instance>/_/strong/m/costs`

#### Scenario: Subject and object row
- **WHEN** the same caller has a `["subject", "object"]` budget
- **THEN** the row is at `<costObject>/budgets/<instance>/<subject>/strong/m/costs`

#### Scenario: Subject called underscore
- **WHEN** a caller whose subject id is `_` is charged to a `["subject"]` budget, and another caller is charged to
  a `[]` budget of the same cost object
- **THEN** they do not share a row

### Requirement: The check counts the slice the caller draws on
Before a call Core SHALL compare the budget's `cost` with the spend of one slice: every row under the per-key
folder for `["subject"]` and `[]`, whatever the model, and only the matched object's rows under it for the object
shapes. A window that sets an amount and has reached it uses the slice up. A charge SHALL be added in full to the
payer's slice, even when it takes the slice over its amount.

#### Scenario: Pool shared by two callers
- **WHEN** two callers match a `[]` budget of $1 per day, and the first caller's calls have spent the $1
- **THEN** the second caller's next call is refused as `budget_exhausted`, and both callers' stats show the same
  `used`

#### Scenario: Pool drawn by everyone who indicates it
- **WHEN** two callers each send `X-DIAL-BUDGET` naming the same `[]` budget and each call costs $0.40
- **THEN** both charge the one row of the model, and the pool's `day.used` is $0.80

#### Scenario: Amount per object
- **WHEN** a `["object"]` budget of `@tiers` = `["strong", "medium"]` has $300 per month, $300 are spent through
  `strong`, and the router picks different models over the month
- **THEN** a call through `strong` is refused as `budget_exhausted` and a call through `medium` is paid

#### Scenario: Object slices ignore the model
- **WHEN** `strong` has reached `m` on one call and `m2` on another
- **THEN** both calls count in the `strong` slice

#### Scenario: Per user and per object
- **WHEN** a `["subject", "object"]` budget is shared by Alice and Bob, and Alice has used up her `strong` slice
- **THEN** Alice's call through `strong` is refused, and Bob's call through `strong` and Alice's through `medium`
  are paid

#### Scenario: Overshoot
- **WHEN** a call takes a slice from $299 to $301 of $300
- **THEN** the charge is added in full and the next call through that object is refused

#### Scenario: Subject shape
- **WHEN** a `["subject"]` budget covers two models and a caller spends on both
- **THEN** both models' rows count toward the caller's one amount, as before this change

### Requirement: Sweep of object-shape rows
The sweep SHALL treat a row of the object shapes, which has six folders above the row, as it treats a row of the
other shapes: delete it only when both windows have closed and no assignment and no self-applying policy is stored
for its budget instance.

#### Scenario: Closed object row of a withdrawn budget
- **WHEN** no assignment exists for a budget instance and both windows of its `<subject>/<object>/<model>` row have
  closed
- **THEN** the row is removed by the next sweep that reaches it

#### Scenario: Open object row
- **WHEN** the month window of an object-shape row has not closed
- **THEN** the row is kept

### Requirement: A key's counter rows
For the key `keys/platform/<name>`, the per-key folder of the counter rows of `["subject"]` and
`["subject", "object"]` budgets SHALL be `key:<name>`, and the pool and object shapes SHALL use `_` as for users. A
JWT user's id SHALL NOT share a row with a key, even when it is spelled `key:<name>`.

#### Scenario: Subject-shape row of a bound key
- **WHEN** key `keys/platform/imf-app`, bound to a `["subject"]` policy in `IMF`, is charged for a call to model `m`
- **THEN** the row is at `IMF/budgets/key:imf-app/key:imf-app/m/costs`

#### Scenario: User spelled like a key
- **WHEN** a JWT user whose id is `key:imf-app` and key `keys/platform/imf-app` are charged to the same `["subject"]`
  budget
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
