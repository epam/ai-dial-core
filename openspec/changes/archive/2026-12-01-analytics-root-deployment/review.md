## What shipped

- Every analytics row carries `root_deployment`, after `deployment` and `parent_deployment` and before
  `execution_path`: the deployment or route the client called in the request that started the chain. All rows of one
  request carry the same value: an alias's target pass, a decided pass and its router row, an application's calls, the
  calls an interceptor makes and the calls below them, error rows, and a background Responses job's row. A row has none
  when Core answers a client's own call before it resolves the deployment (as it then has no `deployment`), or when the
  call's key has no root.
- The per-request key carries `rootDeployment`: a root request takes the first entry of its own call path (the router
  after a decision), read before the pass switches to an interceptor; every key minted below copies it; a key without
  a root leaves the field out. The background job record stores the value when the job starts.
- `docs/tracing.md`: the section "Root deployment in analytics" (sum `token_usage.deployment_price` by root, routes,
  interceptors, rows without a root) and the field's line in the error-row table.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `./gradlew :server:test` with `RootDeploymentAnalyticsLogApiTest`, `GfLogStoreTest`, `ApiKeyDataTest`,
  `RouterDecisionApiTest`, `AliasApiTest`, `ErrorRowsApiTest` and `DeploymentPostControllerTest`: pass.
- The full suite in CI (PR Workflow): green.
- `npx -y @fission-ai/openspec@1.14.3 validate analytics-root-deployment --strict` before the archive and
  `validate --specs --strict` after it: pass.

## Drift from design.md

- The helper is `ApiKeyData.resolveRootDeployment`, a verb phrase as `docs/CODE_STYLE.md` asks for a derived value.
- `rootDeployment` is left out of a stored key when it is null (`@JsonInclude(NON_NULL)`, as `budgetIndication` is), so
  a key without a root keeps the shape an older Core reads. The design's Code map says so.
- The scenario tests sit in the classes that already build each chain, plus `RootDeploymentAnalyticsLogApiTest`;
  `router-decision-interceptors.json` gained a `guard` model for the interceptor's own call.
- The spec gained two points the first draft left open: a client's own call refused before Core resolves the deployment
  has no root, as it has no `deployment`; and `app-to-model-accounting` now says what the key carries.

## Not done

- The backport to `release-0.51`, with `@JsonIgnoreProperties(ignoreUnknown = true)` on the per-request key and the
  upgrade line for the 0.51 release note (design.md, Migration Plan).
- Consumers, each a separate change: the `root_deployment` column and its ingest in DIAL Analytics, the chat BFF's
  spend breakdown by `root_deployment`, and the user portal's two-level package card.
