# Tasks

## 1. Package and key in the row

- [x] 1.1 In `GfLogStoreTest`, add: `spending_limits` writes `"outcome":"exhausted","package":"engineering"` and, for a `paid` check,
  `"outcome":"paid","package":"engineering","policy":...` in that order; no `package` when it is null; a package name with `"`
  or `\` still parses as JSON and reads back unchanged. The row has `"keyId":"keys/platform/imf-app"` right after `user` and
  none inside `spending_limits`; no `keyId` when the check has none; an id with `"` or `\` reads back unchanged.
- [x] 1.2 In `EffectiveBudgetsTest`, add `resolveLimitPackage`: `"*"`, listed by name, one package, two packages (the first by
  name), a package that does not hold the matched object, a package missing from the config, a package with no deployments,
  an alias on the chain.
- [x] 1.3 `BudgetCheck`: components `packageName` and `keyId`; `paidBy(payer, packageName)` and `exhausted(packageName, keyId)`.
  `EffectiveBudgets.resolveLimitPackage`. `BudgetEnforcer`: keep the budget or cap that decided
  (`Outcome.decider`, and the cap of `checkStandaloneCaps`); build the coverage chain once; pass the package to the exhausted
  and the paid checks, and `boundKey.getId()` to the exhausted check of `pickAndReport` (`BudgetCheck` keeps the key only with a package). `GfLogStore`: `package` after `outcome`,
  `keyId` after the `user` object.
- [x] 1.4 Add `BudgetPackageAnalyticsLogApiTest` (spec: analytics-log) with the scenarios of the delta: budget used up through a
  package, shadow mode, alias, attached cap, standalone cap, a standalone cap in shadow mode, two used-up budgets, a budget
  and its attached cap both used up, router last candidate, `*`, listed by name, two packages, `no_budget`, a budget that
  pays (through a package, through `*`, in shadow mode), and for keys: bound key, per-request key, shadow mode, no package,
  standalone cap, unbound key in shadow mode, JWT caller, a key's budget that pays.
- [x] 1.5 Docs: `docs/dynamic-settings/policies.md`: the `package` row, the `outcome` row (a cap can also make it
  `exhausted`), the paragraph about the top-level `keyId`, `package` in the examples, and the sentence that said a refused
  call writes no row.
- [x] 1.6 Measure `EffectiveBudgets.resolveLimitPackage` with a throwaway loop (not committed) for `"*"`, a list of three
  names and a list with one package, and write the ns per call in `review.md`.
- [x] 1.7 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `EffectiveBudgetsTest`, `RateLimiterTest`, `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `BudgetCapsApiTest`,
  `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`, and `validate --all --strict`.
