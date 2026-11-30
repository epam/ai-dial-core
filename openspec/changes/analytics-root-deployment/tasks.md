# Tasks

## 1. Tests first

- [ ] 1.1 New `RootDeploymentAnalyticsLogApiTest` (server, full stack, rows from `analyticsRows`), one method per
  scenario of "Root deployment in the analytics row". They fail before group 2.
  - Direct call: `testDirectCall`.
  - Application calling a model: `testApplicationCallingAModel` (an application whose upstream calls a model with the
    key Core sent it, as the `app-child` cases of `ErrorRowsApiTest` do).
  - Alias: `testAlias` (`aliases.json`, `assistant` → `gpt-4-internal`).
  - Router in decision mode behind an alias: `testRouterBehindAlias` (`budget-chain-coverage.json`: `strong` → router
    `r1` → alias → model; enforce mode, so call with API key `proxyKey1`; all four rows).
  - Global interceptor: `testGlobalInterceptor` (`router-decision-interceptors.json`, `globalInterceptors: ["i1"]`,
    model `gpt-4`).
  - Deployment with its own interceptor: `testDeploymentWithItsOwnInterceptor` (`m-int` behind `i2`, as in
    `RouterDecisionApiTest.chosenDeploymentBehindAnInterceptorRecordsTheDecision`, called directly).
  - Interceptor calling another model: `testInterceptorCallingAnotherModel` (the `i1` upstream calls a second model with
    the key Core sent it before it calls `interceptor`).
  - Decided background job: `testDecidedBackgroundJob` (as
    `RouterDecisionApiTest.backgroundResponsesJobDecidedAndRecorded`, both rows).
  - Route: `testRoute` (a route of the base `aidial.config.json`, as `ConfigRouteTest` calls it).
  - Refused call: `testRefusedCall` (a model whose rate limit refuses the call with `429`, as `ErrorRowsApiTest` does).
  - Unknown deployment: `testUnknownDeployment` (as `ErrorRowsApiTest.testUnknownDeployment`).
  - Application calling an unknown deployment: `testApplicationCallingAnUnknownDeployment`.
- [ ] 1.2 `GfLogStoreTest`: `root_deployment` is written after `parent_deployment`, after `deployment` when the row has
  no parent, and not at all when the row has none.
- [ ] 1.3 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest"` compile, and the new tests fail only on the missing field.

## 2. Row field

- [ ] 2.1 `AnalyticsLogContext`: a `rootDeployment` field. The pass row takes the first entry of
  `ApiKeyData.pathOf(context)` that is not an interceptor (the `config.getInterceptors().containsKey(name)` clause of
  `BudgetEnforcer.isChainBreak`, not the whole method). When the incoming key's path holds only interceptors, it takes
  that key's `initialDeployment` instead. The background job row reads the record's `executionPath` with the config at
  job end; its `from` gets the config, and its calls in `GfLogStoreTest` change with it. The router row keeps the
  serving row's value. Verify: 1.1 passes.
- [ ] 2.2 `GfLogStore.doSave`: write `root_deployment` after `parent_deployment`, or after `deployment` when there is
  no parent, only when it is set. Verify: 1.2 passes.
- [ ] 2.3 `docs/tracing.md`: a short "Root deployment in analytics" section after "Upstream in analytics". It says what
  the field holds, that interceptors are skipped and an interceptor's own call counts under the deployment it stands in
  front of, that a call below an application an interceptor called keeps that application, that a route can be a root,
  and that a root call to an unknown deployment has none. Also the `root_deployment` line in the error-row table.
- [ ] 2.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.RouterDecisionApiTest" --tests
  "com.epam.aidial.core.server.AliasApiTest" --tests "com.epam.aidial.core.server.ErrorRowsApiTest"` pass.

## Workflow follow-up

- `review.md`, archive, `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- After the merge to `development`: a backport PR to `release-0.51`.
