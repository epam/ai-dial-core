# Tasks

## 1. The flag, down the chain

- [x] 1.1 Add `deploymentSecured` (boolean, default `false`, alias `deployment_secured`) to `Deployment.java`; verify a
      config entry and an application JSON with and without it deserialize, in a config-module test.
- [x] 1.2 Write `SecuredDeploymentAnalyticsLogApiTest.java` with its config, one test per scenario of "Secured
      deployments" that runs down the chain: `Secured model`, `Streamed call to a secured model`, `Secured application
      calls a model`, `Interceptor of a secured model`, `Secured interceptor`, `Secured router`, `Secured alias`,
      `Flag turned off`; verify they fail before 1.3.
- [x] 1.3 Add the sticky bit and `isDeploymentSecured` to `ProxyContext.java`, `deploymentSecured` to `ApiKeyData.java`
      (left out when `false`, set in `initFromContext`), and set the row's flag in `AnalyticsLogContext.java:from`;
      verify the tests of 1.2 pass, and a test in `ProxyContextTest.java` that a key without the flag serializes
      without the field.
- [x] 1.4 Add `Secured application served by an origin plugin` to `EmbeddedOriginApiTest.java`; verify it passes.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :config:test :server:test --tests
      "*SecuredDeploymentAnalyticsLogApiTest" --tests "*EmbeddedOriginApiTest" --tests "*ProxyContextTest" --tests
      "*SecuredSubjectAnalyticsLogApiTest" --tests "*LogStoreTest"`; verify all pass, `Key not secured` and `Call from
      an origin plugin` included.

## 2. Up the chain

- [x] 2.1 Add to `TokenStatsTrackerTest.java`: a secured span marks itself and every ancestor, a sibling stays
      unmarked, a span that is its own ancestor stops the walk; verify they fail before 2.2.
- [x] 2.2 Mark the span and its ancestors in `TraceContext.addSpan`, carry `securedBelow` in `UsageStats`, and set it on
      the context in `BaseDeploymentPostController.java:trackDeploymentStats` and `RouterDecisionFlow.java`; use it in
      `AnalyticsLogContext.java:from`; verify 2.1 passes.
- [x] 2.3 Add `Application calls a secured model`, `Two levels above` and `Sibling call after the secured one` to
      `SecuredDeploymentAnalyticsLogApiTest.java`; verify they pass.
- [x] 2.4 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*TokenStatsTracker*"
      --tests "*SecuredDeploymentAnalyticsLogApiTest" --tests "*RouterDecisionApiTest"`; verify all pass.

## 3. Background jobs

- [x] 3.1 Set `securedApiKey` in `BackgroundJobRecord.java:from` from `isSecured() || isDeploymentSecured()`, and take
      `securedBelow` from the usage read in `BackgroundJobService.java` into the job's row; add `Background job of a
      secured model` with the `RouterDecisionApiTest.java` background-job harness; verify it passes.
- [x] 3.2 Run `./gradlew checkstyleMain checkstyleTest` and the test classes of 3.1 with `--tests`; verify all pass.

## 4. Admin-managed on custom applications and toolsets

- [x] 4.1 Add the scenarios of "Admin-managed application fields" for `deploymentSecured` next to the existing ones in
      `ExternalServiceOboCredentialsApiTest.java` (or a new `DeploymentSecuredAdminFieldApiTest.java`), and `Public
      application secured by an admin` to `SecuredDeploymentAnalyticsLogApiTest.java`; verify they fail before 4.2.
- [x] 4.2 Add `honorDeploymentSecured` to `AdminManagedFieldsWriteMode.java` (`of` reads `deploymentSecured` /
      `deployment_secured`), apply it in `ApplicationService.java:prepareAdminManagedFields`, and pass the mode to
      `ToolSetService.java:writeToolSet` from `ResourceController.java`, `ConfigResourceController.java`, config apply
      and `PublicationService.java` as for applications; verify 4.1 passes.
- [x] 4.3 Run `./gradlew checkstyleMain checkstyleTest` and the test classes of 4.1 plus `*PublicationApiTest*` and
      `*ToolSet*ApiTest*` with `--tests`; verify all pass.

## 5. Docs

- [x] 5.1 Document `deploymentSecured` in `docs/dynamic-settings/models.md`, `applications.md`, `toolsets.md`,
      `interceptors.md`, `routers.md` and `aliases.md`, with its meaning per type; the rule (down and up, what stays in
      the row, the rows it cannot reach, the upgrade order) in `docs/dynamic-settings/analytics.md`; a link from the
      `secured` line of `keys.md`; the admin-managed list in `docs/org-units.md`; verify the links resolve.
- [x] 5.2 Add `deploymentSecured` to the application and toolset schemas in `docs/open_api_core.yaml`; verify
      `./gradlew :openapi-generator:test` passes.
- [x] 5.3 Run `npx -y @fission-ai/openspec@1.14.3 validate analytics-secured-deployments --strict`; verify it passes.
