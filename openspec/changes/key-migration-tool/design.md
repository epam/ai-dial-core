# Design

## Context

Today an API key's spend is capped by the role `costLimit`: the rate limiter reads the key's roles, takes the largest
limit per window, and charges a per-project record. The spending-limits change this tool depends on (#2369) makes every
key a budget subject: a key is bound by a `budget` field on its record, Core derives the assignment from it, and the
bound budget is the key's only payer. In `shadow` a config rebuild logs the keys bound to no budget; in `enforce` Core
refuses to start while any key is unbound, so a deployment must bind every key before the switch. Binding by hand is
one policy write and one key write per key, plus a counter copy that keeps this period's spend; at hundreds of keys
that is error-prone. File-config keys widen the work: the key listing shows only blob keys, and a file key reaches the
key API only through the file-migration endpoint, because a write carrying its secret is refused while the file still
declares it. The work is operator work; the tool built here is the operator's pair of hands.

```mermaid
sequenceDiagram
    participant O as Operator
    participant T as Migration tool
    participant C as Core admin API
    O->>T: plan (base URL, file config)
    T->>C: list keys, read keys, roles, policies
    C-->>T: records, never a secret
    T-->>O: plan file (a proposal per key)
    O->>T: apply (the reviewed plan)
    T->>C: check each entry against live state
    T->>C: PUT each policy
    T->>C: move the file keys (migrate endpoint)
    T->>C: PUT each key (record, budget, counters)
    T-->>O: summary, the run report, the unbound-key report
```

## Decisions

### D1. A standard-library Python package run as `python -m tools.key_budget_migration`, with two commands: `plan` and `apply`
Python 3 (3.10 or later) with only the standard library — `urllib.request`, `json`, `argparse` — because an operator
runs this on a deployment host or a laptop, and `pip install` before a maintenance window is its own failure mode. A
package (`__init__.py`, `__main__.py`, `api.py`, `cli.py`, `plan.py`, `apply.py`, `tests/`) rather than one script, so the plan
and apply logic are unit-tested against a stub HTTP server.
**Rejected: a pip-installable package with `requests`** - a dependency and an install step for no capability the
standard library lacks.
**Rejected: one self-contained script** - the plan and apply halves do not fit one testable file.

### D2. The plan file is the reviewed artifact; `apply` performs only the transitions the plan describes and refuses entries that drifted
`plan` records, per key, what it observed: the key's whole readable record — project, roles, existing binding and the
other writable fields (D12) — and whether the proposed policy path already holds a policy: the observation the create
rule of D4 runs on, since the tool never writes a policy at a path it did not observe empty. `apply` re-reads the same
records: the key reads for API-managed keys, the supplied file config for file keys. When the live state no longer
matches the plan's observation — the binding changed, the project or roles changed, the policy path was taken or its
content moved — that entry is refused with "re-run plan", never improvised. This is the issue's "refuses keys that no
longer match it (changed secret, taken id)": the tool never writes a secret at all (the binding write preserves the
stored one), so drift is caught by what can be observed, and the file-key move is secret-checked server-side (D9).
**Rejected: `apply` recomputing proposals from live state** - it would bypass the review the two-phase design exists
for.
**Rejected: no precondition checks** - a key whose roles changed since the plan would get amounts derived from roles
it no longer holds.

**Amendment from PR review — a move key-write checks identity, not existence.** A file key's write is guarded by a
re-read of the key at the resolved name immediately before the `PUT` — not only by the pre-write pass — and the entry
is bound only where the key the migrate call landed is the key the plan observed there. (A `bind` entry has no such
immediate re-read: its name is already occupied by a same-identity occupant at plan time, migrate's collision guard
never lands a second key on an occupied name, and the body is the echoed observed record — the pre-write pass is the
whole of its check.) Existence at the derived name is not identity: a key that
takes the name between the migrate call and the bind would otherwise be overwritten wholesale, its project, roles and
budget replaced by the file key's. A key of another identity at the
name, and a name that cannot be resolved at write time, both fail that entry — with the identity-mismatch reason and
the runbook's hand-path reason respectively; the residual race
between the read and the write is sub-second and the runbook closes it with a change-freeze on key management across
the plan→apply window. `apply`'s own identity-matched bind remains the only write at that name.

**Amendment from PR review — the migrate rows are consumed per row, and `skipped` is the identity check's case.** The
rows are correlated to the plan's pending `move` entries by the resolved name in the row's `resourceUrl` (which Core
percent-encodes, so the tool decodes it before comparing) and scoped to those entries only. A row Core **failed**
(the derived name collides with a different secret), a row carrying any other unknown status, and a missing row all
fail that entry. A row Core **skipped** — which for keys means exactly one thing, the secret already lives in *some*
blob key, possibly under an unrelated name (`ConfigFileMigrateController.collectKeys`: idempotency there is
secret-based, and the row is not echoed with any file-side identity) — is **not** itself a failure: it is the very
case the write-time identity check exists to adjudicate, and failing it here would refuse the moved-but-unbound
re-run the tool is for. So a skipped row is left to that check, which fails the entry when the derived name is empty
(the secret lives under an unrelated name — the runbook's hand path) and when the occupant is of another identity,
and binds when the occupant is the plan-observed key itself. The row's `resourceUrl` names the *derived* id, not
where the secret actually lives, so the check — not the row — is what decides.

### D3. Discovery: blob keys from the metadata listing and key reads; file keys from an operator-supplied config file; roles from the role API with the file as fallback
Blob keys: `GET /v1/metadata/keys/platform/` with `recursive=true` and `limit`, following the response's `nextToken`
with the `token` query parameter, then `GET /v1/keys/platform/<name>` per key (project, roles, binding and the other
readable fields; the secret and the `id` are write-only and never returned). File keys: `plan --file-config <path>`
parses the `keys` map of the deployment's `aidial.config.json` (secret → record); the admin file-view endpoint denies
the `keys` type to every caller, so the operator's file is the only source. `apply` takes the same `--file-config`
whenever it is given — not only when the plan holds file entries — so the closing unbound report can enumerate file
keys added since `plan` (D11); it re-reads the file as the drift check for the plan's file entries (D2). After the
move, the migrated entries are dropped from that same config — a prerequisite of the `enforce` switch on a Core
before #2464, and a recommendation on a Core carrying it (Migration Plan, Risks): a pre-#2464 Core that still
declares them does not start in `enforce`. Roles:
`GET /v1/roles/platform/<name>`, then the supplied file config, then `GET /v1/admin/config/file/roles/<name>` — blob
first because a role edited through the API wins the merge.
**Rejected: discovering file keys through Core's API** - would need a Core change (the surface is closed by design);
flagged as a follow-up, not widened into this change.
**Rejected: requiring the file config at `plan` time** - a deployment with no file keys should not have to produce a
file; the plan says so when it is missing, and names no file keys.

### D4. One subject-less policy per key at the readable default path `<costObject>/key-<key-name>`, with `kind` `"budget"`, `quantity` `"cost"`, `priority` 100, `object` `"*"`, `per` `["subject"]` — the pair shape the panel's key Budget tab creates; the path is a default, never an invariant, and a taken path is never overwritten
Every budget is a pair: one policy that carries the money, and one subject-carrying counterpart. For a user budget the
counterpart is the stored assignment (its subject is the claims); for a key budget it is the binding — Core derives the
assignment `key EQUAL <id>` from the key's `budget` field (`CostObjectIndex.deriveAssignment`). Same structure, one
half stored and the other derived. The symmetry is at the entity and UX level, not storage: a key's subject-carrying
half is never a record — there is no `policy_assignments/<costObject>/key:...` row to find, only the in-memory
assignment each rebuild derives — so nobody hunts for one. That is the model the admin panel manages budgets by: its
policy-assignment surface creates the pair in one save (epam/ai-dial-admin-frontend, change
`2026-12-02-rework-policy-assignment-ui`, #5750), and the key's Budget tab is being reworked to the same shape — it
creates a policy and binds it in one save and holds no control that picks an existing assignment — superseding the
shipped select-based tab (epam/ai-dial-admin-frontend, change `2026-12-03-platform-key-budget-binding`, #5763). One
requirement on that tab belongs to the panel side, recorded here so it is not lost: a key that is already bound — by
this migration or by hand — opens its Budget tab on the policy `budget.policy` resolves and edits that policy in
place, adopting it, never minting a second; with per-key policies the tab's copy-on-write check always answers "edit
in place" (the policy serves exactly this key), which is the cleanest case. That rule is the panel's to build (a
flagged follow-up, Risks), not this tool's behavior. The tool mints exactly the shape that tab creates: one policy
per key plus the binding, which is also what the issue's "one budget policy per key" asks for; "find an existing policy
to reuse" collapses into create-with-collision-check.
The path: a policy in a cost object's folder binds that cost object, and a top-level one binds any
(`CostObjectIndex.resolveBindingProblem` checks the folder only when the policy path has one); `PolicyService.describe`
allows at most one folder level, so the key's cost object is the natural home, and the `key-` prefix keeps the generated
policies apart from the ones admins name by hand. The name is a readable default — human forensics, greppability —
never an invariant: the path is stored data on the key (`budget.policy`), nothing reconstructs a policy reference from
a name, and the counter instance derives from the key's own name (`<costObject>/key:<name>`,
`CostObjectIndex.resolveKeyInstanceId`), not the policy's. One hard rule: the tool never writes a policy at a path it
did not observe empty. `PUT /v1/policies/...` is an upsert (`PolicyService.putPolicy` replaces whatever the path holds),
so a blind write onto a taken path silently moves another budget's amounts; create is check-then-put against the plan's
observation (D2, D12), and a taken path is a review decision — the entry is `unproposed` with the reason, or the
operator picks another path in review — never an overwrite.
The body states `kind: "budget"` and `quantity: "cost"` — `validatePolicy` requires both, and the binding
refuses a policy of any other kind or quantity. The decisive ground for one policy per key is that the per-key shape
has no naming dependency; its simplicity is secondary. The policy path is derived from the key (`<costObject>/key-<name>`,
or `key-<hash>` for an id-less file key — D14), deterministic and collision-checked, and never looked up by convention:
the binding stores the path as data (`budget.policy`), and nothing resolves a policy from a name. Any grouping
reintroduces convention-as-search — with no policy-search API in Core, a reuse step must find the group's policy by a
name that encodes its semantics, the naming convention this design rejects below. Beyond that ground, per-key also
keeps every key's ceiling independently adjustable, and matches what the key's Budget tab will show: that key's policy
and nothing else. The fixed priority is recorded in
the plan and editable there.
A tie with an existing budget of the cost object is not refused at this write: Core checks ties only on assignment
writes, self-applying policy writes and package edits, and a subject-less policy is never self-applying. The accepted
tie is harmless while the policy serves only key bindings — a bound key's budget is its only payer
(`BudgetEnforcer.resolveBound`), and the binding's instance (subject `key EQUAL <id>`) is matched by no other caller;
a later assignment of the same policy runs Core's tie check at its own write. No `displayName`: no surface shows a
label for a key's budget.
**Rejected: one shared policy per project or role** - adjusting one key would move every key's ceiling, and the
acceptance criteria ask for a proposal per key.
**Rejected: tier dedupe — one shared policy per amount, every key with that ceiling bound to it** - the product answers
policy proliferation with visibility at the point of management (the key's Budget tab shows the key's policy), not with
minimization; sharing couples every key's ceiling to one record, and the re-migration to the next milestone (Risks)
would have to untangle the sharing graph.
**Rejected: per-(cost object, limit) bucketing — find-or-create one policy per distinct (cost object, composite ceiling)
in the cost object's folder, bind every key of that bucket to it** - it reintroduces convention-as-search (the
find-or-create step locates its bucket by a name that encodes the ceiling, and Core has no policy-search API to do it
by query); the sharing is provisional — the panel's copy-on-write splits a shared policy back to per-key on the first
key-budget edit, so the grouping partly unwinds before the next milestone arrives; and it pre-shapes the corpus only
where the next milestone consolidates regardless — a deployment whose keys are managed by a dedicated key-management
service, with global folderless per-amount tiers, must have those tiers split per cost object at that milestone no
matter what, so that deployment is special-cased either way: its migration is left as-is for its shipping deadlines,
and its next-milestone migration is a special case by construction.
**Rejected: global per-amount tiers — one policy per distinct ceiling at the root, every key of that amount bound to it,
the shape a deployment whose keys are managed by a dedicated key-management service uses** - the same convention-as-search and provisional sharing as
bucketing, and not per cost object; not this migration's shape.
**Rejected: reuse a policy another key already uses, found in the policies listing** - Core has no usages surface
(which keys a policy serves is not readable in one call — a flagged follow-up), and reuse couples ceilings invisibly;
the tool mints the shape the panel mints, and the plan's observed-policy check is the collision check.
**Rejected: a top-level policy name (no folder)** - it binds any cost object, but scatters key budgets over the root
namespace and loses the cost-object grouping.
**Rejected: encode the policy's fields in its name so a policy can be found by name** - the binding carries the path as
stored data; Core's missing policy-search API is a flagged gap (a filter surface), not a naming problem, and a
convention that encodes semantics into names is exactly what the next milestone's re-migration must not depend on.
**Rejected: a `displayName`** - the budget stats endpoints show entries to the users who hold a budget; a key's
binding reaches no user.
**Rejected: `plan` detects ties itself and shifts the priority** - the runtime makes the tie harmless for this
mechanism, so a cost object's assignment listings plus a re-implementation of Core's subject-overlap rule would buy no
safety; the priority stays a plain plan field the review can move.
**Amendment from PR review — a key name that is not one path element fails that one entry.** The policy path is
`<costObject>/key-<name>`, so the key's own name must be a valid element too, or the plan would name a path `apply`
refuses — as a whole-plan `PlanError`, not the one failed entry failure isolation asks for. Such a key is `unproposed`
with that reason, exactly as an invalid project is (D7).

### D5. The proposed policy pins no subject; the key's `budget` binding is the `key EQUAL` rule
The issue says the policy's "subject rule is `key` `EQUAL` the key id". The code says otherwise: a stored `key` rule
is refused everywhere, and a policy that pins any subject cannot be bound — the key write gets 422. The binding
itself derives the assignment whose subject is `key EQUAL <key id>`, which is what the issue's parenthetical points
at. So the plan's policy has no `subject` field at all, and the binding on the key completes the rule.
**Rejected: write the `key EQUAL` rule into the policy** - Core refuses the binding with 422 ("pins a subject"), and
refuses the policy write with 422 ("a subject rule on 'key' is not allowed").

### D6. Amounts come from the composite limit of all the key's roles, exactly as the rate limiter computes it; `day` and `month` map, `minute` and `week` are dropped with a warning
A key may hold several roles. Core caps it by the largest amount per window across its roles, falling back to the
`default` role when none of them sets one; a window at the unlimited sentinel is no limit. The plan computes the same
composite, so the proposal states the ceiling the key actually has today. The mapped policy sets `cost.day` and
`cost.month` from the composite's `day` and `month`; budgets have no `minute` or `week` window, so those are dropped,
named per key in the plan's warnings. A key whose composite `day` and `month` are both unlimited (or missing) has no
representable budget — a policy must set at least one window, greater than 0 (`PolicyAssignmentValidator.validateAmounts`)
— and is listed `unproposed` with that reason: no cost-limit role, or a zero or unlimited one, means the roles set no
ceiling the tool could state. Such a key is the operator's to resolve before `apply` — assign a limit, delete the key,
or exclude it — and the tool invents no amount for it; the `enforce` boot guard requires every key bound, so these keys
must be resolved for the deployment to reach `enforce` at all, which the runbook states as the cutover decision it is.
**Amendment from PR review — a zero `day` or `month` window makes the key `unproposed`, naming the window.** A budget
cannot state a zero window: Core refuses any policy amount that is not greater than 0
(`PolicyAssignmentValidator.validateAmounts`, `signum() <= 0`), so a role whose limit is `{day: 0, month: 500}` is
stating a hard block this model cannot represent. Dropping the zero window silently and proposing a month-only budget
would hand the key *more* headroom than it has today, which is the one direction a money-plane migration must never
move in, so the key is `unproposed` with a reason naming the window ("the day limit is zero: a budget cannot state a
zero window — disable or remove the key, or correct the roles' cost limit and re-run plan") rather than planned
month-only. A block is expressed operationally — disable or remove the key — not as a budget. (This is the review's
"warn or unpropose", answered `unproposed`: a warning would leave the operator with a plan that binds the key to more
headroom than it has, which the review's own framing calls the harm.)
**Rejected: warn and propose the remaining window** - the warning is not actionable at the point it matters and the
plan reads clean while stating a looser ceiling than the deployment enforces today.
**Rejected: propose a minimal positive amount as the block** - the tool invents no amount for a key (D6's own rule).
**Rejected: propose from one "role that limits the key"** - no single role limits a multi-role key; the composite is
what Core enforces today and what `enforce` replaces.
**Rejected: refuse any key that has a `minute` or `week` limit** - the day and month ceilings are still a faithful
budget, and the runbook says what was dropped.
**Rejected: fold `week` into `month`** - it would raise the key's monthly ceiling beyond what it has today.
**Rejected: a `--default-budget` knob that fills a default amount for keys with no ceiling** - a default would move a
key's ceiling from what the roles set to a number nobody reviewed; the operator's resolution is the reviewed path.

### D7. The binding's cost object is the key's `project`, checked to be one valid path element
The issue says the cost object comes from the key's project, and the binding validation requires one cost-object name
(a path element without `/` or `%`). A project outside that shape is listed unproposed with the reason, because Core
would refuse the binding (400).
**Rejected: the settings' `defaultCostObject`** - a key's spend belongs to its project's cost object, not to whichever
object the deployment defaults to.
**Rejected: derive the cost object from the key's role** - roles are shared across projects; the key's project is the
unit its cost records are kept per today.

### D8. `copyCounters` is a per-key field of the plan, set to true only for the sole key of its project
The counter copy raises the bound budget's rows to the key's role cost records, which are kept per project, not per
key: a project with several keys would give each key the whole project's spend. The plan sets `copyCounters: true`
only when the key is the only key — API-managed or file-config — of its project; otherwise false, with a warning
naming the project. The operator can flip it in review. The flag lives in the plan because it is a per-key decision
the review is for. The copy reads the role cost records only: spend that `shadow` already paid onto a roles-pinned
budget instance is charged to that instance's `key:<name>` row besides those records (`RateLimiter.increase` charges
the pre-call payer on top of the legacy writes), and the per-key figures on the paying instance's rows are not what
the copy reads — the copied figure is the role-record spend, the project's, shared by every key of the project. The
runbook says to run `plan`/`apply` before such spend accrues, or to know this.
**Rejected: a CLI flag on `apply`** - the choice differs per key; a global flag is the wrong shape.
**Rejected: default true for every key** - every key of a shared project would carry the project's whole spend.
**Rejected: default false for every key** - a sole key would silently lose this period's spend.

### D9. A file key moves by Core's own migrate endpoint, then binds by a key `PUT` that carries no secret; every file key is a first-class `move` entry, id or not
One key `PUT` carrying the file key's secret cannot work: while the file still declares the key,
`rejectDuplicateKeySecret` refuses every key `PUT` whose body has a `key` field, because the merged config's file
entry — keyed by the raw secret, its `Key.key` back-filled from that map key — always collides in
`isKeySecretTakenByAnotherKey`, which excludes only the candidate's own map key. So the move goes through the endpoint
the branch ships for exactly this: `POST /v1/admin/config/file/migrate` with `{"types": ["keys"]}`, called by `apply`
once when the plan holds file entries. The endpoint moves every file key server-side, as it is — the secret from the
file's map key, the whole record including a declared `budget`, named after the file key's `id` when it has one, else
the endpoint's hash-derived name (D14) — and removes the file shadow from its own validation scratch, so nothing
collides. The move is identity-preserving — the id-less key's new name is formula-derived, not chosen, and the plan
shows it (D14) — and carries no decision
the review needs to see; the binding — the reviewed part — follows per key as a `PUT` to `keys/platform/<name>` whose
body is the observed record plus the target `budget` and never a `key`: the update arm preserves the stored secret
(preserve-on-omit covers only omitted *encrypted* fields, and `key` is Key's only `@EncryptedField`, so the record
must be echoed whole — `secured` and `allowedIpAddressRanges` included, or a `budget`-only body would silently reset
them; D12), and short-circuits the duplicate-secret check. An id-bearing file key's `rejectForeignKeyId` check,
however, is *not* cleared by the migrate endpoint on the same write — see the two-pass correction below. The file still declares the key until the operator drops it — after the moves are done and before the `enforce`
switch (Migration Plan) — so there is no
window in which the secret authenticates nothing; until then the API's key stands for the file key, and the closing
report does not list a moved-and-bound file key as unbound (D11). A migrate skip surfaces at the bind: a key missing at the
expected name means the secret already lives under an unrelated blob name (the tool cannot see secrets), and the entry
fails with that reason and the runbook's hand path. A file key that already declares a `budget` is `already-bound`:
the endpoint carries the binding and `apply` writes nothing for it. An id-less file key is a first-class `move` entry,
exactly like one with an id: the endpoint names it (D14), the tool predicts that name, and the bind lands at it — no
`unproposed`, no whole-run refusal. The legacy baseline is that file keys have no id and never had one: the `id` is a
blob-plane attribute (`Key.id` — a blob key's path, back-filled on load, or a file key's own), assigned when a file key
crosses into the blob plane, and a key's human identity is its project and its owner, never a name. Core's own rule
that a file key *declaring a `budget` in the file* needs an `id` (`KeyValidator.validateFileKeyIds`) is untouched: the
tool never writes a `budget` into the file — it binds after the move, through the key `PUT` — so an id-less file key
never trips it.

**An id-bearing file key binds on the second pass, not the first (live e2e, in correction of the original single-pass
claim).** The bind `PUT` of a file key whose declared `id` a file entry still holds is refused `409` — `Key id
'keys/platform/<name>' is held by a key of the file config` (`KeyValidator.validateIdNotHeldByFileKey`) — until a full
config rebuild releases that `id` to the moved blob key (`MergedConfigStore.releaseFileKeyIdsHeldByBlobKeys`). The move
the tool's own `apply` triggers does not perform that release on the same write: `ConfigResourceController.handlePut`
runs `rejectForeignKeyId` → `rejectInvalidBinding`/`rejectInvalidCounterCopy` → `rejectDuplicateKeySecret` and only
*then* `applyEntityWrite` (and `copyKeyCounters`), so on the first bind the id check runs before the move's
partial-update swap, while the file entry still holds the `id` — and a partial-update swap never runs the
full-rebuild release pass in any case. No admin endpoint triggers a full rebuild (`rebuildNow` has no HTTP surface —
an import-only internal call; the other rebuild triggers are startup, the file-config reload, and per-entity replica
events), so the tool cannot make the release observable, and D10 rules out the tool polling for it inside a run. The
operator's path is therefore `apply` → rebuild → re-plan → `apply`: the first `apply` binds every id-less key and the
keys the API already owns, and marks each id-bearing file key `failed` with Core's verbatim 409 in the run report; a
full rebuild then releases the ids (the tool leaves the file entries in place for exactly this), and re-planning after
it makes those keys read as `bind` (their name is now occupied) and the second `apply` binds them. Re-planning is the
recovery path, and the same-plan re-apply is not a substitute for it: a second `apply` of the *same* plan does no harm
— every entry that is already at its target classifies `done` before the policy check, and nothing is written or
corrupted — but it binds nothing new, because the first pass wrote the policy at a path the plan had observed **empty**
(`observedPolicy: null`), and that written policy is drift against the plan's observation, so the entry dies at the
precondition with "re-run plan" instead of binding. The precondition stays strict deliberately (D2, D4: the plan is the
reviewed artifact and `apply` performs only what it describes); re-planning is cheap and is what the runbook carries,
and the first `apply`'s report is the operator's checklist of what remains.
*(Wording corrected by the validator's probe of the same-plan re-apply: the original "re-applying the same plan is also
safe" was wrong about its outcome — it is harmless, not productive.)*

**Rejected: keep the single-pass claim (the migrate endpoint's own rebuild releases the `id`)** - false live: the id
check precedes the release on the same write, and the release is a full-rebuild pass a partial-update swap does not
run, so the first bind always sees the file key still holding the `id` and 409s.
**Rejected: the tool triggers a rebuild between the migrate and the binds, so one `apply` binds everything** - Core has
no rebuild endpoint to call (an admin-surface gap), a file-config reload only covers the file plane, and a bound-key
release is a merged-rebuild pass; inventing the call would need a Core change out of this change's scope. The two-pass
sequence is the honest workflow until such a surface exists.
**Rejected: the `apply` run re-plans and re-applies internally until nothing is left to bind** - it would hide the
second pass behind an unbounded internal loop whose iteration count is a rebuild the tool cannot see complete, and it
would blur the review boundary (`apply` performs the reviewed plan, not a re-derived one — D2); the operator running
`apply` once more after the rebuild is the same work, visible.
**Rejected: one key `PUT` carrying the file key's secret and the binding** - Core refuses it with 409 while the file
declares the key (the duplicate-secret collision above); `KeyIdApiTest.testPutOverFileKeyIdIsRefused` shows the same
refusal on the id arm.
**Rejected: the operator drops the keys from the file and reloads before `apply`** - between the reload and the tool's
writes the secret authenticates nothing; the file stays intact until every key is moved and bound.
**Rejected: the runbook has the operator call the migrate endpoint by hand before `apply`** - the same sequence with a
manual step in the middle and nothing checking it ran; `apply` calls the endpoint and verifies each key afterwards.
**Rejected: require the operator to name every id-less file key before `apply` (add an `id` in the file)** - the old
refusal stood on the tool's inability to propose for a hash-derived name; with the formula mirrored (D14) it can, and
manual naming is infeasible at the corpus scale the tool exists for. A curated `id` stays optional hygiene for
readable names, per key, never a precondition — the trade it buys back is that a hash-named key is slightly worse to
triage in budget stats (D14).

### D10. `apply` writes each entry's policy, moves the file keys once, then writes each key; a failed entry never stops the run; a re-run is a no-op for what already landed
Per run: every entry's policy `PUT` first (the plan's content — a key write checks the binding against the stored
policy and gets 422 without it); then, when the plan holds file entries, the one call to the migrate endpoint (D9);
then each entry's key `PUT` — the observed record plus the target `budget`, never a secret — with
`?copyCounters=true` when the plan says. A refused or failed write — Core's 4xx with its message, a network error, a
key missing after the move — marks that entry failed and the run continues; every entry ends in one of four
outcomes — `bound`, `already-bound`, `skipped`, `failed` (D15) — the summary lists them all.
**Amendment from PR review — the migrate call fires only when a planned move is still pending.** The gate is
`any(action == "do" and entry.status == "move")`, not "the plan holds file entries": the endpoint moves *every* file
key server-side, so calling it on a finished plan would move keys the plan never described — ones added after the
plan, ones it marked `unproposed` — and break the no-op re-run promise this decision makes. An un-migrated leftover
re-classifies `do`+`move` on re-run, so the gate re-opens for exactly the planned keys and stays closed for the rest;
those are caught by the live unbound listing and by re-planning instead. (D9 must then say the migrate is not
idempotent-but-free: it is idempotent server-side, but it is not free — it acts on the whole corpus.)
The process exits **0** when every entry ended bound or `already-bound` and the closing unbound listing (D11) is
clean, **1** when any entry failed or the run itself failed, and **2** when no entry failed but `enforce` is not
proven safe — unbound keys remain from any population (`unproposed`, failed or skipped entries, keys added after the
plan, or a listing that could not be read). **1 wins over 2.** This is the operator contract, and the runbook scripts
against it: `0` is the only value that means the mode switch may proceed. Entries whose live state already equals the
plan's target are `already-bound` without a write, and `unproposed` entries are `skipped`, so re-running `plan` +
`apply` on a migrated deployment writes nothing. A
retry after a partial failure is safe — the policy `PUT` is an upsert, the key `PUT` preserves the stored secret, and
the counter copy raises, never adds — but its recovery path is **re-plan then re-apply**, not a second `apply` of the
same plan: the plan records the policy path as it observed it, and the first pass's policy write at a path the plan had
recorded **empty** is drift against that observation (D9's amendment). The same-plan re-apply is harmless and binds
nothing new. The run ends by writing the apply report (D15), after the closing unbound-key
listing (D11).
**Rejected: stop at the first failure** - it leaves a half-migrated deployment and no summary of what remains.
**Rejected: roll back applied entries on a later failure** - the admin API has no batch rollback, and a partial
binding state is exactly what a re-run repairs.
**Rejected: a rollback mode — a command that undoes applied entries** - the mode switch is the rollback, and the
operator owns it (back to `shadow` or `off`, Migration Plan): a bound key in a non-enforce mode is harmless — its
budget sits dormant and its calls work — and corrections are forward, not backward (re-`plan` re-derives, re-`apply`
rebinds, both idempotent). A rollback mode would add the one dangerous operation the tool deliberately lacks — a
delete path: deleting a bound key's policy withdraws the key (403 `no_budget`), so undo would need ordered,
identity-verified deletes — the very machinery the runbook assigns to whoever owns key lifecycle (Risks).

### D11. `apply` ends with the unbound-key report: the keys the boot guard would refuse `enforce` for
After the writes, `apply` lists the keys again and reports every key still bound to no budget, with the source of
each — on stdout and as the run report's closing section (D15). For blob keys that is the key read's `budget` field. For file keys the tool cannot see secrets, so it applies
the rule by outcome: a file key whose entry moved and bound (or was `already-bound`) is not reported; every other
file key the file still declares is reported. On a config that no longer declares the migrated keys — the clean
state the switch expects, and on a pre-#2464 Core its prerequisite (Migration Plan) — that is the set the `shadow`
rebuild warning logs and the `enforce` guard refuses for, seen without pod logs, and it is the go/no-go signal for
the mode switch. While the
file still declares a moved-and-bound key the tool stays silent on it; on a Core before #2464 the boot guard does not
(the guard's overlap skip never fires at rebuild — Risks), which is why the drop precedes the switch on such a Core;
on a Core carrying #2464 the guard's skip fires too, so the boot passes without the drop.
**Rejected: report every file key the file still declares** - a moved-and-bound file key would be wrongly listed as
unbound during the migration window; the moved key is bound, and its entry is dropped before the switch (Migration
Plan).
**Rejected: rely on the `shadow` log alone** - it is visible only to whoever reads the pods; the tool already holds
the data.

### D12. The plan is JSON, one entry per key, with statuses `bind`, `move`, `already-bound`, `unproposed`; hand edits touch only the target fields
An entry records: `keyId`, `source` (`api` or `file`), `name` — for an API key the listing's path element, for a file
key the declared `id`'s path element or, for an id-less key, the endpoint's derived hash name (D14), so the plan
always shows the resolved name a `move` lands under. `keyId` is the resolved canonical id in all cases —
`keys/platform/<name>` with the entry's resolved `name`, so an id-less file key's `keyId` is
`keys/platform/<derived hash name>` (D14). The entry also records the observed record — for an API key what the key read
returns (every field but the write-only `key` and `id` and the read-only GET envelope `name`/`status` that Core's
`projectItem` injects, which a key write cannot take back — E1), for a file key the file record without the secret — the
observed binding (or null), the observed policy at the proposed path (or null), and, for a file key, whether a blob
key already occupies `keys/platform/<name>`; for a proposal, the target: `policyPath`, `costObject`, `day`, `month`,
`priority`, `copyCounters`. `unproposed` entries carry a `reason`. For a file key the occupancy of the resolved name —
a declared id's path element or the derived hash name (D14) — decides the status:
the name free — `move` (the endpoint creates the key, then the bind); the name held by a key with the same project
and roles — `bind`, with a warning that the tool cannot see secrets and assumes the occupant is the key itself,
already moved; that occupant bound with the plan's target — `already-bound`; the name held by a key of another
project or roles — `unproposed`, "the name is taken by a different key". A blob key a file entry stands for — the
resolved name is occupied by a key of the file entry's own identity (the moved key itself) — is **not** also listed
as an `api` entry: the file entry's `name` is that same key, and the plan must not name one key twice (E3); the blob
key's identity (occupied with the same identity → `bind`/`already-bound`) is the file entry's status. A blob key at
the name of a *different* identity is a genuine collision, not a stand-in: the file entry is `unproposed` and the blob
key stays listed, still bindable on its own. A key that is bound through the API is
`already-bound` and never re-proposed — the tool migrates, it does not manage; an operator who wants a rebind edits
the entry's target by hand, and `apply` then performs it against the plan's observation. `apply` writes each key as
the observed record plus the target: a body of the `budget` alone would silently drop `secured` and
`allowedIpAddressRanges`, because the update arm preserves only omitted *encrypted* fields. A hand-edited `policyPath`
is re-checked for occupancy at `apply` — the create rule of D4 (never a write onto a path not observed empty) holds for
any path the plan names. `apply` validates the
file it is given (shape, unknown fields, amounts greater than 0, a valid policy path) and refuses the whole run on a
malformed plan.
**Amendment from PR review.** Three more refusals, all of them whole-run and all of them before the first write: an
amount that is not finite (JSON's lenient parser yields `NaN`/`Infinity`, and `NaN <= 0` is false, so without a
`math.isfinite` check such an amount validates here and reaches Core as an invalid body every entry then fails with a
400); a plan whose `baseUrl` differs from the live `--base-url`, unless the operator passes an explicit override flag —
a plan made against staging must not be applied to production just because the key records happen to match. And on a
`--dry-run` a would-be write is reported as its own outcome, `would-bind`, never `already-bound`: otherwise a dry-run
of an unmigrated deployment is indistinguishable from a migrated one and a write Core will refuse (the 409 on an
id-bearing file key) shows up clean.
**Amendment from PR review — the plan side rejects a non-finite limit too, and the writer refuses to overwrite.**
`apply`'s finiteness check would turn one mistyped `NaN` role limit in the file config into a whole-plan `PlanError`
at apply time, so `plan` rejects it first, on the entry that carries it: a non-finite `day`/`month` is not a ceiling the
tool can state, so it is warned per key and not carried (`_representable`), and a key with no finite window left is
`unproposed` — the same path a zero or unlimited window takes, never a crash and never a bare `NaN` in the plan
document. And `plan` refuses to overwrite an existing `--out` file unless `--force` is passed: the plan is the reviewed
artifact and hand edits to its target fields are the documented review workflow (D12), so a silent overwrite is the one
way to lose that work; the two-pass file-key sequence (D9) re-plans deliberately and passes `--force` for it.
**Rejected: YAML** - the standard library reads no YAML, and a JSON diff is the review workflow.
**Rejected: CSV** - the binding and the amounts do not fit a flat row.
**Rejected: a key body of the `budget` alone** - the merge preserves only omitted encrypted fields, so `secured` and
`allowedIpAddressRanges` would be lost with no error anywhere.

### D13. Credentials come from an environment variable; no secret or token ever reaches the plan file or the command line
`--base-url` (or `DIAL_MIGRATION_BASE_URL`) names Core. The token is read from `--token-env` (default
`DIAL_ADMIN_TOKEN`) and sent as `Authorization: Bearer <token>`; `--api-key-env` switches to the `api-key` header for
deployments that admit an admin API key. The plan file records ids, paths, amounts, reasons and the file records'
non-secret fields only: it is the artifact an operator attaches to a change ticket.
**Rejected: credentials as CLI values** - they land in shell history and process listings.
**Rejected: credentials in the plan file** - the plan is written to be shared; the file config's secrets it must read
are never copied into it.
**Amendment from PR review — a redirect is refused, never followed.** The credential is a header on every call, and
`urllib` re-sends request headers — `Authorization`/`api-key` among them — to a redirect target, cross-host ones
included, so a redirecting proxy or a mistyped `--base-url` would hand the admin token to a host the operator never
named. The client installs a redirect handler that refuses every 3xx, turning it into the `ApiError` the run already
reports; the base URL is the operator's to state, and a redirect is a misconfiguration to fix rather than to chase.
The same review pass closed the two ways a call could bypass that error mapping — `http.client.HTTPException`
(`IncompleteRead`, `BadStatusLine`, `RemoteDisconnected`) and a non-empty 2xx body that is not JSON (a proxy or login
page) are both `NetworkError`s, so they fail one entry instead of aborting the run mid-write with no report; an empty
2xx body stays legal. A body that is not *standard* JSON is treated the same way: `json.loads` parses the bare
`NaN`/`Infinity` literals by default, and a response carrying one is not Core answering any more than an HTML page is,
so the decode rejects it rather than letting a `float('nan')` flow on as a value. And a plain `http://` base URL —
which sends the credential in the clear — is warned about on every run (both commands), not refused: a lab or a
port-forward is a legitimate plain-HTTP target, but the operator should be told.

### D14. An id-less file key's blob name is the endpoint's hash name; the tool mirrors the formula, records the derived name in the plan, and verifies the key at that name at `apply`
The endpoint, not the tool, names an id-less file key: `collectKeys` takes the sha256 of the secret in hex, truncated
to `KEY_HASH_LENGTH` (12 characters), prefixed with `project.toLowerCase() + "-"` when the project is a valid name
(`ConfigPostProcessor.ENTITY_NAME_PATTERN`), else the bare hash; a key with an `id` keeps it. The name is, in
principle, readable from Core's API, so the mirror needs a reason: no surface delivers the name in a form the tool can
attach to a file entry. A Key row of the migrate response (`ConfigFileMigrateResult`: `kind`, `resourceUrl`, `key`,
`status`, `reason`) carries no file-side identity — `collectKeys` passes no file id in any branch (skip, collision
refusal, migrate), because a key's file-side identity is its raw secret, which the endpoint never echoes
(`ConfigFileMigrateApiTest` asserts `assertFalse(r.has("key"))` on migrated, skipped and failed rows alike; the record
is `@JsonInclude(NON_NULL)`, so the absent id is dropped, not nulled). In a real run the response is two blocks: the
inline rows (skips, collision refusals) land in collection order, and the migrated rows are appended after
`toApply.sort(DEPENDENCY_ORDER_COMPARATOR)`, in `applyEntries`' input order — which file entries went to which block
is knowable only from the secret. The row's `resourceUrl` (`keys/platform/<name>`, the percent-encoded canonical id)
is a correlation handle in itself only for a key with a declared `id`; for an id-less key it is the derived hash name
itself, matched only by computing the formula. The key listing returns metadata only — names, never bodies;
`Key.key` is write-only on every read, and project is not unique per key — so no listing row ties a name to a file
entry. A plan-time dry-run (`{"types": ["keys"], "dryRun": true}`) does return one row per file entry, each carrying
the derived name in `resourceUrl`, but its rows are matched to id-less entries only by position — an entry with a
declared `id` is correlatable without it, its row's `resourceUrl` being `keys/platform/<id path element>` — and the
order is an artifact of Core's merge of the deployment's `files` array (`FileConfigStore.loadConfig`), which the operator's single
`--file-config` copy does not reproduce by contract, and no test pins it (the endpoint's own tests locate rows by
`resourceUrl`, never by position). A positional mismatch maps one key's name onto another entry and the bind at that
name then succeeds — the silent mis-bind this decision exists to prevent; the dry-run would also put a
mutating-shaped POST inside a plan that otherwise only reads. So the tool
derives the expected name itself, with the endpoint's own formula — it holds the secret, the
file's map key, the one identity a file entry has that no other entry shares — records it as the entry's resolved name
in the plan (D12), and at `apply` verifies the key at exactly
that name once the migrate call returns. Core's own test derives the name the same way
(`ConfigFileMigrateApiTest.expectedKeyId` computes the formula and finds the row by `resourceUrl`): the derivation is
the endpoint's tested correlation mechanism, not a workaround for a missing one. This is a documented coupling: the tool re-states Core's formula in Python,
and if Core changes `KEY_HASH_LENGTH` or the prefix rule, the tool's prediction drifts — the drift surfaces as a
visible failed entry (the key exists, but not at the name the tool derived; the entry names the runbook's hand path),
never a silent mis-bind. The hash name is the accepted default for id-less keys: stable, collision-handled (the
endpoint refuses a genuine truncated-hash collision rather than overwriting the occupant), and human-invisible — a
key's human identity is its project and its owner, never a name; before the migration a key's "name" was its secret.
Curated ids stay optional hygiene, per key, for deployments that want readable names: mixed mode is fine — ids where
declared, endpoint-assigned hashes elsewhere — and the plan shows the resolved name per key either way, so the review
sees exactly what each key will be called. The trade: a hash-named key is slightly worse to triage in budget stats;
the curated `id` is the escape hatch.
**Rejected: read the names from Core at plan time — a keys dry-run, its rows matched to file entries by position** -
the order is an artifact of Core's merge of the deployment's `files` array, not of the operator's `--file-config`,
and no test pins it; a mismatch maps one key's name onto another entry and the bind at that name then lands — the
silent mis-bind the derivation from the secret prevents — and it puts a mutating-shaped POST inside a plan that
otherwise only reads.
**Rejected: learn the names from the key listing** - the listing returns metadata only, `Key.key` is write-only on
every read, and project is not unique per key: nothing ties a listing name to a file entry.
**Rejected: correlate migrate result rows to file keys without deriving the names** - a Key row carries no file-side
identity (its `key` field is absent — a key's file-side identity is its raw secret, never echoed), its position is
two-block — inline rows in collection order, migrated rows appended dependency-ordered — and tells nothing the tool
can map without the secret, and its `resourceUrl` names the migrated key's canonical id, which for an id-less key is
the derived hash name itself: matching a row to its file entry means computing that name, so the derivation is the
correlation, not a workaround for a missing one.
**Rejected: call the migrate endpoint and trust it, without verifying the derived name** - a skip ("already in blob")
or a collision refusal leaves no key at the name; the verification is what turns both into a failed entry with the
runbook's hand path instead of a bind that cannot land.

### D15. `apply` writes a run report beside the plan — the stdout summary persisted as secret-free JSON, every failure's message verbatim; a record, never a rollback journal
A migration is a money-plane change: a half-failed run must not live only in terminal scrollback, and the change
ticket gets an artifact, not a paste. So `apply` writes a report file at the end of the run — the persisted form of
the summary it prints: the same outcomes, the same counts, the same error strings. JSON, for the plan's own ground
(D12): the standard library writes it, and a diff is how it is read. The default path sits beside the plan it
executed — the plan's filename with `-report` before the extension (`key-migration-plan.json` →
`key-migration-plan-report.json`) — overridable with `--report-out`.
One object. The run context: a UTC ISO-8601 timestamp of the run's start, the tool's version (a package constant),
the base URL, the plan file's path and the sha256 hex digest of its bytes as `apply` read them — the tie to the exact
reviewed plan — a `dryRun` flag, and the counts. One row per plan entry: `keyId`, `source`, the resolved `name`, and
the outcome — `bound` (the run wrote the binding), `already-bound` (the live state already equalled the target, or
the plan entry was `already-bound` — D10), `skipped` (an `unproposed` entry, its reason carried), `failed`; a `bound`
row records the `policyPath`, `costObject` and `copyCounters` it landed with, and a `failed` row records the reason
verbatim — Core's message where Core refused, the tool's drift reason on a "re-run plan" refusal (D2), the network
error's text — the same string the summary prints, because the errors are the point of the record. Then the closing
unbound-key report (D11) as the report's last section — `unboundKeys`, with `unboundKeysStatus` (`"ok"`, or
`"unavailable"` when the closing listing or a per-key read failed, in which case the listing is explicitly
`unavailable` rather than an empty green set) — and the exit status. Secret-free by the plan's rule (D13): no
secret, token or file-config key material anywhere in it, so it is attachable wherever the plan is.
It is a report, not a rollback journal: it records what the run did and drives no undo — a rollback mode is
rejected (D10), the mode switch is the rollback — and what it adds to the plan is what happened, not what
reversal would take. A `--dry-run` run writes it too,
marked `dryRun`: the preconditions and the closing listing are that run's result. The report is written once, after
the closing unbound-key listing (D10); if the write itself fails, `apply` says so on stdout and exits 1 — the record
is the point, and the writes that landed stay landed.
**Rejected: stdout only, no report file** - a half-failed run is reconstructible only from scrollback, and the ticket
gets a paste.
**Rejected: a plain-text transcript of the summary** - not diffable and not machine-readable; the counts and per-key
rows are structured data.
**Rejected: append the run's outcome to the plan file** - the plan is the reviewed artifact; a mutated plan breaks
the digest tie and the review's object.
**Rejected: an append-only journal of writes with before-states, shaped to drive an undo** - a rollback enabler; a
rollback mode is rejected (D10), and the plan already records the observations an undo would need.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Moving keys onto budgets | by hand: a policy `PUT` and a key `PUT` per key, the counter copy easy to miss | `plan` proposes from the role limits, review, `apply` writes both per key | - (tool; no spec delta) |
| File-config keys | moved by the file-migration endpoint (unbound stays unbound) or rewritten by hand | moved by the same endpoint inside `apply`, then bound by a key write that carries no secret — id-less keys in the first pass, an id-bearing key in a second `apply` after a rebuild (D9) | - (tool; no spec delta) |
| This period's key spend | kept only if the operator remembers `copyCounters` per key | the plan computes the flag per key (sole key of a project) and `apply` passes it | - (tool; no spec delta) |
| Seeing the unbound set | the `shadow` rebuild warning in the pod logs | the same set, reported by `apply` at the end of the run | - (tool; no spec delta) |
| The record of a migration run | a hand migration's terminal scrollback | a report file beside the plan: run context, an outcome row per key, every failure's message verbatim, the unbound set, the exit status (D15) | - (tool; no spec delta) |

No requirement column entries: the change has no spec delta — every row above is operator workflow, not Core
behaviour (see Capabilities in proposal.md).

## Effect per request

None: the tool is a CLI an operator runs against the admin API; Core's per-request paths, blob writes and Redis round
trips are exactly what they are without it. The tool's own HTTP calls are the admin API calls a hand migration would
make, two per key plus reads and one migrate call, only while it runs.

## Risks / Trade-offs

- [The counter copy cannot split a shared project's spend — the role cost records are per project, not per key] → the
  plan copies only for a sole key (D8); a per-key split would need per-key cost records in Core, a flagged follow-up.
- [While `shadow` runs with role budgets pinned, an unbound key's spend is paid by a roles-pinned budget instance and
  charged to that instance's `key:<name>` row, and the copy reads none of those rows] → the runbook says to run
  `plan`/`apply` before such spend accrues, or to know that the copied spend is the role-record spend (D8); the paying
  instance's rows are left as residue on that budget.
- [An id-bearing file key's bind needs a full rebuild between two `apply` runs (D9's correction), and the tool cannot
  trigger that rebuild] → the first `apply` fails exactly that entry with Core's 409 and reports it unbound, which is
  the operator's checklist; a restart (or the periodic file-config reload) provides the rebuild, and a second
  `plan`/`apply` binds the key. A Core rebuild-triggering endpoint would collapse it to one pass — a flagged
  follow-up, out of this change's scope.
- [File keys are invisible to the API; the tool sees only the file the operator hands it] → the runbook says to take
  the file from the deployment; drift surfaces as a refused entry at `apply`, and the closing report names file keys
  still unbound.
- [The tool cannot read key secrets, so a file key whose secret already lives under an unrelated blob name is caught
  only at `apply`] → the migrate endpoint skips it ("already in blob"), the bind finds no key at the expected name,
  and the entry fails naming the runbook's hand path: bind the key that holds the secret by hand; an admin surface to
  ask "is this secret known?" would need a Core change, a flagged follow-up.
- [The tool re-states Core's hash-name formula in Python — a documented coupling (D14)] → if Core changes
  `KEY_HASH_LENGTH` or the prefix rule, the tool's prediction drifts; the verification at `apply` turns the drift into
  a visible failed entry naming the runbook's hand path, never a silent mis-bind. Flagged so a Core change to the
  formula knows the tool follows it.
- [Leaving the migrated file-key entries declared in `aidial.config.json` blocks the `enforce` switch on a Core
  before #2464 — verified live on a pre-fix Core: an `enforce` boot with them declared fails (`Proxy failed to
  start`, the unbound-key guard naming the file keys), and dropping them makes the same boot healthy; on a Core
  carrying #2464 (commit 738518cc3) the overlap tolerance fires at boot, so a Core with the entries still declared
  starts in `enforce`, and the cleanup is **recommended**, not a prerequisite] → on a pre-#2464 Core the cleanup is a
  **prerequisite of the mode switch**, not a recommendation; on a Core carrying #2464 it is recommended — the
  duplicate-secret WARN, the inert stale entry, resurfacing and the two sources of truth all persist until the drop.
  Pre-#2464 the guard's overlap skip — `findUnboundKeys` not counting a file key whose secret a key of the API holds
  — never fires at rebuild: `checkUnboundKeys` runs before `processSemantic` in `rebuildMergedConfig`, and only
  `processSemantic` → `ApiKeyStore.addProjectKeysLocked` back-fills a file key's `Key.key` from its map key, the
  secret the skip compares; at guard time it is unset, so every still-declared file key counts as unbound (a Core
  bug, tracked separately by the owner — not this change's to fix, and fixed upstream by #2464, which compares the
  map key instead — so the same skip now fires at boot and in shadow). The settings `PUT`
  to `enforce` answers 200 anyway — `findEnforceBlocker` checks the stored config, whose file keys carry the secrets
  back-filled by the last rebuild — so a green `PUT` is not proof the boot passes; the drop, one edit plus a reload
  and never per-key, comes first (Migration Plan, runbook). While the entries remain, each rebuild also logs the
  duplicate-secret WARN (`putAndWarnOnDuplicateSecret`), a leftover entry is a stale second source of truth for its
  key — delete the blob key and the file key reappears, unbound — and the `shadow` warning lists the still-declared
  file keys for the same pre-#2464 reason the boot guard refuses them, so on such a Core it goes quiet only after
  the drop.
- [A fixed priority can tie with an existing budget of the cost object, and the policy write does not refuse it] →
  the tie is harmless while the policy serves only key bindings — a bound key's budget is its only payer, and the
  binding's instance is matched by no other caller; a later assignment of the same policy runs Core's tie check at
  its own write (D4).
- [The migrate endpoint moves every file key, including ones the plan could not propose for] → they land as
  themselves, unbound, under their own names — a declared id or the endpoint's hash name (D14); the closing report
  names them and the runbook binds them by hand; no key stops the run (D9).
- [Dropping `minute` and `week` loosens a key's finest caps] → warned per key in the plan; token and request budgets
  and rolling windows are out of scope by the issue.
- [A policy write can land without its key write] → the summary lists the entry as failed and the re-run completes it;
  an orphan policy binds nothing (it has no subject) and can be deleted.
- [The Python suite is not wired into CI] → a flagged follow-up, kept out deliberately rather than an accepted gap:
  the tool is a one-time operator tool, not a service, and its value is exercised once, at the gate in front of it
  (the local-Core end-to-end tier in tasks.md), not continuously; a Python toolchain wired into a Gradle/Java CI is
  disproportionate to that; and the end-to-end check needs a real Core and the stack around it — Redis, an identity
  provider, the model adapters — heavy and flaky, not
  CI-shaped. The mitigation is documentation, not automation: the runbook says to run the unit suite and the
  local-Core check before trusting a run on a deployment.
- [Per-key emits N policy blobs, N the migrated keys: N extra blob records, read and parsed into `Policy` objects on
  every config rebuild, on top of the key records] → the honest cost of the no-naming-dependency ground (D4), stated as
  what it is: rebuild latency and memory, linear in N, in a deployment already carrying thousands of key blobs, and off
  the request path — not a throughput cost. A bound key resolves through `findHeldByCaller`, which scans its cost
  object's instance list, and `CostObjectIndex.build` adds one instance per bound key regardless of sharing, so the
  scan is O(bound keys in the cost object) with or without the per-key shape. And policies are blob-only —
  `Config.policies` is `@JsonIgnore` (the file config declares none) and the file-migrate type list has no `policies`
  entry — so "the config file grows" is not the cost: the file never held policies, and there is no file-side policy to
  migrate, ever.
- [One policy per key multiplies policy records, and Core offers no way to search them or to ask which keys a policy
  serves] → accepted with product: the answer to proliferation is visibility at the point of management
  (the panel's key Budget tab shows the key's policy), not minimization. The durable fixes are flagged follow-ups
  outside this change — Core: a policy search/filter API, a policy usages/`usedBy` surface, and the budget's policy
  path in the key metadata listing (sharing checks in one paginated read); panel: the key Budget tab create-and-bind
  rework, with its copy-on-write edit check (create-and-rebind when the policy serves more than this key) and its
  adopt-never-duplicate rule — a bound key's tab edits the policy `budget.policy` resolves, in place, never a second
  policy (D4).
- [Deleting a key leaves its policy behind — Core does not cascade, deliberately: deleting the policy a live key binds
  withdraws that key (the binding yields no instance on the rebuild, and the key's calls get 403 `no_budget`), so the
  policy's removal is its own decision, and Core has no orphan search] → the cleanup is a second, ordered step owned by
  whatever owns key lifecycle — the panel, or the deployment's ops — never this one-shot tool, which has no delete
  path: delete the key first, then its policy, never the reverse while the key lives. Per-key makes the residue
  tractable: a shared policy's orphan is ambiguous ("who still uses it?" — a usage surface Core does not have), while a
  per-key policy's orphan is exactly one key's — 1:1 and recorded, because the plan file names each key's policy path.
  The runbook states the two ordered steps and who owns them; the durable fix — panel delete-cleanup and/or a Core
  orphan/usage surface — is a flagged follow-up, not machinery in this tool.
- [The tool's output is transitional: the next milestone of the spending-limits roadmap (M3 — Virtual Users, to which
  every credential kind, global keys and personal access tokens alike, re-binds; budgets live on
  the virtual user as regular policy assignments whose subject names it, a virtual user's credentials share its slice,
  and the binding is a pointer `<costObject>/<id>`) re-migrates the binding this tool writes] → the tool makes no
  M3-oriented convention choice and emits no M3 pre-conditions — no tier catalogs, no cost-object-aligned grouping,
  nothing that assumes a policy layout M3 wants. M3 migrates whatever shapes exist, reading each key's stored
  `budget.policy` and re-pointing it; the consolidation into per-virtual-user budgets is M3's own step, mechanical, and
  unavoidable at least for a deployment whose keys are managed by a dedicated key-management service, whose global
  folderless per-amount tiers split per cost object no matter
  what. The runbook says what the operator's records look like when it arrives.

## Migration Plan

None for Core: the tool and the runbook ship in the repo; there is nothing to deploy and no config to change. The
cutover the tool drives is the runbook's sequence: upgrade every pod to a version with #2369 while the mode is `off`
or `shadow`; run `plan` with the deployment's `aidial.config.json` and fix what it refuses — above all the keys with
no representable budget, which the operator resolves (a limit, a delete, or an exclusion) before `apply` (D6); review
the plan; run `apply` — before `shadow` accrues spend paid by
roles-pinned budget instances, or knowing the copied figure is the role-record spend (D8) — which writes each entry's policy, calls the
migrate endpoint once for the file keys, then writes each binding with the counter copies the plan chose; if the file
declares any key with an `id`, its bind is refused until a full rebuild releases the `id` (D9's two-pass correction),
so let a rebuild land (a restart) and run `plan` + `apply` once more — now the migrated keys read `already-bound` — and
only then re-run `plan` to confirm every entry `already-bound`; watch the `shadow` warning until it lists nothing —
with file keys, on a Core before #2464 that point comes only after the drop below; drop the moved file-key entries from
`aidial.config.json` — one edit plus a reload, never per-key — and only then switch to `enforce`.
Dropping the moved keys from `aidial.config.json` is a cutover step: on a Core before #2464 it is a prerequisite of
the `enforce` switch, not optional cleanup — a pre-#2464 Core that still declares the migrated file keys does not
start in `enforce` (verified live; Risks); on a Core carrying #2464 (commit 738518cc3) the guard's overlap tolerance
fires at boot, so the switch passes with the entries still declared and the drop is recommended, not required.
At load the file keys still go in first and the API keys over them
(`ApiKeyStore.addProjectKeysLocked` → `putAndWarnOnDuplicateSecret`, "last one
wins"), so the blob key wins and calls do not misroute while the entries remain — but on a pre-#2464 Core the boot
guard counts every still-declared file key as unbound, because the overlap skip in `findUnboundKeys` never fires at
rebuild (Risks), and the same guard logs the same list as the `shadow` warning, so on that Core the warning goes
quiet only after the drop. Until then each rebuild also logs a duplicate-secret WARN, and a leftover entry is a
stale second source of truth — delete the blob key and the file key reappears, unbound. The runbook states the step
and its sequence. Rollback: move the mode
back to `shadow` or `off` (no
key unbinding needed); to downgrade Core, remove `budget` and `id` from the keys first.

## Code map

Every entry is on `development` — the base of this change — which carries the key-binding behaviour of #2369
(PR #2416, archived change `2026-11-30-api-key-budgets`).

- `server/src/main/java/com/epam/aidial/core/server/config/KeyValidator.java` - `validateId`, `validateBudgetShape`,
  `validateBudgetRequired`, `validateBodyId`, `validateIdNotHeldByFileKey` (the id a file key declares, released to
  the moved key by the rebuild), `validateSecretNotTaken` over `isKeySecretTakenByAnotherKey` (why a one-`PUT` move
  by secret is refused 409 while the file declares the key — D9), `validateFileKeyIds` (a file key that declares a
  `budget` in the file needs an `id` — Core's rule, untouched by this change: the tool binds after the move, never in
  the file — D9), `findUnboundKeys` (the guard's unbound set and its skip for a file key whose secret a key of the
  API holds — D11; on a Core before #2464 the skip compares the file key's `Key.key`, unset at guard time, which is
  why a still-declared file key counts as unbound at boot, and #2464 changes it to compare the file key's map key —
  its raw secret — so the skip fires at boot — Risks): the shapes the plan's checks mirror.
- `server/src/main/java/com/epam/aidial/core/server/config/MergedConfigStore.java` - `checkUnboundKeys` (the
  `enforce` refusal the tool clears the way for, and its place in `rebuildMergedConfig`: it runs before
  `processSemantic`, so a file key's secret is not yet back-filled when the guard sees it — Risks), `findEnforceBlocker`
  (the settings-`PUT` 409 — checked against the stored config, so it passes while the file still declares migrated
  keys even though a boot would not, Risks), `releaseFileKeyIdsHeldByBlobKeys` (the moved blob key takes over
  the file key's `id` on rebuild), `putEntityInPlace` (a blob key's `id` is its canonical id, whatever its body
  says — why the bind write may omit it).
- `server/src/main/java/com/epam/aidial/core/server/controller/ConfigResourceController.java` - `handlePut` (the key
  arm: preserve-on-omit of the stored secret, `validateKeyForApiWrite`, `rejectInvalidBinding`,
  `rejectInvalidCounterCopy`, `copyKeyCounters`), `rejectDuplicateKeySecret` (the 409 that rules out the one-`PUT`
  move, and its early return when the body has no `key` — the bind's opening), `rejectForeignKeyId` (the id arm of
  the same move), `handleGet` (the key read: blob-only, secret and `id` write-only), `handleSettingsPut` (the 409 on
  a switch to `enforce` with unbound keys).
- `server/src/main/java/com/epam/aidial/core/server/service/policy/PolicyService.java` - `describe` (one folder level,
  path-element shape), `putPolicy` (the upsert behind D4's never-overwrite rule: it replaces whatever the path
  holds), `checkPolicy` (required fields; the folder/cost-object rule; where the tie check
  runs — assignments, self-applying policies, package edits — and where it does not), `checkBinding` (the binding's
  own checks).
- `config/src/main/java/com/epam/aidial/core/config/policy/CostObjectIndex.java` - `resolveBindingProblem` (the
  folder checked only when the policy path has one, so a top-level policy binds any cost object — D4),
  `resolveKeyInstanceId` (the counter instance `<costObject>/key:<name>`, derived from the key's name, not the
  policy's — D4), `deriveAssignment` (the `key EQUAL` rule the binding itself carries, D5).
- `config/src/main/java/com/epam/aidial/core/config/policy/PolicyAssignmentValidator.java` - `validatePolicy`
  (required fields, `kind` and `quantity` among them; day and month only, at least one, greater than 0),
  `validateAmounts`, `validateSubject` (no stored `key` rule).
- `config/src/main/java/com/epam/aidial/core/config/policy/PolicyAmounts.java` - `day`, `month`: the two windows the
  mapping can set (D6).
- `server/src/main/java/com/epam/aidial/core/server/limiter/budget/BudgetEnforcer.java` - `resolveBound` (a bound
  key's budget is its only payer — why an accepted priority tie is harmless, D4), `resolveUnboundKey` (the
  `shadow`-only walk that pays an unbound key from the budgets its roles reach — D8), `charge` (the pre-call payer
  charged per call), `raiseKeyRowBlocking` (what `copyCounters` raises).
- `server/src/main/java/com/epam/aidial/core/server/limiter/budget/BudgetCaller.java` - `resolveSubjectId` (a key's
  row on a budget instance is `key:<name>` — the per-key rows a roles-pinned instance holds during `shadow`, D8).
- `server/src/main/java/com/epam/aidial/core/server/limiter/RateLimiter.java` - `getCostLimitByUser` (the composite:
  max per window over the caller's roles, `default`-role fallback), `increase` (the pre-call budget payer charged
  besides the legacy cost records — both are written, D8), `copyKeyCostsToBudget` (the copy reads the
  project's records and raises), `getPathToDeploymentCosts`.
- `config/src/main/java/com/epam/aidial/core/config/CostLimit.java` - `minute`/`day`/`week`/`month`, the
  `Long.MAX_VALUE` unlimited sentinel the plan must not map; `config/src/main/java/com/epam/aidial/core/config/Role.java`
  - `costLimit`.
- `config/src/main/java/com/epam/aidial/core/config/Key.java` - the record the tool reads and writes: `key`
  (write-only, encrypted), `project`, `role`, `roles`, `secured`, `allowedIpAddressRanges`, `id` (write-only; a blob
  key's path, back-filled on load, or a file key's own — D9),
  `budget` (`KeyBudget`: `policy`, `costObject`).
- `server/src/main/java/com/epam/aidial/core/server/security/ApiKeyStore.java` - `addProjectKeysLocked` (the file
  key's secret back-filled from its map key — the other half of the D9 collision, and the fold the rebuild runs;
  reached through `processSemantic`, after the unbound guard, so the back-fill cannot save a still-declared file key
  at boot — Risks) and `putAndWarnOnDuplicateSecret` (the file keys load first, the API keys over them, "last one
  wins" — the blob key wins at load; Migration Plan).
- `server/src/main/java/com/epam/aidial/core/server/controller/ConfigResourceMetadataController.java` - `handle`: the
  blob-only listing (`token` request parameter, `nextToken` response field, `limit` 0–1000, `recursive`) behind the
  plan's discovery, the `policies` and `policy_assignments` listings, and the `keys` listing's blob-only rule.
- `server/src/main/java/com/epam/aidial/core/server/controller/FileConfigController.java` - the file view
  (`/v1/admin/config/file/roles/<name>` is the roles fallback of D3); its `keys` type is denied to every caller, which
  is why the operator supplies the file.
- `server/src/main/java/com/epam/aidial/core/server/controller/ConfigFileMigrateController.java` - `handle` and
  `collectKeys` (the endpoint `apply` drives: the name from the file key's `id` or, for an id-less key,
  `HashUtil.sha256Hex(secret)` truncated to `KEY_HASH_LENGTH` (12), prefixed with the lowercased project when it is a
  valid name (`ConfigPostProcessor.ENTITY_NAME_PATTERN`) — the formula D14 mirrors; the whole record; the file shadow
  removed from the validation scratch; the secret-based "already in blob" skip, reported with no file-side identity
  (a Key result row's `resourceUrl` carries the migrated key's canonical id, its `key` field absent — D14);
  and the refusal of a truncated-hash collision with a different secret — D9, D14); `runMigration` for the request's
  `types` and `dryRun`.
- `server/src/test/java/com/epam/aidial/core/server/KeyBudgetBindingApiTest.java` - the contract the tool drives:
  binding shape, 422s, a top-level policy bound to another cost object, `copyCounters` (raise, not add; refused for
  `per` `["object"]`), the settings 409.
- `server/src/test/java/com/epam/aidial/core/server/KeyIdApiTest.java` - `testPutOverFileKeyIdIsRefused`: the 409 a
  key write over a file key's id gets while the file declares it (D9).
- `server/src/test/java/com/epam/aidial/core/server/ConfigFileMigrateApiTest.java` - the migrate endpoint's own
  contract: what moves (id-less keys under the derived hash names — `expectedKeyId` mirrors the formula, as the tool
  does, D14), what is skipped, the report shape.
- `docs/dynamic-settings/keys.md`, `docs/dynamic-settings/policies.md` - the API documentation the runbook builds
  on, including the "copy for one key per project" line and the rollout paragraph.
