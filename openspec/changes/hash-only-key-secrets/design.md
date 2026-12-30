# Design

## Context

An API-managed key is a blob `keys/platform/<name>` whose `key` field holds the secret encrypted as `ENC[...]`. On
every full rebuild Core decrypts it, and `ApiKeyStore` keeps an in-memory map from the plaintext secret to the key's
data. File keys join the same map under their plaintext map key. A call that presents a key looks the presented
string up in that map, and on a miss treats it as a per-request key in Redis. The key `PUT` and `DELETE`, the apply
path and the replica event path decrypt the stored record to find the old secret: to revoke it on rotation and delete,
and to refuse a secret another key holds (`409`). The file migration decrypts every blob key to skip file keys already
moved, and the OBO gate (`AppIdentityMatcher`) compares an application's `app_identity` with the SHA-256 hex of the
caller's decrypted secret.

## Decisions

### D1. The digest is the plain SHA-256 hex of the secret
`secretDigest` is `HashUtil.sha256Hex(secret)`, the function `app_identity` already uses for keys. The map lookup must
be deterministic, and it runs on every key call, so the hash must be cheap. Generated secrets have 192 bits of entropy,
so guessing one from its digest is not feasible.
**Rejected: HMAC with a pepper held by Core** - it protects weak secrets an admin chose, but it adds a secret that
must never be lost or rotated, since losing or rotating it locks out every key. It also breaks the equality with the
`app_identity` values already stored in applications.
**Rejected: a slow hash (bcrypt, Argon2)** - salted, so it cannot be a map key, and too slow to run on every call.

### D2. `ApiKeyStore` is keyed by digest, and every presented key is digested once
`getApiKeyData` digests the presented string, looks the digest up, and on a miss reads Redis with the raw string as
it does today: per-request keys are random and short-lived, and their Redis records stay as they are. The full
rebuild keys file keys by the digest of their map key and blob keys by `secretDigest`. `addOrUpdateKey` and `removeKey`
take a digest. The duplicate warning on rebuild compares digests.
**Rejected: two maps, plaintext for file keys and digest for blob keys** - two lookups per call, and the plaintext map
would keep the old shape for no gain.

### D3. Every key in the merged config carries its digest, and blob keys no longer hold the secret in memory
When a blob key is added to the merged config, Core sets `secretDigest` and `secretPrefix`: from the record, or for a
legacy record from the decrypted `key` (D8). It then clears `key`. A file key gets `secretDigest` computed from its map
key at the merge, on a copy, the way `releaseFileKeyIdsHeldByBlobKeys` copies file keys today. Every check that
compares secrets then compares `secretDigest`: the `409` duplicate check, the file-key id check
(`validateIdNotHeldByFileKey`), the unbound-key count that skips a migrated file key, the file migration's "already in
blob", and the revoke on rotation and delete (the old digest comes from the stored record or the in-memory snapshot,
with no decrypt for a hash-only record).
**Rejected: digest on each comparison** - every write would hash every file key, and the secret would stay in memory
for blob keys.

### D4. A key create answers the secret, supplied or generated
The `PUT` arm that found no stored blob answers `{"name", "key"}`. When the body has no `key`, Core takes
`ApiKeyGenerator.generateKey()` (32 symbols, the per-request key alphabet). The secret is in the HTTP answer only.
Core does not log it and writes it to no record.
**Rejected: echo only a generated secret** - a client would need two code paths, and echoing a secret the admin just
sent reveals nothing new.
**Rejected: generate on update when `key` is `null`** - `null` already means "keep the stored secret" (Omitted secret
preserved), so it cannot also mean "rotate".

### D5. `secretDigest` and `secretPrefix` are blob-only fields; the key read adds `secretPrefix` itself
Both fields are written and read by `BLOB_MAPPER` only, the way `@EncryptedField` makes `key` blob-visible
(`EncryptedFieldAnnotationIntrospector`). `ProxyUtil.MAPPER` never writes them. `projectItem` adds `secretPrefix` to
a key read. The per-request key in Redis embeds the root `Key` through `ProxyUtil.MAPPER`, and that mapper fails on
unknown properties, so a serialized field would make an older pod refuse every per-request key of a key chain during
a rolling upgrade (the reason `Key.id` and `Key.uid` are never serialized). The `PUT` and manifest paths refuse a body
that has `secretDigest`, and drop `secretPrefix` before binding.
**Rejected: `@JsonProperty(access = READ_ONLY)` on `secretPrefix`** - it would be serialized into per-request keys.
**Rejected: accept `secretDigest` from a body** - an admin could then install a digest without ever holding the
secret, and digests would become a second way to import keys, outside this change.

### D6. A `Key` manifest update may omit `key`; a create may not
`applyKey` and `validateOnly` read the stored record from the scratch config. When it exists and the manifest has
no `key`, they keep its `secretDigest` and `secretPrefix`. When it does not exist, the entry fails. Without this, a key
whose secret Core generated could never go through apply again without a rotation. A batch result never carries a
secret, so a batch cannot generate one.
**Rejected: generate in apply and return the secret in the entry result** - results are shown and kept by deployment
tools as reports, and a secret does not belong in them.
**Rejected: keep `key` required on every manifest** - see above. Generated secrets would be locked out of apply.

### D7. `secretPrefix` is the first 4 symbols, and only for a secret of at least 16
For a generated secret, 4 of 32 symbols reveal 24 of 192 bits. Admins have always been free to choose short secrets
(`proxyKey1`), and 4 symbols of a 9-symbol secret would reveal almost half of it, so such a secret gets no prefix.
**Rejected: always the first 4 symbols** - too much of a short secret.
**Rejected: 8 symbols** - the epic's example `dial-3kF9` assumes a brand prefix that this change does not add. Without
one, 8 symbols are a quarter of a generated secret.

### D8. A legacy record is digested at load and rewritten only by a write
A record without `secretDigest` and with an encrypted `key` is decrypted where it is today (`decryptManagedEntity`),
then D3 applies. Core never writes at load. A `PUT` or manifest that touches the record gets the merged plaintext from
the preserve-on-omit path (or the new `key`), so it computes the digest and stores the record hash-only. A record with
both fields authenticates by `secretDigest` and is written hash-only on its next write.
**Rejected: rewrite legacy records during the rebuild** - every pod would write the same blobs concurrently. Bulk
rewrite is #2553's migration, with its own dry run.
**Rejected: refuse legacy records** - every existing key would stop working on upgrade.

### D9. The OBO gate compares `app_identity` with the caller key's `secretDigest`
The root key in the call context carries `secretDigest` (D3), and D1 makes it equal to the old
`sha256Hex(key.getKey())`. A per-request key's embedded `Key` never had the secret and does not get the digest (D5),
so only a direct key caller can match, as today.
**Rejected: digest the presented string again in the gate** - the gate has the context, not the header, and D3
already gives the value.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Key secret at rest | `key: ENC[...]` | `secretDigest` and `secretPrefix`, no secret | Key secret stored as a digest |
| Key read | no secret fields | adds `secretPrefix` | Secrets masked on read |
| Key create without `key` | `400` | `200`, Core generates the secret | Key secrets |
| Key create answer | `{"name"}` | `{"name", "key"}` | Key secret shown once at creation |
| Body with `secretDigest` | `400` (unknown property) | `400` | Key secret stored as a digest |
| `Key` manifest update without `key` | failed, `Key.key must be provided explicitly` | applied, stored digest kept | Key manifest without a secret |
| `Key` manifest create without `key` | failed, `Key.key must be provided explicitly` | failed, `key is required to create a key` | Key manifest without a secret |
| Legacy encrypted record | authenticates | authenticates, read shows `secretPrefix` | Legacy encrypted key secret |

## Effect per request

| Call | Today | After | Measured by |
|------|-------|-------|-------------|
| Call with an `Api-key` (global or per-request key) | one map lookup by the presented string | one SHA-256 of the presented string (about 32 bytes), then the same lookup; the Redis read on a miss is unchanged | task 3.3 |
| JWT call | none | none | - |
| Key write (`PUT`, `DELETE`, manifest) | one blob read and one decrypt of the stored record | the same blob read, with no decrypt for a hash-only record | - |
| Full rebuild | one decrypt per blob key | the same decrypts for legacy records, none for hash-only ones, plus one SHA-256 per key | - |

## Risks / Trade-offs

- [A rollback to an older Core cannot authenticate hash-only records, and a parse failure makes them invalid
  entities there] → The operator docs say so. Before rolling back, the operator re-creates those keys with known
  secrets, or rolls back only before any key write.
- [During a rolling upgrade, a key created or updated on a new pod is an invalid entity on old pods] → Write keys only
  after the rollout ends. Old pods keep authenticating untouched legacy records.
- [An admin-chosen weak secret can be guessed from a leaked digest] → Generated secrets are the default when `key` is
  left out. A minimum secret length is out of scope.
- [The create answer carries the secret] → Core logs no response bodies. The answer is the only copy, by design.

## Migration Plan

No data migration in this change. Legacy records keep their encrypted `key` until they are written through the API or
until #2553 rewrites them. Deploy: finish the rollout before writing keys. Rollback: see Risks. Keys written after the
upgrade must be re-created with a known secret.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Key.java` - `key` (body input, and the legacy encrypted value;
  keeps `@EncryptedField` so legacy records decrypt), new `secretDigest` and `secretPrefix`.
- `server/.../util/HashUtil.java:sha256Hex` - the digest (D1).
- `server/.../security/ApiKeyGenerator.java:generateKey` - the generated secret (D4).
- New `server/.../security/KeySecrets.java` - `digest`, `prefix` (D7), and the helper that makes a `Key` hash-only:
  sets both fields from `key` and clears `key`.
- `server/.../util/EncryptedFieldAnnotationIntrospector.java`, `util/EncryptedFieldBlobModifier.java`,
  `service/config/ConfigEntityCodec.java:BLOB_MAPPER`, `util/ProxyUtil.java:MAPPER` - blob-only visibility (D5).
- `server/.../security/ApiKeyStore.java:getApiKeyData`, `addProjectKeys`, `addProjectKeysLocked`,
  `putAndWarnOnDuplicateSecret`, `addOrUpdateKey`, `removeKey` - the digest map (D2).
- `server/.../config/MergedConfigStore.java:rebuildMergedConfig` (the `PROJECT_KEY` branch after
  `decryptManagedEntity`), `releaseFileKeyIdsHeldByBlobKeys`, `copyWithoutId`, `applyReplicaEvent`,
  `applyReplicaDelete` - digests in the merged config and on replicas (D3, D8).
- `server/.../config/KeyValidator.java:findUnboundKeys`, `validateIdNotHeldByFileKey`, `validateRequiredFields`,
  `validateSecretNotTaken`, `isKeySecretChangedAndTakenByAnotherKey`, `isKeySecretTakenByAnotherKey` - digest
  comparisons. The required `key` is checked only on create (D3, D6).
- `server/.../config/SecretFieldProcessor.java:decryptFields`, `mergePreservingOmittedSecrets` - the legacy decrypt
  and preserve-on-omit (D8).
- `server/.../controller/ConfigResourceController.java:handlePut`, `handleDelete`, `rejectDuplicateKeySecret`,
  `rejectForeignKeyId`, `validateKeyForApiWrite`, `apiKeyData`, `createNameEnvelope`, `projectItem`,
  `ConfigWriteResponse`, and the `saveKey` `@ApiOperation` - create answer, generation, revoke by digest, the read
  (D4, D5).
- `server/.../service/config/ConfigApplyService.java:applyKey`,
  `service/config/ConfigValidationService.java:validateOnly` - manifests (D6).
- `server/.../controller/ConfigFileMigrateController.java:collectKeys`, `listBlobKeySecrets` - "already in blob" by
  digest (D3).
- `server/.../security/AppIdentityMatcher.java:matches` - the OBO gate (D9).
- `server/.../data/ApiKeyData.java` (`originalKey`), `ProxyContext.java` - the per-request copy that must not carry
  the new fields (D5).
- Tests to extend: `ConfigKeyTest`, `ConfigEntityWriteApiTest`, `AdminApplyApiTest`, `ConfigFileMigrateApiTest`,
  `ExternalServiceOboCredentialsApiTest`, `MergedConfigStoreApiTest`, `KeyBudgetBindingApiTest`,
  `security/ApiKeyStoreTest`.
