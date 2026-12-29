# Design

## Context

The budget check keeps its result on the context as a `BudgetCheck`, which the row writer reads, and an error row built
after a refusal reads the same one. A `paid` check carries the paying budget; an `exhausted` one carries nothing about
the budget that decided, although the check knows it: it picks the budget or cap whose window sets the `retry-after`.
The package a budget covers by is lost when `CostObjectIndex.build` expands `@name` into the package's members.

## Decisions

### D1. The package is resolved when the check is made

The check already holds the paying budget and the matched object. Resolving there gives a package that agrees with the
decision; the row writer has no config, and a hot reload between the check and the write could name another package.
Each checking method reads the packages once, next to the coverage chain and before a counter is loaded, and hands both
to the lookup. The budgets come from the cost-object index that each step of the check reads from the live config, as
before, so a reload that lands while a counter is being read can still leave the row without a package or with the new
one: the row is wrong then, and the call is not.

**Rejected: resolve in `GfLogStore` when the row is written** - it needs the config in the writer and can disagree with the check.

### D2. `BudgetCheck` names its component `packageName`

It holds the package of a `paid` row as well as of an exhausted one, so a name with `limit` in it would mislead.

**Rejected: `limitPackage`** - it reads as the package of a limit that was reached.

## Differences from today

None: the change only adds a member to rows; no existing member, status, header or counter changes.

## Effect per request

| | Today | After |
|---|---|---|
| Paid model call | no package work | one in-memory lookup of the paying budget's package: it returns at once for `"*"`, and otherwise reads the few terms of the policy's `object` |
| Refusal | no package work | the same lookup for the budget or cap that decided |
| Redis, blob | unchanged | unchanged |

Measured by a throwaway loop over the lookup itself: about 2 ns for `"*"`, 40 to 60 ns for a list of names, about 1
microsecond for a budget that names a package. The lookup is given the coverage chain of the method that calls it, so it
builds no chain of its own; the checking methods keep building theirs, as before.

## Risks / Trade-offs

- The lookup of a package budget costs about a microsecond on every call it pays; a model call takes milliseconds.
- A hot reload that lands between two steps of one check can make the row's package disagree with the budget that decided
  (see D1); the check keeps reading the live config at each step, as it did before this change.

## Migration Plan

None.

## Code map

- `BudgetCheck` - component `packageName`; `paidBy(payer, packageName)` and `exhausted(packageName)`; the four-argument constructor kept for `OFF`, `started` and `noBudget`.
- `BudgetEnforcer.next`, `BudgetEnforcer.Outcome` - keep the `BudgetInstance` that set `reported` (budget or attached cap); `checkStandaloneCaps` keeps the cap that sets `resetAt`.
- `BudgetEnforcer.checkBudgets`, `pickAndReport` - give the lookup the coverage chain the method already holds, and pass the resolved package to `started.exhausted(...)` and `paidBy(...)`.
- `EffectiveBudgets.resolveLimitPackage(instance, chain, packages)` - next to `resolveMatchedObject`, which it reuses: `null` for `"*"`, or when the matched object is in the policy's `object` by name; else the first, by name, of `PolicyObjectSet.packageNames` whose `PolicyPackage.getDeployments` has it. Package-private. Packages from `Config.getPackages`.
- `GfLogStore.append(AnalyticsLogContext, LogEntry)` - `PACKAGE_KEY` after `OUTCOME_KEY` in `spending_limits`, via `appendField`.
- `RouterDecisionFlow` - unchanged: it restores the refused candidate's `BudgetCheck` whole.
- Tests: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BudgetPackageAnalyticsLogApiTest` (`budget-chain-coverage.json`, `api-key-budgets.json`).
