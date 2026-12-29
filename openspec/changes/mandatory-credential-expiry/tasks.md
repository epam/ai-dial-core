# Tasks

## 1. The field, the setting and the write checks

- [ ] 1.1 Add `Key.expiresAt` (`String`, `@JsonInclude(NON_NULL)`) and `CredentialExpirySettings` (`globalKeyMaxDays`,
  default `365`, below `1` refused) with the `credentialExpiry` block in the built-in `aidial.settings.json`. Wire
  it in `AiDial` to `MergedConfigStore`, `ConfigApplyService` and `ConfigValidationService`. Cover with the new
  `config/CredentialExpirySettingsTest` (default, a set value, `0` refused with a message naming the setting:
  scenario "Setting below one") and verify it passes.
- [ ] 1.2 Add `KeyValidator.validateExpiry` (missing, malformed, past, beyond the maximum; a value equal to the
  stored one as an instant is not checked against the clock) and the format check in `validateFileKeyIds`. Cover with
  `config/KeyValidatorTest` cases for each refusal, the unchanged passed value, a legacy key given its first value, a
  file key with a malformed value (message without the secret), and verify it passes.
- [ ] 1.3 Call `validateExpiry` from `ConfigResourceController.handlePut` (`rejectInvalidExpiry`, `400`),
  `ConfigApplyService.applyKey` and the `AdminKeyManifest` case of `ConfigValidationService.validateOnly` (`FAILED`).
  Rename `isBudgetRequiredByMode` to `isMigration` (inverted) so the file migration skips both checks.
- [ ] 1.4 Integration tests in the new `CredentialExpiryApiTest` for the scenarios of "Expiry field on the key" (Key
  written with an expiry, Malformed expiry), "Expiry required on every key write" (Key without an expiry in off, in
  enforce, Manifest without an expiry, Validate predicts the refusal, Migration of a file key without an expiry) and
  "Expiry within the maximum lifetime" (Beyond the maximum, Within the maximum, Expiry in the past, Legacy key given
  an expiry). Make the legacy blob key with the file migration. Verify they pass.
- [ ] 1.5 Give the key bodies of the existing key-writing tests an `expiresAt` a few days from now:
  `ConfigEntityWriteApiTest` (config-store "New key authenticates at once"), `ConfigKeyTest`, `KeyIdApiTest`,
  `KeyBudgetBindingApiTest`, `ApiKeyBudgetApiTest`, `ApiKeyAnalyticsLogApiTest`, `BudgetPackageAnalyticsLogApiTest`,
  `AdminApplyApiTest`, `AdminValidateApiTest`, `AdminSystemImportApiTest`, `ConfigAdminFailClosedTest`. Verify they
  pass.
- [ ] 1.6 Document `expiresAt` and the write rules in `docs/dynamic-settings/keys.md` (the field, and an "Expiry of a
  key" section that covers the migration exemption and file keys). Add the key-write `400` items to
  `docs/error_codes.md` and the `credentialExpiry.globalKeyMaxDays` row to the static settings table in `README.md`.
- [ ] 1.7 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.config.CredentialExpirySettingsTest" --tests "com.epam.aidial.core.server.config.KeyValidatorTest"
  --tests "com.epam.aidial.core.server.CredentialExpiryApiTest" --tests "com.epam.aidial.core.server.ConfigEntityWriteApiTest"
  --tests "com.epam.aidial.core.server.ConfigKeyTest" --tests "com.epam.aidial.core.server.KeyIdApiTest"
  --tests "com.epam.aidial.core.server.KeyBudgetBindingApiTest" --tests "com.epam.aidial.core.server.ApiKeyBudgetApiTest"
  --tests "com.epam.aidial.core.server.ApiKeyAnalyticsLogApiTest" --tests "com.epam.aidial.core.server.BudgetPackageAnalyticsLogApiTest"
  --tests "com.epam.aidial.core.server.AdminApplyApiTest" --tests "com.epam.aidial.core.server.AdminValidateApiTest"
  --tests "com.epam.aidial.core.server.AdminSystemImportApiTest" --tests "com.epam.aidial.core.server.ConfigAdminFailClosedTest"
  --tests "com.epam.aidial.core.server.ConfigFileMigrateApiTest"`.

## 2. The expired key at call time

- [ ] 2.1 Add `KeyValidator.isExpired` (absent: not expired; unparseable: expired) and `CredentialExpiredException`
  (`401`, `ErrorData` body with code `credential_expired`, `Content-Type: application/json`). Refuse an expired
  project key in `ApiKeyStore.getApiKeyData` before the IP check. Cover with `KeyValidatorTest` and
  `security/ApiKeyStoreTest` (expired key refused with that body and no Redis call, unexpired and legacy keys pass,
  expired key from a forbidden IP gets `401`) and verify they pass.
- [ ] 2.2 Let `Proxy.authorizeRequest` pass a `CredentialExpiredException` through the `.recover` of the
  `Authorization` branch. Make `MergedConfigStore.copyWithoutId` copy `expiresAt`, with a unit test that a released
  file key keeps its expiry.
- [ ] 2.3 Integration tests in `CredentialExpiryApiTest` (`dial-config/credential-expiry.json` with an expired, an
  unexpired and a legacy file key, mode `shadow`) for "Expired key refused" (Expired key, Expired key in the
  Authorization header, Unexpired key, Legacy key without an expiry), "File key expiry" (Expired file key; Malformed
  file key expiry as a `FileConfigStore` load test) and "Update that keeps a passed expiry" (the expired file key
  migrated, then re-`PUT` with the same `expiresAt`). Verify they pass.
- [ ] 2.4 Document the `401` `credential_expired` in `docs/error_codes.md`, and in `docs/dynamic-settings/keys.md` what
  happens at call time: the per-request keys of a chain that started before the expiry are not refused.
- [ ] 2.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.config.KeyValidatorTest" --tests "com.epam.aidial.core.server.security.ApiKeyStoreTest"
  --tests "com.epam.aidial.core.server.CredentialExpiryApiTest" --tests "com.epam.aidial.core.server.ProxyTest"`.

## 3. The guard staged by mode

- [ ] 3.1 Add `KeyValidator.findKeysWithoutExpiry`, which shares the migrated-file-key exemption and the naming of
  `findUnboundKeys`. Add `MergedConfigStore.checkKeysWithoutExpiry`, called right after `checkUnboundKeys` in
  `rebuildMergedConfig`, and extend `findEnforceBlocker`. Cover with the new `config/KeyExpiryGuardTest` (keys named
  without their secret, migrated file key not counted, `enforce` throws naming the key: scenario "Enforce at
  startup", `shadow` and `off` take the config: scenario "Off neither lists nor refuses") and verify it passes.
- [ ] 3.2 Give the file keys of the `enforce` test configs a far `expiresAt` (`api-key-budgets.json`,
  `budget-chain-coverage.json`, `decisions-budget.json`, `budget-resolution.json`, `budget-resolution-no-walk.json`,
  `budget-spend-caps.json`).
- [ ] 3.3 Integration tests in `CredentialExpiryApiTest` for "Keys without an expiry at boot and reload" (Shadow lists
  keys without an expiry, through the key still authenticating; Migrated file key; Switching to enforce answering
  `409` naming the key). Verify they pass.
- [ ] 3.4 Document the guard in `docs/dynamic-settings/keys.md` ("Expiry of a key", next to the unbound-keys rule) and
  the `409` settings write in `docs/error_codes.md`. Write the upgrade steps of design.md's Migration Plan into
  `keys.md`: switch to `shadow` before upgrading from `enforce`, and roll back only before any key has an expiry.
- [ ] 3.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.config.KeyExpiryGuardTest" --tests "com.epam.aidial.core.server.config.UnboundKeysGuardTest"
  --tests "com.epam.aidial.core.server.CredentialExpiryApiTest" --tests "com.epam.aidial.core.server.KeyBudgetBindingApiTest"
  --tests "com.epam.aidial.core.server.ApiKeyBudgetApiTest" --tests "com.epam.aidial.core.server.BudgetDiscoveryApiTest"
  --tests "com.epam.aidial.core.server.BudgetPackageAnalyticsLogApiTest" --tests "com.epam.aidial.core.server.BudgetChainCoverageApiTest"
  --tests "com.epam.aidial.core.server.BudgetCapsApiTest" --tests "com.epam.aidial.core.server.BudgetPerShapesApiTest"
  --tests "com.epam.aidial.core.server.DecisionsBudgetApiTest" --tests "com.epam.aidial.core.server.BudgetResolutionApiTest"
  --tests "com.epam.aidial.core.server.BudgetSpendCapsApiTest" --tests "com.epam.aidial.core.server.BudgetAnalyticsLogApiTest"
  --tests "com.epam.aidial.core.server.ErrorRowsApiTest" --tests "com.epam.aidial.core.server.CostObjectAnalyticsLogApiTest"
  --tests "com.epam.aidial.core.server.DefaultBudgetApiTest"` (every test class that loads a config of 3.2).
- [ ] 3.6 Run `npx -y @fission-ai/openspec@1.14.3 validate mandatory-credential-expiry --strict`.

## Workflow follow-up

- Open a draft PR with `proposal.md` and the spec deltas before applying, as CLAUDE.md asks for a change that is not
  small.
- Write `review.md`, archive with `npx -y @fission-ai/openspec@1.14.3 archive mandatory-credential-expiry -y`, then
  `validate --specs --strict`.
