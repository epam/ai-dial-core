# Tasks

## 1. Package in the row, and the key of the caller

- [x] 1.1 In `GfLogStoreTest`, add: `spending_limits` writes `"outcome":"exhausted","package":"engineering"` and, for a `paid` check,
  `"outcome":"paid","package":"engineering","policy":...` in that order; no `package` when it is null; a package name with `"`
  or `\` still parses as JSON and reads back unchanged. The row has `"keyId":"keys/platform/imf-app"` right after `user`,
  with or without a budget check and with spending limits off; none when the context has none; an id with `"` or `\` reads
  back unchanged; the row of a `BackgroundJobRecord` with `keyId` has it, and a record JSON without `keyId` loads and its row has none.
- [x] 1.2 In `EffectiveBudgetsTest`, add `resolveLimitPackage`: `"*"`, listed by name, one package, two packages (the first by
  name), a package that does not hold the matched object, a package missing from the config, a package with no deployments,
  an alias on the chain.
- [x] 1.3 `BudgetCheck`: component `packageName`; `paidBy(payer, packageName)` and `exhausted(packageName)`.
  `EffectiveBudgets.resolveLimitPackage`. `BudgetEnforcer`: keep the budget or cap that decided
  (`Outcome.decider`, and the cap of `checkStandaloneCaps`); build the coverage chain once; pass the package to the exhausted
  and the paid checks. `GfLogStore`: `package` after `outcome`, `keyId` after the `user` object.
- [x] 1.4 `AnalyticsLogContext`: a `keyId` from `ProxyContext.getKeyId` and from the job record. `BackgroundJobRecord`: a
  nullable `keyId`. In `LogStoreTest`, the error row of a key with an `id` has it, and one of a key with no `id` has none. In
  `BackgroundJobServiceTest`, the row of a job started by a key has its id, and one of a JWT caller has none.
- [x] 1.5 Add `BudgetPackageAnalyticsLogApiTest` (spec: analytics-log) with the scenarios of the delta: budget used up through a
  package, shadow mode, alias, attached cap, standalone cap, a standalone cap in shadow mode, two used-up budgets, a budget
  and its attached cap both used up, router last candidate, `*`, listed by name, two packages, `no_budget`, a budget that
  pays (through a package, through `*`, through its own package and not its caps', in shadow mode), and for keys: bound key,
  per-request key, shadow mode, no package, standalone cap, unbound key in shadow mode, JWT caller, a key's budget that pays,
  and a key with spending limits off.
- [x] 1.6 Docs: `docs/dynamic-settings/policies.md`: the `package` row, the `outcome` row (a cap can also make it
  `exhausted`), `package` in the examples, a pointer to the key, and the sentence that said a refused call writes no row.
  `docs/tracing.md`: a section "API key in analytics".
- [x] 1.7 Measure `EffectiveBudgets.resolveLimitPackage` with a throwaway loop (not committed) for `"*"`, a list of three
  names and a list with one package, and write the ns per call in `review.md`.
- [x] 1.8 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `EffectiveBudgetsTest`, `BackgroundJobServiceTest`, `RateLimiterTest`, `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`,
  `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`, and `validate --all --strict`.
