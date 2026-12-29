# Tasks

## 1. Tests first

- [x] 1.1 One full-stack test per scenario of "Root deployment in the analytics row", in the class that already builds
  the chain. They fail before group 2.
  - Direct call: `RootDeploymentAnalyticsLogApiTest.testDirectCall`.
  - Application calling a model: `RootDeploymentAnalyticsLogApiTest.testApplicationCallingModel`.
  - Alias: `AliasApiTest.targetRowNamesTheAliasAsItsParent`.
  - Router in decision mode behind an alias: `RouterDecisionApiTest.rootOfAliasOverRouterOverAlias`
    (`router-decision-interceptors.json`: `strong` → router `r-tier` → `alias-gpt` → `gpt-4`, all four rows).
  - Global interceptor: `RouterDecisionApiTest.rootOfCallBehindGlobalInterceptor`.
  - Deployment with its own interceptor: `RouterDecisionApiTest.rootOfDeploymentWithItsOwnInterceptor` (`m-int`
    behind `i2`, called directly).
  - Decided request behind an interceptor: `RouterDecisionApiTest.chosenDeploymentBehindAnInterceptorRecordsTheDecision`.
  - Interceptor calling another model: `RouterDecisionApiTest.rootOfInterceptorsOwnCall` (a `guard` model added to
    `router-decision-interceptors.json`; `i1`, called for `gpt-4`, calls `guard` with the key Core sent it).
  - Decided background job: `RouterDecisionApiTest.backgroundResponsesJobDecidedAndRecorded`.
  - Route: `RootDeploymentAnalyticsLogApiTest.testRoute` (`route-rate` of the base `aidial.config.json`).
  - Refused call: `ErrorRowsApiTest.testRateLimit`.
  - Unknown deployment: `RootDeploymentAnalyticsLogApiTest.testUnknownDeployment`.
  - Forbidden deployment: `ErrorRowsApiTest.testForbiddenDeployment`.
  - Application calling an unknown deployment: `RootDeploymentAnalyticsLogApiTest.testApplicationCallingAnUnknownDeployment`.
  - `app-to-model-accounting` "Root deployment in the key": root key, root key after a decision and child key in
    `ApiKeyDataTest` (1.3); interceptor key in `RouterDecisionApiTest.rootOfCallBehindGlobalInterceptor`.
- [x] 1.2 `GfLogStoreTest`: `root_deployment` is written after `parent_deployment`, after `deployment` when the row has
  no parent, and not at all when the row has none; a row built from a `BackgroundJobRecord` carries the record's
  `rootDeployment`.
- [x] 1.3 `ApiKeyDataTest`: a key minted from an incoming per-request key copies its `rootDeployment`; a key minted on a
  root request takes the first entry of its call path; the field survives a JSON round trip; a stored key without it
  decodes with none.
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.data.ApiKeyDataTest"` compile,
  and the new tests fail only on the missing field.

## 2. Root on the key and in the row

- [x] 2.1 `ApiKeyData`: the `rootDeployment` field; a static helper gives the root of a pass (the incoming per-request
  key's value, or on a root request the first entry of `pathOf(context)`); `initFromContext` sets the field from it.
  Verify: 1.3 passes.
- [x] 2.2 `BaseInterceptorController.handle`: on a root request, read the helper of 2.1 before
  `context.setDeployment(interceptor)`, and set the value on the interceptor's key after `initFromContext`. Verify:
  `RouterDecisionApiTest` `rootOfCallBehindGlobalInterceptor`, `rootOfDeploymentWithItsOwnInterceptor`,
  `chosenDeploymentBehindAnInterceptorRecordsTheDecision` and `rootOfInterceptorsOwnCall` pass.
- [x] 2.3 `BackgroundJobRecord`: a `rootDeployment` component, set in `from` beside `upstreamId`. Verify:
  `RouterDecisionApiTest.backgroundResponsesJobDecidedAndRecorded` passes.
- [x] 2.4 `AnalyticsLogContext`: a `rootDeployment` field, set by the pass row from the helper of 2.1 and by the job
  row from the record; the router row keeps the serving row's value. Verify: 1.1 passes.
- [x] 2.5 `GfLogStore.doSave`: write `root_deployment` after `parent_deployment`, or after `deployment` when there is
  no parent, only when it is set. Verify: 1.2 passes.
- [x] 2.6 `docs/tracing.md`: a short "Root deployment in analytics" section after "Upstream in analytics" (what the
  field holds, that every row of one request carries it, calls an interceptor makes included, that a route can be a
  root, and that a root call to an unknown deployment has none), and the `root_deployment` line in the error-row table.
- [x] 2.7 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.RootDeploymentAnalyticsLogApiTest" --tests
  "com.epam.aidial.core.server.log.GfLogStoreTest" --tests "com.epam.aidial.core.server.data.ApiKeyDataTest" --tests
  "com.epam.aidial.core.server.RouterDecisionApiTest" --tests "com.epam.aidial.core.server.AliasApiTest" --tests
  "com.epam.aidial.core.server.ErrorRowsApiTest"` pass.

## Workflow follow-up

- `review.md`, archive, `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- After the merge to `development`: a backport PR to `release-0.51` with `rootDeployment` and
  `@JsonIgnoreProperties(ignoreUnknown = true)` on `ApiKeyData`, and the upgrade line for the 0.51 release note
  (design.md, Migration Plan).
