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

### Requirement: Cap policy
Core SHALL accept a policy with `kind: "cap"`. A cap SHALL have `quantity` `cost`, an `object`, a `per` of one of the
four shapes of a budget, and a `cost` that sets an amount for at least one window, and SHALL NOT have a `priority`.
Core SHALL refuse a cap with `quantity` `tokens` or `requests` and a cap with a `priority` with `422`, and SHALL write
nothing. The `kind` of a stored policy SHALL NOT change: a write that would change it
answers `422`.

#### Scenario: Cap accepted
- **WHEN** an admin writes a policy with `kind` `cap`, `quantity` `cost`, `object` `["strong"]`, `per` `["subject"]`,
  `cost` `{"month": 500}` and no `priority`
- **THEN** Core answers `200` and `GET` of the policy returns it without a `priority`

#### Scenario: Token cap refused
- **WHEN** an admin writes a cap with `quantity` `tokens`
- **THEN** Core answers `422` and writes nothing

#### Scenario: Cap with a priority
- **WHEN** an admin writes a cap with `priority` `10`
- **THEN** Core answers `422` with a message that a cap has no priority

#### Scenario: Kind changed
- **WHEN** a policy stored as a budget is written again with `kind` `cap`
- **THEN** Core answers `422` and the stored policy is unchanged

### Requirement: Attached cap
An assignment of a cap policy MAY carry `attachedTo`, `<costObject>/<id>`, the id of a budget instance in the
assignment's own cost object. Core SHALL refuse with `422`, and write nothing, an `attachedTo` that is not two valid
path elements, that names another cost object, that names no stored budget instance, or that is on an assignment of a
budget policy, and `attachedTo` on a policy.

#### Scenario: Cap attached to a project budget
- **WHEN** an admin writes the assignment `IMF/opus-cap` of the cap policy `opus-500` with
  `attachedTo` `IMF/imf-eng-1000`, the assignment of a budget policy
- **THEN** Core answers `200` and `GET` of the assignment returns `attachedTo`

#### Scenario: Host missing
- **WHEN** the same assignment names `IMF/nope`
- **THEN** Core answers `422` naming `IMF/nope` and writes nothing

#### Scenario: Host in another cost object
- **WHEN** the assignment `IMF/opus-cap` names `EDU/e1`
- **THEN** Core answers `422` and writes nothing

#### Scenario: Attached to a cap
- **WHEN** an assignment names another cap's assignment as its host
- **THEN** Core answers `422` and writes nothing

#### Scenario: attachedTo on a budget assignment
- **WHEN** an assignment of a budget policy carries `attachedTo`
- **THEN** Core answers `422` and writes nothing

#### Scenario: attachedTo on a policy
- **WHEN** an admin writes a policy with `attachedTo`
- **THEN** Core answers `422` and writes nothing

### Requirement: Host of an attached cap is kept
Core SHALL answer `409` to the deletion of an assignment or of a self-applying policy that is the host of an attached
cap, naming one such cap, and SHALL keep the host.

#### Scenario: Host deleted
- **WHEN** an admin deletes `IMF/imf-eng-1000`, the host of `IMF/opus-cap`
- **THEN** Core answers `409` naming `IMF/opus-cap`, and the host is still stored

#### Scenario: Cap deleted, then host
- **WHEN** an admin deletes `IMF/opus-cap` and then `IMF/imf-eng-1000`
- **THEN** both answer `204`

### Requirement: Standalone cap
A cap policy that pins its subject SHALL apply by itself: in the folder of its `costObject` when it has one, in no
folder when it has none. Any other cap policy SHALL be bound by assignments without `attachedTo`, which pin what the
policy leaves open as for a budget. Core SHALL refuse with `422` an assignment of a cap policy that applies by itself.

#### Scenario: Company-wide cap
- **WHEN** an admin writes the policy `company-day` with `kind` `cap`, no `costObject`, `subject`
  `[{"source": "sub", "function": "TRUE"}]`, `object` `"*"`, `per` `[]` and `cost` `{"day": 20000}`
- **THEN** Core answers `200` and the cap applies without an assignment

#### Scenario: Cap of one cost object
- **WHEN** an admin writes `IMF/imf-ceiling` with `kind` `cap`, `costObject` `IMF` and a pinned subject
- **THEN** Core answers `200`; the same policy at the path `imf-ceiling` answers `422`

#### Scenario: Assignment-bound cap
- **WHEN** an admin writes a cap policy with no `subject` and no `costObject`, and the assignment `IMF/ceiling-eng`
  pins both
- **THEN** Core answers `200` for the assignment, and answers `422` when the assignment pins neither

#### Scenario: Assignment of a self-applying cap
- **WHEN** an admin writes the assignment `IMF/x` of the policy `company-day`, which pins its subject
- **THEN** Core answers `422` and writes nothing

### Requirement: Name caps is reserved
Core SHALL refuse with `422` a policy or an assignment in a folder named `caps`, and a `costObject` named `caps`.

#### Scenario: Reserved name
- **WHEN** an admin writes the assignment `caps/x`
- **THEN** Core answers `422` and writes nothing

### Requirement: Cap counter rows
Core SHALL keep the spend of a cap in one row per slice, under `platform/limits`, in the layouts of the scenarios.
`<per-key>` and `<object>` follow the cap's `per` as they do for a budget, with no model folder. A subject whose id is
`caps` SHALL NOT share a row with the caps of a budget instance, as a subject `_` does not share the pool's.

#### Scenario: Attached cap row
- **WHEN** a call through `strong` is charged to a per-user cap `IMF/opus-cap` attached to `IMF/imf-eng-1000`
- **THEN** the row is at `<costObject>/budgets/imf-eng-1000/caps/opus-cap/<subject>/costs`, with `IMF` as the cost object

#### Scenario: Cost object cap row
- **WHEN** a call is charged to a `["object"]` cap `IMF/imf-ceiling` and the matched object is `strong`
- **THEN** the row is at `IMF/caps/imf-ceiling/_/strong/costs`

#### Scenario: Cost-object-free cap row
- **WHEN** a call is charged to the pool cap `company-day`
- **THEN** the row is at `caps/company-day/_/costs`

#### Scenario: Subject called caps
- **WHEN** a caller whose subject id is `caps` is charged to a per-user budget with an attached cap
- **THEN** the budget's rows and the cap's rows stay apart

### Requirement: Cap effective for a call
A cap SHALL be effective for a call when its subject matches the caller, whatever the source of the cost object,
it is not expired, and its `object` covers the call by the coverage chain. A `TRUE` rule SHALL reach every caller, an
API key included. An attached cap SHALL also need its host to be the payer being checked, and a standalone cap with a
`costObject` the call's effective cost object to be that cost object. The matched object follows the chain, as for a budget.

#### Scenario: TRUE subject through a header cost object
- **WHEN** the identity provider sets no `costObjectPath`, a cap of cost object `IMF` has subject `TRUE`, and a caller
  sends `X-DIAL-COST-OBJECT: IMF` with a chat completion
- **THEN** the call counts against the cap

#### Scenario: Ceiling counts a key's call
- **WHEN** a standalone cap of cost object `IMF` has subject `TRUE`, and a key bound to a budget of `IMF` calls a model
  the cap covers
- **THEN** the call counts against the cap, and is refused with `cap_exhausted` once the cap has no room

#### Scenario: Cap with a claim rule and a key
- **WHEN** a cap's subject is `sub` `EQUAL` `alice`, and a key calls a model the cap covers
- **THEN** the call does not count against the cap

#### Scenario: Cap on another cost object
- **WHEN** a cap's `costObject` is `IMF` and the call's effective cost object is `EDU`
- **THEN** the call is not counted against it

#### Scenario: Cap on a routing-target alias
- **WHEN** a cap has `object` `["claude-opus-vertex"]` and a caller calls `strong`, which reaches that alias, and
  another caller calls model `m` directly
- **THEN** only the first call counts against the cap

#### Scenario: Expired cap
- **WHEN** the assignment of a cap has expired
- **THEN** it counts no call and refuses none

### Requirement: Cap check and charge
Before a call, Core SHALL compare a cap's `cost` with the spend of the slice the call falls in, a window that sets an
amount and has reached it using the slice up, and SHALL count the call against the cap only when a budget pays for it.
After a call a budget paid for, Core SHALL add the call's cost in full to the slice of every cap that was effective at
the check, besides charging the payer. A call that no budget pays SHALL charge no cap.

#### Scenario: Attached cap charged with its host
- **WHEN** a call through `strong` costs $0.50, is paid by `IMF/imf-eng-1000`, and a cap attached to it covers `strong`
- **THEN** the host's and the cap's rows each grow by $0.50

#### Scenario: Cap does not cover the call
- **WHEN** the same cap covers `strong` only and a call through `medium` costs $0.50 and is paid by the host
- **THEN** the host's row grows by $0.50 and the cap's row is unchanged

#### Scenario: No budget pays
- **WHEN** `spendingLimits.mode` is `shadow` and a call that no budget pays costs $0.50
- **THEN** no cap row grows

#### Scenario: Overshoot
- **WHEN** a call takes a cap's slice from $499 to $501 of $500
- **THEN** the cost is added in full and the next call the cap covers is refused

### Requirement: Sweep of cap rows
The sweep SHALL remove a cap row when both windows have closed and the cap no longer exists: its assignment or
self-applying policy is not stored, or, for an attached cap, its host is not stored. The sweep SHALL NOT remove a row
whose cap exists, and SHALL NOT touch a budget row.

#### Scenario: Closed row of a deleted cap
- **WHEN** an attached cap's assignment is deleted and both windows of its row have closed
- **THEN** the next sweep that reaches the row removes it

#### Scenario: Row of a live cap
- **WHEN** both windows of a row have closed and the cap's assignment is stored
- **THEN** the row is kept

#### Scenario: Budget rows beside cap rows
- **WHEN** a budget with an attached cap is stored and the windows of its rows have closed
- **THEN** the sweep removes neither the budget's rows nor the cap's rows
