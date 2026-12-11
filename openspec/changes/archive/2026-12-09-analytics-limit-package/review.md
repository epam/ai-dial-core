## What shipped
- `spending_limits.package` after `outcome` on an `exhausted` or `paid` row: the package through which the budget that decided covers the call (for `exhausted`, the budget or cap whose window sets `retry-after`). Written in the error row of an `enforce` refusal and in `shadow` rows; absent for `*`, a name listed directly, no package holding the call, and `no_budget`. It is resolved when the check is made, with the coverage chain the check already built.
- A top-level `keyId` right after `user`, a string: the id of the API key whose bound budget decided an exhausted refusal that has a `package`; never its secret. A per-request key names the key that started the chain.
- `BudgetCheck` names its components `packageName` and `keyId`. Docs: `docs/dynamic-settings/policies.md` (the `package`, `outcome` rows, the `keyId` paragraph, the examples, and the corrected sentence that said a refused call writes no row).

## Verification
- `./gradlew checkstyleMain checkstyleTest` and `validate --all --strict`: pass.
- Windows: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`, `ErrorRowsApiTest`: pass.
- Linux (WSL, `--offline`, an older tree with this change's files copied in), because the key tests write a blob path with `:`: `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `RateLimiterTest`, `GfLogStoreTest`, `LogStoreTest`: pass.
- Cost of `resolveLimitPackage`, a throwaway loop over the lookup alone (the coverage chain is reused, not rebuilt): about 2 ns for `"*"`, 40 to 60 ns for a list of three names, about 1 microsecond for a budget that names a package.

## Drift from design.md
- The scenario "bound key's attached cap used up" was dropped: Core answers 422 when a cap is attached to a key's bound budget, so it cannot happen.

## Not done
- The Linux run was not on the current `development` (WSL had no network); CI is the check on the merged tree.
- A standalone cap used up in `shadow` mode still sets no outcome, so it has no `package` (unchanged).
