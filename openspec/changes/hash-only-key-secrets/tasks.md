# Tasks

## 1. Digest, prefix and the record shape

- [ ] 1.1 Add `KeySecrets` (`digest` = `HashUtil.sha256Hex`, `prefix` = first 4 symbols of a secret of at least 16,
  else null, and the helper that makes a `Key` hash-only); unit test `KeySecretsTest` covers the digest of a known
  value, 15 and 16 symbol secrets, and a blank secret
- [ ] 1.2 Add `secretDigest` and `secretPrefix` to `Key`, written and read by `BLOB_MAPPER` only (D5); unit test that
  `ProxyUtil.MAPPER` writes neither (a per-request `ApiKeyData` with such an `originalKey` has neither field) and that
  `BLOB_MAPPER` round-trips both
- [ ] 1.3 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "*KeySecretsTest" --tests "com.epam.aidial.core.server.ProxyContextTest"` pass

## 2. Digest map and the merged config

- [ ] 2.1 `ApiKeyStore`: key the map by digest; `getApiKeyData` digests the presented string once, then on a miss
  reads Redis with the raw string; `addOrUpdateKey` and `removeKey` take a digest; extend `ApiKeyStoreTest` (a file
  key and a blob key authenticate by their secrets, a per-request key still resolves from Redis, the duplicate warning
  fires on equal digests). `testPointWriteSurvivesConcurrentRebuildSwap` already fails on `development`, so check it
  against `development` before blaming this change
- [ ] 2.2 `MergedConfigStore.rebuildMergedConfig`: after `decryptManagedEntity`, make each blob key hash-only (from
  the record, or from the decrypted legacy `key`) and give each file key's merged copy its digest (D3, D8);
  `applyReplicaEvent` and `applyReplicaDelete` take the old digest from the snapshot; extend
  `MergedConfigStoreReplicaUpdateTest` (a rotation and a delete on a replica revoke by digest, a legacy record on a
  replica authenticates)
- [ ] 2.3 `KeyValidator`: compare `secretDigest` in `findUnboundKeys`, `validateIdNotHeldByFileKey` and the
  duplicate checks; extend `KeyValidatorTest` (file-key duplicate, migrated file key not counted unbound, id held by
  a file key with the same and a different secret)
- [ ] 2.4 Legacy scenarios in `MergedConfigStoreApiTest`, writing an encrypted blob directly: "Legacy record
  authenticates", "Update of a legacy record writes it hash-only", "Legacy secret rotated", "Legacy record deleted",
  and a legacy record whose `key` cannot be decrypted stays an invalid entity
- [ ] 2.5 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*ApiKeyStoreTest"
  --tests "*MergedConfigStoreReplicaUpdateTest" --tests "*MergedConfigStoreTest" --tests "*KeyValidatorTest"
  --tests "com.epam.aidial.core.server.MergedConfigStoreApiTest" --tests "*KeyBudgetBindingApiTest"` pass

## 3. Key API and the OBO gate

- [ ] 3.1 `ConfigResourceController.handlePut`: generate the secret on a create without `key` (D4); refuse a body with
  `secretDigest` (`400`) and drop `secretPrefix`; store the record hash-only; answer `{"name", "key"}` on create only;
  revoke the old digest on rotation; `handleDelete` revokes by the stored or in-memory digest; `projectItem` adds
  `secretPrefix` to a key read. Scenarios in `ConfigKeyTest`: "Key read shows the prefix only", "Short secret has no
  prefix", "Duplicate of a file key's secret", "Delete revokes the secret", "Blank secret rejected", "Digest in the
  body refused", "Prefix in the body ignored", "Generated secret returned once", "Supplied secret echoed on create",
  "Update answers no secret"; "Stored record holds the digest" in `ConfigEntityWriteApiTest`; the existing
  "Duplicate secret", "Rotation revokes the old secret", "Key update without the secret" and "New key authenticates at
  once" keep passing
- [ ] 3.2 `AppIdentityMatcher.matches` compares `app_identity` with the root key's `secretDigest` (D9); scenario "App
  identity matches an API-managed key" in `ExternalServiceOboCredentialsApiTest`, with the existing file-key case
  unchanged
- [ ] 3.3 Measure the per-request cost: time 1,000,000 `KeySecrets.digest` calls on a 32-symbol key in a throwaway
  harness (not committed) and record the time per call in review.md
- [ ] 3.4 `ConfigWriteResponse` gets an optional `key` and the `saveKey` `@ApiOperation` describes it; update
  `docs/open_api_core.yaml` to match and run `./gradlew :openapi-generator:lintMergedOpenApi` (deferred: needs the
  OpenAPI lint toolchain if it is not installed)
- [ ] 3.5 `docs/dynamic-settings/keys.md`: a section on API-managed key secrets (hash-only at rest, `secretPrefix`,
  the secret returned once on create, generation when `key` is left out, legacy records until #2553, the
  rollback and rolling-upgrade caution); check that `docs/key-migration.md` makes no claim about stored secrets that
  this change breaks
- [ ] 3.6 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.ConfigKeyTest" --tests "com.epam.aidial.core.server.ConfigEntityWriteApiTest"
  --tests "com.epam.aidial.core.server.ExternalServiceOboCredentialsApiTest" --tests
  "com.epam.aidial.core.server.KeyIdApiTest"` pass

## 4. Manifests and the file migration

- [ ] 4.1 `ConfigApplyService.applyKey` and `ConfigValidationService.validateOnly`: an update without `key` keeps the
  stored digest and prefix, and a create without `key` fails with `key is required to create a key` (D6); records are
  written hash-only and the old digest is revoked on rotation. Scenarios "Manifest update keeps the digest" and
  "Manifest create without a secret" in `AdminApplyApiTest`
- [ ] 4.2 `ConfigFileMigrateController.collectKeys` and `listBlobKeySecrets` compare digests (a legacy blob is
  decrypted and digested); scenario "Migrated file key stored as a digest" in `ConfigFileMigrateApiTest`, with the
  existing "Migrated key authenticates" and "Migrated key keeps its id" unchanged
- [ ] 4.3 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.AdminApplyApiTest" --tests "com.epam.aidial.core.server.ConfigFileMigrateApiTest"`
  pass, then `npx -y @fission-ai/openspec@1.14.3 validate hash-only-key-secrets --strict`
