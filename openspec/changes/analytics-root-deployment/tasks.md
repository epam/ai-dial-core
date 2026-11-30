# Tasks

## 1. Tests first

- [ ] 1.1 New `RootDeploymentAnalyticsLogApiTest` (server, full stack) with one test per scenario of "Root deployment in
  the analytics row": direct call; application calling a model (the `EmbeddedCallApiTest` app and model);
  alias (`aliases.json`, `assistant` → `gpt-4-internal`); router in decision mode behind an alias
  (`budget-chain-coverage.json`: `strong` → router `r1` in decision mode → alias → model, all four rows); global
  interceptor (`global-interceptor-config.json`, `globalInterceptors: ["global"]`); deployment with its own
  interceptor (`m-int` behind `i2`, as in `RouterDecisionApiTest.chosenDeploymentBehindAnInterceptorRecordsTheDecision`,
  called directly); decided background job (as `RouterDecisionApiTest.backgroundResponsesJobDecidedAndRecorded`, both
  rows); unknown deployment (as `ErrorRowsApiTest.testUnknownDeployment`). They fail before 2.1.
- [ ] 1.2 `GfLogStoreTest`: `root_deployment` is written right after `parent_deployment`, and not written when the row
  has none.

## 2. Row field

- [ ] 2.1 `AnalyticsLogContext`: a `rootDeployment` field, set by the pass row from `ApiKeyData.pathOf(context)` and by
  the background job row from the record's `executionPath`, as the first entry that is not an interceptor in the config
  (the lookup `BudgetEnforcer.isChainBreak` does). The router row keeps the serving row's value. Verify: 1.1 passes.
- [ ] 2.2 `GfLogStore.doSave`: write `root_deployment` after `parent_deployment`, only when it is set. Verify: 1.2
  passes.
- [ ] 2.3 `docs/tracing.md`: a short "Root deployment in analytics" section after "Upstream in analytics" (what the
  field holds, interceptors skipped, absent for a root call to an unknown deployment, interceptor and deployment names
  that collide), and the `root_deployment` line in the error-row table.
- [ ] 2.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.RouterDecisionApiTest" --tests
  "com.epam.aidial.core.server.AliasApiTest" --tests "com.epam.aidial.core.server.ErrorRowsApiTest"` pass.

## Workflow follow-up

- `review.md`, archive, `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- After the merge to `development`: a backport PR to `release-0.51`.
