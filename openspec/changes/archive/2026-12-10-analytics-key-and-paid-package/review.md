## What shipped
- `spending_limits.package` is also written with `outcome` `paid`: the package through which the paying budget covers the call, by the rule `exhausted` rows follow, in `shadow` mode too. It is resolved when the check is made.
- The key moved out of `spending_limits` to a top-level `keyId`, right after `user`. The value is still the key's id as a string, under the same conditions: a refusal by a bound key's budget, with a `package`.
- `BudgetCheck` names its components `packageName` and `keyId`. Docs: `docs/dynamic-settings/policies.md` (the `package` row, no `key` row, a paragraph about the top-level `keyId`).

## Verification
- `./gradlew checkstyleMain checkstyleTest` and `validate --all --strict`: pass.
- Windows: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`, `ErrorRowsApiTest`: pass.
- Linux (WSL, `--offline`, an older tree with this change's files copied in), because the key tests write a blob path with `:`: `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `RateLimiterTest`, `GfLogStoreTest`, `LogStoreTest`: pass.
- Cost of `resolveLimitPackage`, a throwaway loop over the lookup alone (the coverage chain is reused, not rebuilt): about 2 ns for `"*"`, 40 to 60 ns for a list of three names, about 1 microsecond for a budget that names a package.

## Drift from design.md
None.

## Not done
- The Linux run was not on the current `development` (WSL had no network); CI is the check on the merged tree.
- A standalone cap used up in `shadow` mode still sets no outcome, so it has no `package` (unchanged).
