# Tasks

## 1. The `scopes` field and its write rules

- [ ] 1.1 Add `Key.scopes` (`List<String>`, `@JsonInclude(NON_NULL)`) and the presence marker of design D3
  (`@JsonIgnore`, excluded from `equals`/`hashCode`, set by `setScopes`). Verify with a `config`-module unit test:
  binding `{"scopes": null}` sets the marker, binding `{}` does not, and serializing a key never writes the marker.
- [ ] 1.2 Add `KeyValidator.validateScopes` (null valid; empty or any value but `inference` gives
  `scopes must be a non-empty list of: inference`) and call it from `validateFileKeyIds`. Verify in `KeyValidatorTest`,
  and in `FileConfigStoreTest` for "Scopes of file keys / File key with an unknown scope".
- [ ] 1.3 In `ConfigResourceController.handlePut` (key branch): refuse invalid `scopes` with `400` and the DIAL error
  body (`invalid_request_error`, `invalid_scopes`, design D7). Default `["inference"]` on create when the marker is
  unset, and keep the stored `scopes` on update when it is unset. Verify in `ConfigKeyTest`: "Scope values / Empty
  list", "Unknown value"; "New keys default to the inference scope / Create without scopes"; "Scopes kept on update /
  Update of a scoped key without the field", "Update of an unrestricted key without the field", "Admin creates an
  unrestricted key"; "Scopes field on a key / Read a scoped key"; "Unrestricted key only by an admin / Non-admin asks
  for an unrestricted key".
- [ ] 1.4 Apply the same rules in `ConfigApplyService.applyKey` (prior key from the scratch config) and run
  `validateScopes` in `ConfigValidationService.validateOnly`. Verify in `AdminApplyApiTest` ("Apply creates a key
  without scopes", the apply half of "Manifest with an unknown value") and in `AdminValidateApiTest` (the validate
  half).
- [ ] 1.5 In `ConfigFileMigrateController.collectKeys`, put `"scopes": null` on the spec node of a file key without
  `scopes`. Verify in `ConfigFileMigrateApiTest`: "Scopes of file keys / Migration keeps an absent value".
- [ ] 1.6 Find the tests that create a key through `PUT /v1/keys/platform/...` or a `Key` manifest and then use it on a
  route outside the `inference` set. Give those keys `"scopes": null`, and list the classes changed in the PR
  description. Verify that `ConfigKeyTest`, `KeyIdApiTest`, `KeyBudgetBindingApiTest`, `ApiKeyBudgetApiTest`,
  `ApiKeyAnalyticsLogApiTest`, `BudgetPackageAnalyticsLogApiTest`, `ConfigEntityWriteApiTest`,
  `ConfigAdminFailClosedTest` and `AdminSystemImportApiTest` pass.
- [ ] 1.7 Document `scopes` in `docs/dynamic-settings/keys.md`: the value, the default on create, keep on update,
  `null` for unrestricted, file keys, and the rollback step of the Migration Plan. Add `invalid_scopes` to the 400
  section of `docs/error_codes.md`. Verify that the OpenAPI generator puts `scopes` in the `Key` schema (CI updates
  `docs/open_api_core.yaml`).
- [ ] 1.8 Run `./gradlew checkstyleMain checkstyleTest`, `./gradlew :config:test`, and `./gradlew :server:test` with
  `--tests` for `KeyValidatorTest`, `FileConfigStoreTest`, `ConfigKeyTest`, `AdminApplyApiTest`, `AdminValidateApiTest`,
  `ConfigFileMigrateApiTest` and the classes from 1.6.

## 2. The scope gate

- [ ] 2.1 Add the `inference` flag to `ControllerRoute` and `ControllerTemplate`, and list the admitted entries in
  `ControllerSelector` (design D4): the `InterfaceDefinition` routes, the application routes and the config-route
  fallback are admitted. Verify in `ControllerSelectorTest` with one case for every route entry, method and sample
  path, admitted or not. Every route the proposal lists is admitted, and `PUT /v1/user/budgets/default`,
  `GET /openai/toolsets`, `POST /v1/toolset/<id>/mcp` and `GET /v1/user/info` are not.
- [ ] 2.2 Add `@JsonIgnoreProperties("scopes")` to `ApiKeyData.originalKey` (design D5). Verify in `ApiKeyDataTest`
  that a serialized key data whose `originalKey` has `scopes` has no `scopes` in its JSON.
- [ ] 2.3 Add the gate to `Proxy.processAuthorizationResult` (design D1): no JWT, no per-request key, the
  `originalKey` has `scopes`, and either `scopes` lacks `inference` or the selected entry is not admitted. Refuse
  with `HttpException` `403` and the body of "Scope refusal body". Verify in the new `CredentialScopesApiTest`:
  "Scope gate on root calls" (all three scenarios, the first one under `off`, `shadow` and `enforce`); "Scope refusal
  body / Refusal on an outside route"; "Routes the inference scope admits" (all six scenarios, with MockWebServer as
  the origin); "Key without the inference scope / Stored key with a scope from a later version"; "Scopes field on a
  key / Key from the file config without scopes".
- [ ] 2.4 Verify "Calls with a per-request key are not gated / Application reads an attached file" and "Per-request
  key record without scopes / Record of a scoped key's call" in `CredentialScopesApiTest`: the application is a
  MockWebServer origin that reads the attached file with the per-request key it receives, and the test reads that
  key's Redis record.
- [ ] 2.5 Add `credential_inference_only` to the 403 section of `docs/error_codes.md`, with the admitted routes, and
  link it from the `scopes` entry in `docs/dynamic-settings/keys.md`. Verify that the list matches the admitted
  entries in `ControllerSelectorTest`.
- [ ] 2.6 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test` with `--tests` for
  `ControllerSelectorTest`, `ApiKeyDataTest`, `CredentialScopesApiTest`, `PerRequestPermissionsApiTest` and `FileApiTest`.

## Workflow follow-up

- Open a draft PR with `proposal.md` and the spec delta before applying (not a small change).
- Write `review.md`, archive with `npx -y @fission-ai/openspec@1.14.3 archive key-inference-scope -y`, then run
  `validate --specs --strict`.
