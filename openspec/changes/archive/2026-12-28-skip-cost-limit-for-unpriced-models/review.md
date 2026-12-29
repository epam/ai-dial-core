## What shipped

- `ModelCostCalculator.isUnpriced`: a model with no `pricing`, a unit Core does not price, or every rate `0`, decision
  tree leaves included. A rate that is not a number counts as priced.
- The role `costLimit` is not checked for an unpriced model, and `readSpendCaps` reports no caps for one, so the
  Messages and Responses routes, the translated read-only check included, send no spend headers and no cap 429.
- In `shadow` and `enforce`, budgets resolve the payer of an unpriced model as before (`no_budget`,
  `budget_not_applicable` and a withdrawn binding still refuse) but read no cap or counter: the first candidate pays.
- Docs: `docs/dynamic-settings/models.md`, `roles.md`, `policies.md`, `docs/anthropic-spend-limits.md`,
  `docs/codex-spend-limits.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passed.
- Passed: `ModelCostCalculatorTest`, `RateLimiterTest`, `BudgetEnforcerTest`, `UnpricedModelCostLimitApiTest`,
  `ApiKeyBudgetApiTest`, `BudgetSpendCapsApiTest`, `MessagesSpendLimitApiTest`, `ResponsesSpendLimitApiTest`,
  `McpCostLimitApiTest`, `MessagesControllerLimitTest`, `SpendCapCheckTest` (454 tests, run together).
- Full `:server:test`, run once before the new API tests were written: 7290 tests, 3 failed, none in limit or budget
  code. `IgnoredRequiredPropertyApiTest.testMalformedJsonStaysRejected` passed when run again. Two tests failed in both
  runs: `UserResourceConsentApiTest.testRecordPathTooLong` and
  `ResourceDependencyConsentApiTest.testApplicationTooLongForItsApprovalRecordIsDeleted`. Both build resource paths
  near the storage length limit, and this run used a worktree with a longer absolute path, which may be the cause.
  That is not checked; CI runs the full suite.
- `npx -y @fission-ai/openspec@1.14.3 validate skip-cost-limit-for-unpriced-models --strict`: passed.

## Drift from design.md

- Code map, tests: the role cost limit scenarios got their own class `UnpricedModelCostLimitApiTest` and config in mode
  `off`, rather than `ApiKeyBudgetApiTest`, which runs in `enforce`. The cost-limited models of
  `codex-spend-limits.json`, `anthropic-spend-limits.json` and `mcp-cost-limit.json` had no `pricing` and were given a
  small one, as were the default models of `RateLimiterTest` and `BudgetEnforcerTest`, so those tests keep testing a
  limited model. design.md was corrected in place.
- Spec, app-to-model-accounting: "Application calling an unpriced model" uses key `k1` rather than a JWT user, and
  "Translated unpriced model with the cost limit reached" asserts only that the request reaches the translator; the
  translator's call back is the plain chat completions call that "Model without pricing over the cost limit" covers.

## Not done

- Applications, routes, toolsets and interceptors keep today's cost check (out of scope).
- `hasCostLimit` is unchanged: an unpriced model reads no spend record, so the fail-closed path it guards is not
  reached.
