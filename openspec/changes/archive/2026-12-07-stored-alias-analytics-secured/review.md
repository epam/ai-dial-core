## What shipped

A stored alias keeps `analyticsSecured` (or `analytics_secured`): `PUT /v1/aliases/public|platform/<name>` accepts it,
the blob and `GET` have `analyticsSecured: true` when set and no field otherwise, and the platform reload keeps it, so
the calls made through a stored alias are secured as for an alias of the config file. `aliases.md` lists the field in
the stored-alias body, the OpenAPI descriptions of `GET` and `PUT /v1/aliases/{bucket}/{path}` name it, and the
rollback steps in `analytics.md` cover stored aliases.

## Verification

- `StoredAliasesTest.keepsAnalyticsSecuredInEitherSpelling` and `blobHasAnalyticsSecuredAfterDefaultHeadersOnlyWhenTrue`,
  and `SecuredDeploymentAnalyticsLogApiTest.testSecuredStoredAlias` (scenario "Secured stored alias"): all three failed
  before the fix and pass after it.
- `./gradlew checkstyleMain checkstyleTest` and `:server:test` for `StoredAliasesTest`,
  `SecuredDeploymentAnalyticsLogApiTest`, `AliasPublicApiTest`, `AliasPlatformApiTest`, `AliasReloadApiTest`: 73 tests,
  all pass.

## Drift from design.md

None.

## Not done

None.
