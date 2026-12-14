## What shipped
- `spending_limits.package` after `outcome` on an `exhausted` or `paid` row: the package through which the budget that decided covers the call (for `exhausted`, the budget or cap whose window sets `retry-after`). Written in the error row of an `enforce` refusal and in `shadow` rows; absent for `*`, a name listed directly, no package holding the call, and `no_budget`. It is resolved when the check is made, with the coverage chain the check already built.
- A top-level `keyId` right after `user`, a string: the id of the API key of the call, on every row of a call by a key that has an `id`, in every `spendingLimits.mode`, in error rows and in the rows of background jobs; never its secret. A per-request key names the key that started the chain. A JWT caller and a key with no `id` have none. The stored job record gets a nullable `keyId`.
- Docs: `docs/dynamic-settings/policies.md` (the `package` and `outcome` rows, the examples, the corrected sentence that said a refused call writes no row, a pointer to the key) and a section "API key in analytics" in `docs/tracing.md`.

## Verification
- `./gradlew checkstyleMain checkstyleTest` and `validate --all --strict`: pass.
- Windows: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BackgroundJobServiceTest`, `BudgetCapsApiTest`, `BudgetChainCoverageApiTest`, `BudgetAnalyticsLogApiTest`: pass.
- Linux (WSL, `--offline`, an older tree with this change's files copied in), because the key tests write a blob path with `:`: `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `RateLimiterTest`: pass.
- Cost of `resolveLimitPackage`, a throwaway loop over the lookup alone (the coverage chain is reused, not rebuilt): about 2 ns for `"*"`, 40 to 60 ns for a list of three names, about 1 microsecond for a budget that names a package.

## Drift from design.md
None.

## Not done
- A standalone cap used up in `shadow` mode still sets no outcome, so it has no `package` (unchanged).
- A job started before this change has no key in its stored record, so its row has none.
