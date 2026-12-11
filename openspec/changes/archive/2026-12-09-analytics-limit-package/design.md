# Design

## Context

The budget check keeps its result on the context as a `BudgetCheck`, which the row writer reads, and an error row built
after a refusal reads the same one. A `paid` check carries the paying budget; an `exhausted` one carries nothing about
the budget that decided, although the check knows it: it picks the budget or cap whose window sets the `retry-after`.
The package a budget covers by is lost when `CostObjectIndex.build` expands `@name` into the package's members. A bound
key's budget is found by `BudgetEnforcer.resolveBoundKey`, also for a per-request key; the key's id is `Key.getId`. A row
has caller attributes at its top level: `project`, and `user` with the user's hash.

## Decisions

### D1. `keyId` goes right after `user`, as a string

A place near the user hash and `project`: `user` and `keyId` are two ways to name a caller. The rows have fixed positions
for `spending_limits` (after `project`) and `cost_object` (after `spending_limits`); putting `keyId` after `user` leaves
those requirements as they are. The value stays the key's id as a string, and the name says it is an id.

**Rejected: inside `spending_limits`** - the key names a caller, not a budget outcome.
**Rejected: right after `project`** - it would move `spending_limits` and `cost_object` in every row.
**Rejected: an object `{"id": ...}`** - the field holds one value, so the name `keyId` carries what the object would.

### D2. The package is resolved when the check is made

The check already holds the paying budget, the matched object and the config it ran on. Resolving there gives the
package of the config the decision used; the row writer has no config, and a hot reload between the check and the write
could name another package. The check passes the coverage chain it already built to the lookup.

**Rejected: resolve in `GfLogStore` when the row is written** - it needs the config in the writer and can disagree with the check.

### D3. `BudgetCheck` names its components `packageName` and `keyId`

`packageName` holds the package of a `paid` row as well as of an exhausted one, so a name with `limit` in it would mislead.
Both stay on the check, and the writer places `keyId` at the top level.

**Rejected: `limitPackage` and `limitKey`** - they read as the package and key of a limit that was reached.

## Differences from today

None: the change only adds members to rows; no existing member, status, header or counter changes.

## Effect per request

| | Today | After |
|---|---|---|
| Paid model call | no package work | one in-memory lookup of the paying budget's package: it returns at once for `"*"`, and otherwise reads the few terms of the policy's `object` |
| Refusal | no package work | the same lookup for the budget or cap that decided |
| Redis, blob | unchanged | unchanged |

Measured by a throwaway loop over the lookup itself: about 2 ns for `"*"`, 40 to 60 ns for a list of names, about 1
microsecond for a budget that names a package. The coverage chain the check already built is passed in, so the lookup
builds no chain of its own.

## Risks / Trade-offs

- The lookup of a package budget costs about a microsecond on every call it pays; a model call takes milliseconds.

## Migration Plan

None.

## Code map

- `BudgetCheck` - components `packageName` and `keyId`; `paidBy(payer, packageName)` and `exhausted(packageName, keyId)`; the four-argument constructor kept for `OFF`, `started` and `noBudget`.
- `BudgetEnforcer.next`, `BudgetEnforcer.Outcome` - keep the `BudgetInstance` that set `reported` (budget or attached cap); `checkStandaloneCaps` keeps the cap that sets `resetAt`.
- `BudgetEnforcer.checkBudgets`, `pickAndReport` - build the coverage chain once and pass the resolved package to `started.exhausted(...)` and `paidBy(...)`; only `pickAndReport`, where the key's bound budget decides, also passes `boundKey.getId()`, and `BudgetCheck.exhausted` drops the key when there is no package. A standalone cap writes no `keyId`.
- `EffectiveBudgets.resolveLimitPackage(instance, chain, packages)` - next to `resolveMatchedObject`, which it reuses: `null` for `"*"`, or when the matched object is in the policy's `object` by name; else the first, by name, of `PolicyObjectSet.packageNames` whose `PolicyPackage.getDeployments` has it. Package-private. Packages from `Config.getPackages`.
- `GfLogStore.append(AnalyticsLogContext, LogEntry)` - `PACKAGE_KEY` after `OUTCOME_KEY` in `spending_limits`; `KEY_ID_KEY` after the `user` object, via `appendField`.
- `RouterDecisionFlow` - unchanged: it restores the refused candidate's `BudgetCheck` whole.
- Tests: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BudgetPackageAnalyticsLogApiTest` (`budget-chain-coverage.json`, `api-key-budgets.json`).
