# Design

## Context

A stored alias's `PUT` body passes through a whitelist of fields; any other field answers `400`. The blob and `GET`
carry the fields the whitelist names, and the platform reload rebuilds a platform alias from them, so a field off the
list never reaches the alias pass. The alias pass already takes `analyticsSecured` from the alias, as a config alias's
does.

## Effect per request

None: one more boolean on the stored alias; calls read it from the alias already in hand.

## Code map

- `StoredAliases.FIELDS`, `SPELLINGS` — add `analyticsSecured` and `analytics_secured`; update the `fromRequest` error
  message and the class Javadoc.
- `StoredAliases.toJson` — write `analyticsSecured: true` when set, after `defaultHeaders`; absent otherwise.
- `MergedConfigStore.applyBlob` (`ALIAS`) and `AliasService` — read the blob through `toJson` / `Alias`; unchanged.
- `AliasPasses.build` — sets the pass's flag from the alias; unchanged.
- Tests: `StoredAliasesTest`; `SecuredDeploymentAnalyticsLogApiTest` (config `dial-config/secured-deployment.json`).
