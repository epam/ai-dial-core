## What shipped
- `spending_limits.package` after `outcome` on an `exhausted` row: the package through which the budget or cap whose window sets `retry-after` covers the call. Written in the error row of an `enforce` refusal and in a `shadow` row; absent for `*`, a name listed directly, and `no_budget` or `paid`.
- `spending_limits.key` after `package` when an API key's bound budget decided the refusal: the key's id, also for a per-request key; never its secret.
- Docs: `docs/dynamic-settings/policies.md` has both rows, and the sentence that said a refused call writes no row is corrected.

## Verification
- `./gradlew checkstyleMain checkstyleTest` and `validate analytics-limit-package --strict`: pass.
- Windows: `GfLogStoreTest`, `LogStoreTest`, `EffectiveBudgetsTest`, `BudgetChainCoverageApiTest`, `BudgetCapsApiTest`, `ErrorRowsApiTest`, `RouterDecisionApiTest`: pass.
- Linux (WSL), because Windows cannot create the `key:` blob path: `BudgetPackageAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `RateLimiterTest`, `BudgetAnalyticsLogApiTest` and the classes above, except `RouterDecisionApiTest`: pass. `RouterDecisionApiTest.backgroundJobOfSecuredModelHasNoBodies` timed out once under the parallel run and passes alone.

## Drift from design.md
- A standalone cap writes `package` but no `key`; the design had the key at both `exhausted` sites.
- The scenario "bound key's attached cap used up" was dropped: Core answers 422 when a cap is attached to a key's bound budget. The key tests use `api-key-budgets.json`, not `key-budget-binding.json`.

## Not done
- A standalone cap in `shadow` mode still sets no outcome (as before this change), so no `package` there.
- `AnalyticsLogContextTest.java` (untracked, not part of this change) does not compile against the current `AnalyticsLogContext.from`.
- The commit.
