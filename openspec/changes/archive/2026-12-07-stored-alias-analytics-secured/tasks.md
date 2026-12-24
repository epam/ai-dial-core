# Tasks

## 1. Keep `analyticsSecured` on a stored alias

- [x] 1.1 In `StoredAliasesTest`, add: `fromRequest` keeps `analyticsSecured` and `analytics_secured`; `toJson` has
  `analyticsSecured: true` after `defaultHeaders` when set and no field when `false`. Fails before 1.3.
- [x] 1.2 In `SecuredDeploymentAnalyticsLogApiTest`, add scenario "Secured stored alias": a public and a platform
  stored alias to `m` with the flag; `PUT` `200`, `GET` has the flag, rows through them secured, direct row not.
  Fails before 1.3.
- [x] 1.3 In `StoredAliases`, add the field to `FIELDS` and `SPELLINGS`, write it in `toJson`, update the Javadoc and
  the error message. Verify: 1.1 and 1.2 pass.
- [x] 1.4 Docs: `aliases.md` says a stored alias takes `analyticsSecured`.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest`, `:server:test --tests` for `StoredAliasesTest`,
  `SecuredDeploymentAnalyticsLogApiTest`, `AliasPublicApiTest`, `AliasPlatformApiTest`, and
  `npx -y @fission-ai/openspec@1.14.3 validate stored-alias-analytics-secured --strict`.
