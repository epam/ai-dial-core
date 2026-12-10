# Tasks

## 1. Move the key to the top level

- [x] 1.1 In `GfLogStoreTest`, change the key tests: `spending_limits` ends with `"package":"engineering"` and has no `key`; the row has
  `"keyId":"keys/platform/imf-app"` right after `user`; no `keyId` when the check has no key id; an id with `"` or `\` still parses as
  JSON and reads back unchanged; a row with no budget check has no `keyId`. Fails before 1.2.
- [x] 1.2 `GfLogStore`: stop writing `key` in `spending_limits`; write `keyId` after the `user` object when the check has a `keyId`.
  Rename `limitKey` to `keyId` in `BudgetCheck` and its users. Verify: 1.1 passes.
- [x] 1.3 Docs: `docs/dynamic-settings/policies.md` loses the `key` row of the `spending_limits` table and says, after the table, that a
  refusal by a bound key's budget with a `package` also has a top-level `keyId` after `user`. Verify: the docs agree with the spec.
- [x] 1.4 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `BudgetPackageAnalyticsLogApiTest` (on Linux or in CI: its key tests write a blob path with `:`), `ApiKeyBudgetApiTest`, and
  `npx -y @fission-ai/openspec@1.14.3 validate analytics-key-and-paid-package --strict`.

## 2. The package on paid rows

- [x] 2.1 In `GfLogStoreTest`, add: a `paid` row writes `"outcome":"paid","package":"engineering","policy":...` in that order,
  and no `package` when it is null. In `BudgetPackageAnalyticsLogApiTest`, add: a budget with `"@engineering"` pays and the row
  has `package` `engineering`; a budget with `"*"` pays and the row has none; the same in `shadow` mode. Fails before 2.2.
- [x] 2.2 `BudgetCheck`: rename `limitPackage` to `packageName`; `paidBy(payer, packageName)` and `exhausted(packageName, keyId)`
  next to `exhausted()`. `BudgetEnforcer.pickAndReport`: the paid branch resolves the package of `outcome.payer.instance()`.
  Update the tests that use the old name. Verify: 2.1 passes.
- [x] 2.3 Docs: the `package` row of `docs/dynamic-settings/policies.md` says it is written with `paid` as well.
- [x] 2.4 Measure `EffectiveBudgets.resolveLimitPackage` with a throwaway loop (not committed) for `"*"`, a list of three
  names and a list with one package, and write the ns per call in `review.md`.
- [x] 2.5 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `GfLogStoreTest`, `LogStoreTest`,
  `EffectiveBudgetsTest`, `RateLimiterTest`, `BudgetPackageAnalyticsLogApiTest`, `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`,
  `BudgetAnalyticsLogApiTest`, and `validate analytics-key-and-paid-package --strict`.
