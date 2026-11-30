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
  - Decided request behind an interceptor: `testDecidedRequestBehindAnInterceptor` (as
    `RouterDecisionApiTest.chosenDeploymentBehindAnInterceptorRecordsTheDecision`: `r1` chooses `m-int` behind `i2`;
    both rows).
  - Interceptor calling another model: `testInterceptorCallingAnotherModel` (`router-decision-interceptors.json` with a
    second model; the `i1` upstream, called for `gpt-4`, calls the second model with the key Core sent it, passes that
    call's own `i1` pass on with `interceptor`, then passes the `gpt-4` request on; the second model's row has
    `execution_path` `["i1", "i1", <model>]`).
  - Decided background job: `testDecidedBackgroundJob` (as
    `RouterDecisionApiTest.backgroundResponsesJobDecidedAndRecorded`, both rows).
  - Route: `testRoute` (a route of the base `aidial.config.json`, as `ConfigRouteTest` calls it).
  - Refused call: `testRefusedCall` (a model whose rate limit refuses the call with `429`, as `ErrorRowsApiTest` does).
  - Unknown deployment: `testUnknownDeployment` (as `ErrorRowsApiTest.testUnknownDeployment`).
  - Application calling an unknown deployment: `testApplicationCallingAnUnknownDeployment`.
- [ ] 1.2 `GfLogStoreTest`: `root_deployment` is written after `parent_deployment`, after `deployment` when the row has
  no parent, and not at all when the row has none; a row built from a `BackgroundJobRecord` carries the record's
  `rootDeployment`.
- [ ] 1.3 `ApiKeyDataTest`: a key minted from an incoming per-request key copies its `rootDeployment`; a key minted on a
  root request takes the router of a decided pass, else the deployment or route; the field survives a JSON round trip;
  a stored key without it decodes with none.
- [ ] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.data.ApiKeyDataTest"` compile,
  and the new tests fail only on the missing field.

## 2. Root on the key and in the row

- [ ] 2.1 `ApiKeyData`: the `rootDeployment` field; `initFromContext` copies it from an incoming per-request key, and on
  a root request sets the pass's name; a static helper gives the root of a pass (the incoming key's value, or on a root
  request the router of a decided pass, else the deployment or route). Verify: 1.3 passes.
- [ ] 2.2 `BaseInterceptorController.handle`: on a root request, take the root from the helper of 2.1 (the router of a
  decided pass, else the deployment) before `context.setDeployment(interceptor)`, and set it on the interceptor's key
  after `initFromContext`. Verify: `testGlobalInterceptor`, `testDeploymentWithItsOwnInterceptor`,
  `testDecidedRequestBehindAnInterceptor` and `testInterceptorCallingAnotherModel` pass.
- [ ] 2.3 `BackgroundJobRecord`: a `rootDeployment` component, set in `from` beside `upstreamId`. Verify:
  `testDecidedBackgroundJob` passes.
- [ ] 2.4 `AnalyticsLogContext`: a `rootDeployment` field, set by the pass row from the helper of 2.1 and by the job
  row from the record; the router row keeps the serving row's value. Verify: 1.1 passes.
- [ ] 2.5 `GfLogStore.doSave`: write `root_deployment` after `parent_deployment`, or after `deployment` when there is
  no parent, only when it is set. Verify: 1.2 passes.
- [ ] 2.6 `docs/tracing.md`: a short "Root deployment in analytics" section after "Upstream in analytics" (what the
  field holds, that every row of one request carries it, calls an interceptor makes included, that a route can be a
  root, and that a root call to an unknown deployment has none), and the `root_deployment` line in the error-row table.
- [ ] 2.7 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.data.ApiKeyDataTest" --tests
  "com.epam.aidial.core.server.RouterDecisionApiTest" --tests "com.epam.aidial.core.server.AliasApiTest" --tests
  "com.epam.aidial.core.server.ErrorRowsApiTest"` pass.

## Workflow follow-up

- `review.md`, archive, `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- After the merge to `development`: a backport PR to `release-0.51` with `rootDeployment` and
  `@JsonIgnoreProperties(ignoreUnknown = true)` on `ApiKeyData`, and the upgrade line for the 0.51 release note
  (design.md, Migration Plan).
