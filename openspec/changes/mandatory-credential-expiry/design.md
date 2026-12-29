# Design

## Context

API keys are config resources under `keys/platform/`. They are written through `PUT /v1/keys/platform/<name>` and
through `Key` manifests on `/v1/admin/apply` and `/v1/admin/validate`. They are also read from the file config, and
the file migration moves file keys to blobs. Every write path runs the same pure checks in `KeyValidator`; the file
migration skips the budget check, because it moves a key as it is. At call time `ApiKeyStore` finds a project key
in an in-memory map keyed by its secret, checks the key's IP ranges, and answers `401 Unknown api key` with a
plain-text body when the secret is unknown. Each config rebuild runs the unbound-keys guard staged by
`spendingLimits.mode`: `shadow` logs, `enforce` throws, so Core does not start or keeps the last good config. A
settings write that turns `enforce` on asks the same guard first and gets `409`. A key never expires today.

## Decisions

### D1. The maximum lifetime is a static setting, in whole days

`credentialExpiry.globalKeyMaxDays` lives in `aidial.settings.json`, with a code default of `365`. The operator who
deploys Core sets it. The admins who write keys can write the dynamic global settings too, so a ceiling there would
not bind them. Days are the unit the epic uses and the unit operators think in. An integer needs no parser, and a
value below `1` stops Core at startup, as `dependencyList` does.

**Rejected: a field of the dynamic global settings (`/v1/settings/platform/global`)** - an admin could raise the
ceiling and then write the key.

**Rejected: an ISO-8601 duration (`P365D`)** - it brings units that make no sense for a lifetime (`PT5M`) and a
parse error to report.

### D2. The past and maximum checks apply only to a new or changed `expiresAt`

A write is checked against the time of the write and the setting only when `expiresAt` differs from the stored key's
value (compared as instants) or the key is new. This follows an assignment's `expiresAt` (`PolicyService` refuses a
past value only when it changed). An admin can still edit the `owner` of an expired key without reviving it. A lower
setting does not make unrelated edits of existing keys fail. Giving a legacy key its first `expiresAt` counts as a
change, so the full check applies.

**Rejected: check every write** - editing an expired key would need a new expiry, and lowering the setting would
block every edit of a key that has a longer one.

### D3. Only the presented key is checked, not the per-request keys of its chain

The check runs where `ApiKeyStore` finds a project key by its secret. A per-request key holds a copy of the root key,
taken when the chain started, and lives at most for the request and `perRequestApiKey.ttl`. A chain that started
before the key expired runs to its end.

**Rejected: also check the copy in each per-request key** - an application's calls would fail halfway through a chain
that the key started while it was valid. The copy would also miss a renewal made after the chain started.

### D4. An expired key gets `401` with a coded JSON body, before the IP check

The credential, not a permission, is at fault, so the status is `401`, as the epic's error table says. The body is
the DIAL error body `{"error": {"message", "code": "credential_expired"}}` with `Content-Type: application/json`, as
the spending refusals send. A client can then tell an expired key from an unknown one and ask for a new key instead of
retrying. The check comes before the IP ranges, because an expired key is invalid wherever the call comes from. When
the key comes as `Authorization: Bearer` (the Responses fallback), `Proxy.authorizeRequest` passes this refusal on
instead of turning it into `Bad Authorization header`.

**Rejected: `403`** - it would say the key may not do this call, when the key is not valid at all.

**Rejected: the plain-text body of `Unknown api key`** - a client cannot tell the two apart.

### D5. `expiresAt` is a string as written, parsed when checked

The field has the type and format of `PolicyAssignment.expiresAt`: an ISO-8601 date-time with an offset, stored and
returned exactly as written. The call-time check parses it with `OffsetDateTime.parse`. A stored value that does not
parse counts as expired, so the key fails closed. Only a blob written around the key API, such as by a system import,
can hold one.

**Rejected: a Jackson `Instant` field** - key reads would return a normalised value instead of the written one, and
the key and assignment fields would differ.

### D6. The file migration moves a key without an expiry as it is

The file migration is how keys leave the file, and it keeps everything a file key has. It skips the expiry checks as
it skips the budget check, through the same flag. A migrated key without `expiresAt` is a legacy key: it
authenticates, the guard lists it, and the migration of epam/ai-dial-core#2553 gives it an expiry.

**Rejected: require `expiresAt` on migration** - a file key could not leave the file without an edit of the file
first.

### D7. A file key may carry `expiresAt`; the write checks do not apply to the file

`Key` is one record shape for file and blob. A file key with `expiresAt` is refused once it has passed, and a
malformed value fails the file load, as a malformed `budget` does. The maximum and the past check are write checks of
the key API. The file is written by the same operator who sets the maximum, and a refused file would stop the whole
config load.

**Rejected: refuse `expiresAt` in the file** - a file key could then meet the `enforce` guard only by migration.

**Rejected: apply the maximum to file keys** - a date one day too far would fail the whole file load.

### D8. The guard copies the unbound-keys guard: same staging, same exemption, run after it

The epic stages the new guard with the money plane, as the unbound-keys guard is staged. It reuses that guard's rule
that a file key whose secret a key of the API also holds is not counted, and its naming: the key id, or "a file key
of project ..." for a key without one, never a secret. It runs after the unbound-keys check, so `enforce` reports one
blocker at a time, unbound keys first.

**Rejected: one combined message for both guards** - the two have different fixes, and the existing message and
its tests stay as they are.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Key `PUT` or `Key` manifest with `expiresAt` | `400` / `FAILED`: unknown field | Stored and returned | Expiry field on the key |
| Key `PUT` or `Key` manifest without `expiresAt` | `200` / `APPLIED` | `400` / `FAILED`, every mode | Expiry required on every key write |
| New or changed `expiresAt` in the past or beyond the maximum | - | `400` / `FAILED` | Expiry within the maximum lifetime |
| Call with a key past its `expiresAt` | - | `401` `credential_expired`, JSON body | Expired key refused |
| Same key as `Authorization: Bearer` | - | `401` `credential_expired`, not `Bad Authorization header` | Expired key refused |
| File key with `expiresAt` | Load fails: unknown field | Honoured; malformed value fails the load | File key expiry |
| `shadow` rebuild, a key without `expiresAt` | Nothing | Warning naming the key | Keys without an expiry at boot and reload |
| `enforce`, a key without `expiresAt` | Starts | Does not start; reload kept; settings `PUT` `409` | Keys without an expiry at boot and reload |

## Effect per request

| Call | Today | After | Measured by |
|---|---|---|---|
| Call with a project key | Map lookup, IP check | Plus one `OffsetDateTime.parse` in memory when the key has `expiresAt`; no Redis or blob round trip | `ApiKeyStoreTest`: an expired project key is refused without a Redis call |
| Call with a per-request key or a JWT | - | Unchanged | - |
| Key write | Checks in memory | Plus the expiry checks in memory; the stored key comes from the merged config, not storage | - |

## Risks / Trade-offs

- [Upgrading a Core whose mode is `enforce`: every existing key lacks `expiresAt`, so new pods do not start] → The
  Migration Plan switches to `shadow` first. If it is missed, a rolling deploy stalls with the old pods serving, and
  the error names the keys.
- [Key writers that do not send `expiresAt` get `400`: DIAL Admin, the key manager, the M2 key-migration tool] →
  Release notes name the field. The epic runs the key-migration tool before the upgrade. DIAL Admin needs a release
  that sends the field.
- [During a rolling upgrade, a per-request key copies its root key; a key given `expiresAt` by a new pod makes
  per-request keys that an old pod cannot read, because `Key` refuses unknown fields] → `budget` and `owner` were
  added the same way. The field is left out when null, so legacy keys keep the old shape; the window is the rollout.
- [Rolling back to a Core without the field makes every blob key with `expiresAt` an invalid entity that does not
  authenticate] → Stated in the Migration Plan: roll back before keys get an expiry, or remove the field first.
- [Clocks of pods differ, so a key expires a little earlier on one pod than another] → The difference is the clock
  skew, seconds with NTP.
- [An expired key keeps its budget binding and stays readable] → On purpose: an admin renews it with a new
  `expiresAt` or deletes it.

## Migration Plan

1. Run the M2 key-migration tool (`tools/key_budget_migration`) before this upgrade: its key `PUT`s carry no
   `expiresAt`.
2. If `spendingLimits.mode` is `enforce`, switch it to `shadow` with `PUT /v1/settings/platform/global` before the
   upgrade.
3. Upgrade. Each rebuild in `shadow` logs the keys without `expiresAt`.
4. Give every key an `expiresAt` with a key `PUT` (the full body, `budget` included; an omitted `key` keeps the
   stored secret), or let the migration of epam/ai-dial-core#2553 do it.
5. Switch back to `enforce`. Until every key has an expiry, the settings `PUT` answers `409` naming the keys left.

Rollback: an older Core cannot read a key that has `expiresAt`. Roll back before any key gets one, or remove the
field from those keys first.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Key.java` - new `expiresAt` (`String`,
  `@JsonInclude(NON_NULL)`), beside `owner` and `budget`, which were added the same way.
- `config/src/main/java/com/epam/aidial/core/config/policy/PolicyAssignmentValidator.java:validateAssignment` - the
  `OffsetDateTime.parse` format check and its message to reuse; `server/.../service/policy/PolicyService.java`
  (the assignment write check) - the "new or changed, must be in the future" rule D2 follows.
- New `server/.../config/CredentialExpirySettings.java` - record `(int globalKeyMaxDays)` with `from(JsonObject)`,
  default `365`, `IllegalArgumentException` naming `credentialExpiry.globalKeyMaxDays` below `1`; modelled on
  `service/dependency/DependencyListSettings.java:from`. `server/src/main/resources/aidial.settings.json` gains the
  `credentialExpiry` block.
- `server/.../AiDial.java` - builds it from `settings("credentialExpiry")` and passes it where
  `config.write.softValidation` goes: the `MergedConfigStore` constructor (read by `ConfigResourceController` as
  `isSoftValidation` is) and the `ConfigApplyService` and `ConfigValidationService` constructors.
- `server/.../config/KeyValidator.java` - new `validateExpiry(Key candidate, @Nullable Key stored, Instant now,
  int maxDays)` (missing, malformed, past, beyond the maximum; D2); new `isExpired(Key, Instant)` (absent is not
  expired, unparseable is; D5); new `findKeysWithoutExpiry(Map<String, Key>)`, sharing the migrated-file-key exemption
  and the naming of `findUnboundKeys` through a private helper; `validateFileKeyIds` also checks the format of a file
  key's `expiresAt`.
- `server/.../controller/ConfigResourceController.java:handlePut` - beside `rejectInvalidBinding`, a
  `rejectInvalidExpiry` that reads the stored key from `mergedConfigStore.get().getKeys()` by canonical id and answers
  `400`.
- `server/.../service/config/ConfigApplyService.java:applyKey` and
  `server/.../service/config/ConfigValidationService.java:validateOnly` (the `AdminKeyManifest` case) - run
  `validateExpiry` against the prior key in `scratch`, unless the write is a file migration. The flag
  `isBudgetRequiredByMode`, false only for the migration, now gates both checks and becomes `isMigration` (inverted),
  in `ConfigApplyService.applyEntries`, `ConfigValidationService.validateMigrationOnly` and
  `controller/ConfigFileMigrateController.java`.
- `server/.../security/ApiKeyStore.java:getApiKeyData` - in the project-key branch, before `validateIpAddressRange`,
  a failed future with a new `security/CredentialExpiredException` (an `HttpException`: `401`, an `ErrorData` body
  with code `credential_expired`, `Content-Type: application/json`), modelled on
  `service/ResourceConsentRequiredException.java`.
- `server/.../Proxy.java:authorizeRequest` - the `.recover` of the `Authorization` branch keeps a
  `CredentialExpiredException`.
- `server/.../config/MergedConfigStore.java` - new `checkKeysWithoutExpiry(Config)` beside `checkUnboundKeys`,
  called right after it in `rebuildMergedConfig`; `findEnforceBlocker` returns the expiry blocker when no key is
  unbound; `copyWithoutId` copies `expiresAt`, so a released file key keeps its expiry.
- `server/.../config/FileConfigStore.java` - the file load already calls `KeyValidator.validateFileKeyIds`.
- Tests: `config/KeyValidatorTest`, new `config/KeyExpiryGuardTest` (modelled on `config/UnboundKeysGuardTest`),
  `security/ApiKeyStoreTest`, new `config/CredentialExpirySettingsTest`, new `CredentialExpiryApiTest` with
  `dial-config/credential-expiry.json` (file keys: expired, unexpired, without `expiresAt`). A legacy blob key or one
  with a passed expiry is made by the file migration, which moves a key as it is. Existing tests that write keys
  (`ConfigEntityWriteApiTest`, `ConfigKeyTest`, `KeyIdApiTest`, `KeyBudgetBindingApiTest`, `ApiKeyBudgetApiTest`,
  `ApiKeyAnalyticsLogApiTest`, `BudgetPackageAnalyticsLogApiTest`, `AdminApplyApiTest`, `AdminValidateApiTest`,
  `AdminSystemImportApiTest`, `ConfigAdminFailClosedTest`) send an `expiresAt` a few days from now. The file keys of the
  `enforce` test configs (`api-key-budgets.json`, `budget-chain-coverage.json`, `decisions-budget.json`,
  `budget-resolution.json`, `budget-resolution-no-walk.json`, `budget-spend-caps.json`) gain a far `expiresAt`.
- Docs: `docs/dynamic-settings/keys.md` (the `expiresAt` field and an "Expiry of a key" section), `docs/error_codes.md`
  (401 `credential_expired`; the 400 key-write items; the 409 settings write), `README.md` (the static settings
  table).
