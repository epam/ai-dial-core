# Tasks

## 1. Unpriced model and the role cost limit

- [x] 1.1 Add `ModelCostCalculator.isUnpriced` with `ModelCostCalculatorTest` cases: no `pricing`, no unit, unit
  `image`, zero flat rates, zero decision tree, one priced leaf, rate that is not a number, non-`Model` entity; verify
  the tests pass.
- [x] 1.2 Skip the role cost check for an unpriced model in `RateLimiter.checkLimits` and return `SpendCaps.EMPTY` from
  `RateLimiter.readSpendCaps` for one; cover with `RateLimiterTest` (cost record spent: unpriced passes without reading
  `costs`, priced refused; token limit still refuses) and verify it passes.
- [x] 1.3 Integration tests for app-to-model-accounting: "Model without pricing over the cost limit", "Priced model
  over the cost limit", "Zero rates", "Decision tree with a priced branch", "Unit Core does not price", "Token limit
  still applies", "Application calling an unpriced model" in the new `UnpricedModelCostLimitApiTest` (mode `off`,
  `unpriced-model-cost-limit.json`); "Translated unpriced model with the cost limit reached" in
  `MessagesSpendLimitApiTest`; give the cost-limited models of `codex-spend-limits.json`, `anthropic-spend-limits.json`
  and `mcp-cost-limit.json` a price, so their tests keep testing a limited model; verify they pass.
- [x] 1.4 Integration tests for spend-limit-reporting: "Messages with the role day cost limit reached", "Priced model
  keeps its caps" (the existing `testNonStreamingAtEightyTwoPercent`), "Translated unpriced model" in
  `MessagesSpendLimitApiTest`; verify they pass.
- [x] 1.5 Document in `docs/dynamic-settings/roles.md` (`costLimit`), `docs/dynamic-settings/models.md` (`pricing`),
  `docs/anthropic-spend-limits.md` and `docs/codex-spend-limits.md` that an unpriced model is not cost-limited and
  gets no spend caps.
- [x] 1.6 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.util.ModelCostCalculatorTest" --tests "com.epam.aidial.core.server.limiter.RateLimiterTest"
  --tests "com.epam.aidial.core.server.UnpricedModelCostLimitApiTest" --tests "com.epam.aidial.core.server.MessagesSpendLimitApiTest"
  --tests "com.epam.aidial.core.server.ResponsesSpendLimitApiTest" --tests "com.epam.aidial.core.server.McpCostLimitApiTest"`.

## 2. Budgets

- [x] 2.1 In `BudgetEnforcer.checkBudgets`, skip the standalone caps and take the first candidate as payer without a
  counter read for an unpriced model; cover with `BudgetEnforcerTest` (store not called, `no_budget` and
  `budget_not_applicable` still refuse, `SpendCaps.EMPTY` with spend caps) and verify it passes.
- [x] 2.2 Integration tests for budget-resolution: "Bound budget used up", "Priced model with the same budget", "Bound
  budget does not cover the unpriced model", "Shadow logs no would-be rejection" in `ApiKeyBudgetApiTest`, plus the
  issue's case of a key past its role cost limit in `shadow`; "Standalone
  cap used up", "No budget covers the unpriced model", "Walk takes the first candidate" in `BudgetSpendCapsApiTest`;
  verify they pass.
- [x] 2.3 Integration test for spend-limit-reporting "Responses with the budget used up" in
  `BudgetSpendCapsApiTest`, which runs Responses in `enforce`; verify it passes.
- [x] 2.4 Document in `docs/dynamic-settings/policies.md` that a used-up budget or cap does not refuse an unpriced
  model, while coverage still does.
- [x] 2.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.limiter.budget.BudgetEnforcerTest" --tests "com.epam.aidial.core.server.ApiKeyBudgetApiTest"
  --tests "com.epam.aidial.core.server.BudgetSpendCapsApiTest" --tests "com.epam.aidial.core.server.controller.anthropic.MessagesControllerLimitTest"`.
- [x] 2.6 Run `npx -y @fission-ai/openspec@1.14.3 validate skip-cost-limit-for-unpriced-models --strict`.

## Workflow follow-up

- Write `review.md`, archive the change with `npx -y @fission-ai/openspec@1.14.3 archive skip-cost-limit-for-unpriced-models -y`,
  then `validate --specs --strict`.
