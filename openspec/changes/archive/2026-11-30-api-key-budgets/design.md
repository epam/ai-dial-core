# Design

## Context

Today a call to a model goes through the rate limiter. For a JWT caller in `shadow` or `enforce`, the limiter runs
the role limits and then the budget check. The check resolves the cost object and picks the payer among the budgets
whose subject matches the token's claims (indication, default, walk), and the payer's row is charged after the call.
In `enforce` the role `costLimit` is skipped for JWT callers. An API key caller gets only the role limits: subject
matching needs claims, and a key has none. A key also has no stable name on its record: a blob key is known by its
path, a file key only by its secret. A per-request key copies the root key, so an application called by a key knows
the key's project and roles, but nothing that names the key.

After the change, a bound key's call is paid by its binding, like a JWT call that indicates its budget:

```mermaid
sequenceDiagram
    participant C as Key caller
    participant L as Rate limiter
    participant B as Budget check
    participant R as Counter rows
    C->>L: call to model m (X-DIAL-BUDGET, if any, must name the binding)
    L->>L: token and request limits (role cost limit only outside enforce)
    L->>B: key id and its binding
    B->>B: binding's instance from the in-memory index
    B->>R: read the key's slice
    R-->>B: spend so far
    B-->>L: paid / budget_not_applicable / no_budget (withdrawn) / budget_exhausted
    L->>R: after the call, charge the key:<id> row
```

## Decisions

### D1. A key's identity is `Key.id`, write-only
`Key` gets `id`, write-only like `key`: Jackson reads it from config files and request bodies but never writes it,
so key reads, the file-config inspection endpoint and per-request keys in Redis never carry it. The full rebuild
back-fills a blob key's `id` from its canonical id, the map key `keys/platform/<name>` already used. A file key takes
it from config.
**Rejected: derive the id from the map key at each call** - a file key's map key is its secret.
**Rejected: a serialized `Key.id`** - the per-request key in Redis embeds the root `Key`, and the mapper fails on
unknown properties, so during a rolling upgrade an older pod would refuse every per-request key of every key chain.

### D2. The binding is a field of the key; Core derives the assignment from it
`Key.budget` (`KeyBudget`: `policy`, `costObject`) is stored in the key's blob, or declared in the file. When Core
builds `CostObjectIndex` it adds, for each bound key, a `BudgetInstance` `<costObject>/key:<name>` with a synthetic
`PolicyAssignment`: the binding's policy, the subject `key` `EQUAL` `<id>`, and `costObject` unless the policy pins
it. A key write is one blob write, so the key and its binding cannot disagree, and file config needs no assignment
support.
**Rejected: a stored assignment blob written by the key API** - two blob writes are not atomic, so a crash leaves a
key without a binding or an orphan assignment, and file config cannot declare assignments (`@JsonIgnore` on `Config`).

### D3. A derived instance's id is `<costObject>/key:<name>`, and `key:` is reserved
`:` is allowed in an entity name, so `IMF/key:imf-app` is a valid instance path for counters, analytics and
`X-DIAL-BUDGET`. Stored assignments may not use the prefix, so no stored assignment can collide with a binding.
**Rejected: `<costObject>/<name>`** - it collides with assignments admins already name freely.

### D4. No stored record may carry a rule on `key`
The single-writer rule covers every function, not only `EQUAL`: a stored `key` rule is refused on `PUT`, in
manifests, and as an invalid entity on rebuild. So the only `key` rules that exist are the bindings' `EQUAL`.
`EffectiveBudgets` still matches every function on `key`, at no cost.
**Rejected: allow group rules (`key` `TRUE`, `CONTAIN`, `REGEX`) in stored records** - a bound key is paid by its
binding only (D5), so such a rule would reach only unbound keys in `shadow` and would mislead admins into thinking it
gives keys budgets.

### D5. The bound budget is the key's only payer, as a standing indication
`BudgetEnforcer` resolves a bound key the way it resolves an indicated budget: `findHeld` on the binding's instance,
then coverage, then the counter. No walk and no fallback, so the key's spend lands on exactly one budget, as the
issue's "bound to exactly one budget" requires. A role budget reaches a key only while the key is unbound (D6).
**Rejected: walk with the binding as the first candidate** - a key would draw on role budgets once its binding is
used up, so its spend would no longer be bounded by its one budget.

### D6. Unbound keys: walked in `shadow`, never in `enforce`
An unbound key with an id is walked in `shadow` over its `project`, with `key` and `roles` rules, and metered like a
JWT caller, so an admin sees what budgets would charge before binding. A key without an id has no counter row to
charge, so budgets never check it. In `off` no key is checked. In `enforce` an unbound key cannot exist: key writes
need `budget` (400), and the boot guard (D10) refuses a config with one.
**Rejected: not checking unbound keys in `shadow`** - the shadow period is meant to show the spend that `enforce`
would see, and role budgets would reach no one.

### D7. `id` is optional on a file key; a key without it is unbound
A file key without `id` keeps loading, and is unbound. So `off` deployments upgrade without touching their files.
`shadow` lists such keys, and `enforce` refuses them (D10).
**Rejected: `id` required in every mode, as the issue says** - every existing file config would fail on upgrade,
even with spending limits off.

### D8. A withdrawn binding refuses; a policy delete does not look at keys
`deletePolicy` keeps refusing while stored assignments reference the policy, and ignores bindings. When the index
build finds a binding whose policy is missing or no longer bindable (it pins a subject, another cost object, or is
not a cost budget), it adds no instance. `BudgetEnforcer` finds the key bound but its instance missing, and answers
403 `no_budget` with `Budget <id> bound to this key is withdrawn`. The key keeps authenticating.
**Rejected: refuse the policy delete while keys are bound** - the issue requires that withdrawing a budget refuses
the key's calls and keeps the key.

### D9. The root key id rides on the per-request key as `keyId`, only when budgets check the root
`ApiKeyData` gets `keyId` (`@JsonInclude(NON_NULL)`), set from the root key's `id` when the mode is `shadow` or
`enforce` and the key has an id. A per-request call looks up the root key's binding in the current config by `keyId`,
so a rebind or withdrawal applies to the next call of a running chain.
**Rejected: always write `keyId`** - older pods refuse a per-request key with an unknown field (see the
`budgetIndication` note in `ApiKeyData`).

### D10. The `enforce` boot guard runs where the merged config is accepted
On each full rebuild `MergedConfigStore` computes the unbound keys (D6, D7; a file key whose secret a blob key also
holds, as after its migration, is not counted: `ApiKeyStore` lets the blob key win the secret). In `shadow` it logs
them. In `enforce` it refuses the candidate config before the keys reach `ApiKeyStore`: the settings overlay now
runs before the semantic pass, which reads none of its fields, so the mode is known in time. At startup Core does not
start, and later the last good config stays, with an error log. A settings `PUT`, and a `Settings` manifest, that
set `enforce` run the same check first and are refused (409, or a failed entry) naming a key, so the admin is not
left with a written blob that no pod accepts.
**Rejected: refuse at the first call of an unbound key** - the issue asks for a boot guard, and a refusal at call
time would surface only in production traffic.

### D11. Counter copy is a query flag on the key `PUT`, and it raises rather than adds
`copyCounters=true` reads the key's role cost records `Keys/<project>/limits/<deployment>/costs` (the `CostRateLimit`
day and month buckets of the current windows) and, for each deployment, sets the day and month of the row
`<deployment>` in the key's slice of the bound budget to the larger of the stored and copied amounts. A retried
`PUT` therefore counts nothing twice. Object shapes are refused with 400: a role record has no matched object.
**Rejected: a body field** - it would be stored on the key record and repeated on every later `PUT`.
**Rejected: add the copied amount** - a retry would double the period's spend.

### D12. In `enforce`, keys leave the role cost limit and report caps from the binding
`BudgetEnforcer.isRoleCostLimitSkipped`, `isEnforced` and `isReadFromBudgets` admit key callers in `enforce`, so the
Messages and Responses routes run `checkWithSpendCaps` for keys, and `readSpendCaps` reads the key's bound instance.
Token and request limits stay.
**Rejected: keep the role cost limit for keys until a later change** - the issue retires it at `enforce`, and both
limits at once would refuse a key on whichever is smaller.

### D13. Subject matching takes a caller: claims or key
`EffectiveBudgets` matches a `BudgetCaller`, either a JWT caller (claims) or a key caller (key id, merged roles). For
a JWT caller, `key` rules are dropped before `RuleMatcher`, so a claim named `key` never meets them. For a key
caller only `key` rules (matched on the id) and `roles` rules are kept, and an empty remainder matches nothing.
`BudgetCaller.resolveSubjectId()` is the counter per-key: the JWT user id, or `key:<name>` for `keys/platform/<name>`,
since a path element cannot hold `/`, even percent-encoded. A JWT id starting with `key:` is stored with that prefix
percent-encoded once more, colon included (`%6Bey%3A`), as `BudgetCounterStore` stores `_`; an element with a bare
colon after a `%` does not parse.
**Rejected: a synthetic claims map for keys** - a JWT could forge a `key` claim.

### D14. `Key` comes after `Policy` in a manifest batch
A key's binding names a policy, so the batch order moves `Key` after `Policy` (and before `PolicyAssignment`): a bulk
apply of new policies and the keys bound to them succeeds in one batch. Nothing else references a key.
**Rejected: keep the order and require two batches** - the bulk script of #2361 writes both, and a batch that fails on
its own order is a trap.

### D15. A file migration moves a key as it is
`ConfigApplyService.applyEntries` and `ConfigValidationService` take a flag that the migration clears, so a file key
without `budget` migrates in `shadow` and `enforce`. The key already exists unbound; migrating it changes where it is
stored, not whether it is bound, and `shadow` keeps listing it.
**Rejected: refuse to migrate unbound keys in shadow and enforce** - an operator would have to bind every key in the
file before moving any of them to the API.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Key call in `shadow` / `enforce` | role limits only | bound budget pays (unbound: walked in `shadow`) | budget-resolution: Bound budget pays a key's calls; Unbound key walked in shadow |
| Role `costLimit` for keys in `enforce` | enforced | not read; caps from the binding | budget-counters: Role cost limit is off...; spend-limit-reporting: Budgets decide the caps in enforce mode |
| `X-DIAL-BUDGET` on a bound key's call | ignored | 400 `budget_mismatch` unless it names the binding | budget-resolution: Budget header on a key's call |
| Policy or assignment with a `key` rule, assignment id `key:*` | accepted (`key` read as a claim) | 422 | budget-subjects: Only a key's binding writes a key rule |
| Key write without `budget` in `shadow` / `enforce` | accepted | 400 | key-budget-binding: Budget required by mode |
| `enforce` with an unbound key | runs | refuses to start or to take the config | key-budget-binding: Unbound keys at boot and reload |
| Policy delete with bound keys | n/a | allowed; the keys get 403 `no_budget` | key-budget-binding: Withdrawn budget refuses and keeps the key |
| Row of a JWT user whose id starts with `key:` | `<id>` | first character escaped | budget-counters: A key's counter rows |
| `spending_limits` on a key call's row | never | in `shadow` / `enforce` | analytics-log: Rows without spending limits |
| File key `id`, `budget` / key `PUT` with `id` | unknown field (load fails) / ignored | checked | config-store: Canonical key id; key-budget-binding: File key binding |
| Migration of a file key with `id` | hash name | `<name>` of the id, binding copied | config-store: Key migration naming |
| Manifest batch order | `Key` after `Role` | `Key` after `Policy` | config-store: Batch dependency order |
| `cost_object` of a key's row, every mode | the key's `project` | the binding's cost object when the key has one | analytics-log: Spending limits in the analytics row |

## Effect per request

| Call | Today | After | Measured by |
|---|---|---|---|
| JWT caller | as is | as is | existing budget suites |
| Key caller, `off` | role records read and written | same: no budget load, no budget row | `RateLimiterTest.testRoundTripsOfKeyCalls` |
| Bound key, `shadow` | role records | role records, plus one budget load (a listing of the key's slice) before the call and one budget row written after it, as for a JWT caller | `RateLimiterTest.testRoundTripsOfKeyCalls` |
| Bound key, `enforce` | role records incl. the cost record read | token and request records; the role cost record is charged, not read; plus one budget load and one budget row | `RateLimiterTest.testRoundTripsOfKeyCalls` |
| Unbound key, `shadow` | role records | plus one budget load per walked candidate until a payer (one in the test), one budget row | `RateLimiterTest.testRoundTripsOfKeyCalls` |
| Any key caller | - | no read of a default budget record, which a JWT caller's unindicated call makes | `RateLimiterTest.testRoundTripsOfKeyCalls` |
| Per-request key of a key chain | - | `keyId` on the Redis record (about 40 bytes), no extra round trip | - |
| Config rebuild | - | one pass over the keys to derive instances and find unbound ones | `CostObjectIndexTest` |

## Risks / Trade-offs

- [`enforce` stops at once with unbound keys] → `shadow` lists them on every rebuild first; Migration Plan steps 2-3.
- [Role cost records are per project, so `copyCounters` gives every key of a project the project's whole spend] →
  documented; the bulk script (#2361) copies for one key per project or skips the copy for shared projects.
- [A binding can be withdrawn silently by a policy delete or edit] → the 403 message names the binding; `shadow`
  meters `no_budget` before `enforce`.
- [A JWT user whose id starts with `key:` loses this period's spend on its budget rows] → such ids are not issued by
  the supported identity providers; the release note names the escape.
- [During a rolling upgrade an older pod refuses a per-request key with `keyId`, or a key blob with `budget`] → roll
  out with `spendingLimits.mode` `off` and write bindings only after every pod runs this version.

## Migration Plan

1. Upgrade every instance with the mode unchanged. In `off` nothing changes; in `shadow`, unbound keys are walked and
   listed.
2. Add `id` to the file keys and write a budget policy per key or per group of keys (no `subject`). Bind each key:
   `PUT /v1/keys/platform/<name>?copyCounters=true` with `budget`, or `budget` in the file. The bulk script of #2361
   does this from each role's `costLimit`.
3. In `shadow`, wait until the rebuild warning lists no unbound key. Then switch to `enforce`.
4. Rollback: switch to `shadow` or `off` first, remove `budget` and `id` from keys (an older Core rejects both fields),
   then roll back.

## Code map

- `config/Key.java` - add `id` (write-only, D1) and `budget` (`KeyBudget`); `getMergedRoles` for `roles` rules.
- `config/policy/CostObjectIndex.java:build`, `resolveKeyInstanceId`, `resolveBindingProblem` - take the keys; derive
  one `BudgetInstance` per bound key whose policy can be bound (D2), none otherwise (D8).
- `config/policy/PolicyAssignmentValidator.java:validatePolicy`, `validateAssignment`, `validateSubject` - refuse a
  `key` rule and the `key:` id prefix (D3, D4); add `KEY_SOURCE` beside `ROLES_SOURCE`.
- `server/service/policy/PolicyService.java:checkPolicy`, `checkAssignment`, `deletePolicy` - D4 on `PUT`;
  `deletePolicy` unchanged (bindings are not references); a new `checkBinding` for key writes reuses `findPolicy`
  and `pinProblem`.
- `server/config/KeyValidator.java` - `validateId`, `validateBudget` (shape); `validateRequiredFields` gains the
  mode-scoped `budget` check.
- `server/config/FileConfigStore.java:loadConfig`, `rejectCanonicalShapedKeys` - file key `id` shape and
  uniqueness, `budget` without `id`.
- `server/config/MergedConfigStore.java` (full rebuild where `apiKeysByCanonicalId` is built, `refreshCostObjectIndex`,
  `isPersonalBudgetMissing` beside it) - back-fill blob key `id`; clear a file key's clashing `id`; pass keys to
  `CostObjectIndex.build`, and rebuild the index on key writes too; the unbound-key log and the `enforce` refusal (D10).
- `server/controller/ConfigResourceController.java:handlePut`, `validateKeyForApiWrite`, `handleSettingsPut` - 400
  on a body `id` other than the path and on a missing `budget` by mode, 409 when a file key holds the id, 422 from
  `checkBinding`, `copyCounters` (D11), 409 on a settings write to `enforce` with unbound keys.
- `server/service/config/ConfigApplyService.java` (the `Key`, `Policy` and `PolicyAssignment` manifest paths) - the
  same checks as `PUT`.
- `server/controller/ConfigFileMigrateController.java:collectKeys` - name from `id`, copy `budget`, let that key's own
  migration pass the 409 check.
- `server/limiter/budget/EffectiveBudgets.java:resolve`, `resolveInCostObject`, `findHeld`, `isSubjectMatched` -
  `BudgetCaller` (D13).
- `server/limiter/budget/BudgetEnforcer.java:isApplicable`, `isEnforced`, `isRoleCostLimitSkipped`,
  `isReadFromBudgets`, `checkBudgets`, `resolveIndicated`, `readSpendCaps`, `reject` - the key ladder (D5, D6, D12),
  the withdrawn refusal (D8), the key id in the shadow log.
- `server/limiter/budget/CostObject.java:resolve` - the binding's cost object for a bound key, source `key`.
- `server/limiter/budget/BudgetCounterStore.java:resolvePerKey` - `key:<id>` per-key and the escape (D13); a new
  `raiseTo` for the copy (D11).
- `server/limiter/budget/BudgetCounterSweepService.java:isLive` - an instance `key:<name>` is live while that key is
  bound in the cost object (read the key blob, else the file config).
- `server/limiter/RateLimiter.java:checkLimits`, `getPathToDeploymentCosts`, `loadCostRateLimit` - the key branch;
  the role cost records the copy reads.
- `server/limiter/budget/BudgetHeaders.java:verifyRootCall` (called by the deployment controllers on a root call) -
  `budget_mismatch` for bound keys; `server/limiter/SpendingRefusal.java:BUDGET_MISMATCH` already exists, unused until
  now.
- `server/service/config/ConfigManifestSupport.java:DEPENDENCY_ORDER` - `Key` after `Policy` (D14).
- `server/service/config/ConfigApplyService.java:applyEntries`, `ConfigValidationService.java:validateMigrationOnly` -
  the migration flag (D15).
- `server/limiter/budget/BudgetCaller.java` - new: the caller of D13.
- `server/data/ApiKeyData.java` - `keyId` (D9); `server/ProxyContext.java` - the root key id.
- `server/log/GfLogStore.java` (the `spending_limits` writer) - unchanged; it writes the context's `BudgetCheck`.
