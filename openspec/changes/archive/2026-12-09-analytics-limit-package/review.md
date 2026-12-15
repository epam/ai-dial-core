## What shipped
- `spending_limits.package` after `outcome` on an `exhausted` or `paid` row: the package through which the budget that decided covers the call (for `exhausted`, the budget or cap whose window sets `retry-after`). Written in the error row of an `enforce` refusal and in `shadow` rows; absent for `*`, a name listed directly, no package holding the call, and `no_budget`. It is resolved when the check is made, with the coverage chain of the method that makes it.
- `BudgetCheck` names its component `packageName`. Docs: `docs/dynamic-settings/policies.md` (the `package` and `outcome` rows, the examples, and the corrected sentence that said a refused call writes no row).
- The API key of a call is not part of this change: `development` already writes `api_key` on every row of a key's chain.

## Verification
- `./gradlew checkstyleMain checkstyleTest` and `validate --all --strict`: pass.
- Windows: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BackgroundJobServiceTest`, `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`: pass.
- Linux (WSL, `--offline`), because the tests of keys write a blob path with `:`: `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `RateLimiterTest`: pass.
- Cost of `resolveLimitPackage`, a throwaway loop over the lookup alone (the lookup gets the coverage chain of its caller and builds none): about 2 ns for `"*"`, 40 to 60 ns for a list of three names, about 1 microsecond for a budget that names a package.

## Drift from design.md
None.

## Not done
- The Linux run was not on the current `development` (WSL had no network); CI is the check on the merged tree.
- A standalone cap used up in `shadow` mode still sets no outcome, so it has no `package` (unchanged).
