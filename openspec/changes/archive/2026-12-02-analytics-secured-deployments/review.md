## What shipped
- `deploymentSecured` (alias `deployment_secured`, default `false`, left out of the JSON when `false`) on every deployment type. A pass that serves a secured deployment writes its row without `request.body`, `response.body` and `assembled_response`; every other field is written.
- Down: the pass stays secured when it switches to an interceptor or a router's candidate, and the per-request key it mints carries `deploymentSecured: true`, so every pass reached with it is secured. An alias pass takes its alias's flag.
- Up: a secured pass marks its span and every ancestor in the trace's usage record (`securedBelow`, in the update `startSpan` already makes); a pass whose usage read finds the mark writes its row without bodies.
- Background jobs: `securedApiKey` at submit also covers a secured pass, and the job's row takes the mark from the usage read when it ends.
- Admin-managed on custom applications and toolsets: `honorDeploymentSecured` in `AdminManagedFieldsWriteMode`; toolset writes take the mode, and a toolset copy, move or publication keeps the destination's stored value.
- Docs: `models.md`, `applications.md`, `toolsets.md`, `interceptors.md`, `routers.md`, `aliases.md`, `keys.md`, a "Secured deployments" section in `analytics.md`, `org-units.md`, and the generated `open_api_core.yaml`.

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean. `:config:test`: pass.
- `SecuredDeploymentAnalyticsLogApiTest`, `DeploymentSecuredAdminFieldApiTest`, `SecuredSubjectAnalyticsLogApiTest`, `EmbeddedCallApiTest`, `EmbeddedOriginApiTest`, `ProxyContextTest`, `TokenStatsTrackerTest`, `RouterDecisionApiTest`, `BackgroundJobServiceTest`, `GfLogStoreTest`, `LogStoreTest`, `OrgUnitEditApiTest`, `ExternalServiceOboCredentialsApiTest`, `*PublicationApiTest`, `ToolSet*`, `Alias*`, `ConfigResource*`, `MergedConfigStore*`, `ConfigApply*`, `ApiKeyData*`: pass. `:openapi-generator:test`: pass.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: pass.

## Drift from design.md
An interceptor pass writes no row of its own, so the two interceptor scenarios check the rows of the model behind it and of a model it calls. The field is left out of the JSON when `false`, so existing payloads do not change; resources show it as `deployment_secured`. `copyToolSet` now writes under the lock with `computeResource` so a copy never carries the flag. A background job with no usage of its own now reads the usage record (one Redis read per such job). The origin-plugin test is in `EmbeddedCallApiTest`, the unit-role edit in `OrgUnitEditApiTest`, the other admin-managed tests in `DeploymentSecuredAdminFieldApiTest`.

## Not done
- The full suite was not run locally.
- `copyToolSet` still copies `forwardAuthToken` from the source (pre-existing).
