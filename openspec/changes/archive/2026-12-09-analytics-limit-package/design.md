# Design

## Context

The budget check keeps its result on the context as a `BudgetCheck`, which the row writer reads, and an error row built
after a refusal reads the same one. A `paid` check carries the paying budget; an `exhausted` one carries nothing about
the budget that decided, although the check knows it: it picks the budget or cap whose window sets the `retry-after`.
The package a budget covers by is lost when `CostObjectIndex.build` expands `@name` into the package's members. A bound
key's budget is found by `BudgetEnforcer.resolveBoundKey`, also for a per-request key; the key's id is `Key.getId`.

## Effect per request

None: a paid call does no new work. A refusal looks up the package of one budget in the packages map already in the config.

## Code map

- `BudgetCheck` — components `limitPackage` and `limitKey`, `exhausted(String, String)` beside `exhausted()`, and the
  four-argument constructor kept; `paidBy` and `noBudget` carry none.
- `BudgetEnforcer.next`, `BudgetEnforcer.Outcome` — keep the `BudgetInstance` that set `reported` (budget or attached cap);
  `checkStandaloneCaps` keeps the cap that sets `resetAt`. `checkBudgets` and `pickAndReport` pass the resolved package to `started.exhausted(...)` at the two places that set
  `exhausted`; only `pickAndReport`, where the key's bound budget decides, also passes `boundKey.getId()`, when
  the key is bound and the package is not null. A standalone cap writes no `key`.
- `EffectiveBudgets.resolveLimitPackage(instance, chain, packages)` — new, next to `resolveMatchedObject`, which it
  reuses: `null` for `"*"`, or when the matched object is in the policy's `object` by name; else the first, by name, of
  `PolicyObjectSet.packageNames` whose `PolicyPackage.getDeployments` has it. Package-private. Packages from `Config.getPackages`.
- `GfLogStore.append(AnalyticsLogContext, LogEntry)` — `PACKAGE_KEY` after `OUTCOME_KEY` and `KEY_KEY` after it, via `appendField`.
- `RouterDecisionFlow` — unchanged: it restores the refused candidate's `BudgetCheck` whole.
- Tests: `GfLogStoreTest`, `LogStoreTest`, `BudgetPackageAnalyticsLogApiTest` (`budget-chain-coverage.json`, `api-key-budgets.json`).
