# budget-counters Specification Delta

## ADDED Requirements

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
