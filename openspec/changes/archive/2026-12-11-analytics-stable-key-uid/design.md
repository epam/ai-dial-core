# Design

## Context

A key managed through the API is a blob at `keys/platform/<name>`. Every write of a blob through Core keeps the blob's
`created_at` (a Core-written user metadata attribute, in Redis and on the blob) when the blob exists and sets it to now
when it does not; a delete removes it. A system export writes each blob's user metadata into the archive, and a system
import writes it back. Core loads key blobs on a full rebuild (a listing that returns each blob's metadata with its
body), on the write itself (`PUT /v1/keys/...`, a manifest apply, the file-config migrate, which reuses the apply), and on
another pod's change event (one read of the blob). The id of the key that started a chain reaches the analytics row of
every pass through the per-request key (`keyId`), and a background job's row through its record.

## Decisions

### D1. The uid is derived from the key's canonical id and its blob's `created_at`, not stored
`uid` = the name-based UUID (`UUID.nameUUIDFromBytes`) of `keys/platform/<name>` and the blob's `created_at` in
milliseconds. Storage already tells create from update atomically, so an update keeps the uid and a delete and create
change it, with no new code on the write paths beyond reading the metadata the write returns. Nothing new is stored, so a
pod of the previous version reads every key blob as before, a rollback loses nothing, and keys that exist before the
upgrade have a uid at once. `Key.uid` is set where Core loads a key blob and is never serialized (`@JsonIgnore`).

**Rejected: a UUID field in the key body, minted on create** - `Key` refuses unknown fields, so a pod of the previous
version marks every key written by the new version invalid and its secret stops authenticating there, during the roll and
after a rollback. It needs a release that reads the field before one that writes it, and a back-fill for existing keys.
**Rejected: a new blob user metadata attribute holding a minted UUID** - a change to the storage module and every blob
write path for a value `created_at` already gives.
**Rejected: a random UUID minted at load** - changes on every restart and differs between pods.

### D2. A key from a config file has no uid
A file key has no create event Core can see: editing the file and reloading looks the same whether the admin meant a new
key or the old one. Its row carries `api_key.id` only, as the row contract allows. The file-config migrate writes the
key's blob through the manifest apply, so the migrated key gets a uid from its new blob.

**Rejected: an admin-set `uid` field in the config file** - the admin keeps it unique by hand, and a Core of the previous
version refuses a config file that has it.
**Rejected: a uid derived from the secret** - puts a hash of the secret in analytics, and changes on a rotation, which is
not a new key.
**Rejected: a uid derived from the file key's `id` alone** - it would change exactly when `id` does, so it adds nothing.

### D3. The uid is read-only and not returned; a system import keeps it
Clients cannot set it: `uid` in a key body (PUT, manifest, config file) is ignored, as any ignored property is. Key reads
do not return it: the row carries `api_key.id` beside `api_key.uid`, which is what a consumer joins on. A system import
restores `created_at` from the archive's user metadata, so a restored key keeps its uid: it is the same key with the same
secret. A manifest apply is a PUT: it keeps the uid of an existing key and gives a new key one.

**Rejected: answer 400 to a body with `uid`** - nothing returns the field, so a client sends it only by mistake, and
ignoring it keeps key bodies the same for every Core version.
**Rejected: return the uid from `GET /v1/keys/...`** - `Key` is also what the per-request key copies as `originalKey`, so
returning it needs a separate response view; no reader needs it beyond the row.
**Rejected: a new uid after a system import** - an import restores keys; a new uid would split one key's history.

### D4. The per-request key carries `keyUid` beside `keyId`, not inside `originalKey`
`ApiKeyData.keyUid` is set wherever `keyId` is (`initFromContext`, root and nested), left out when null, and becomes
`ProxyContext.keyUid`, `BackgroundJobRecord.keyUid` and `AnalyticsLogContext.apiKeyUid`. `ApiKeyData` ignores unknown
fields since 0.51.0, which #2492 already requires beside it, so the new field adds no rolling-upgrade risk. `Key` keeps
refusing unknown fields.

**Rejected: `uid` inside `originalKey`** - `Key` refuses unknown fields, so every pod of the previous version would
refuse the per-request key.
**Rejected: make `Key` ignore unknown fields here** - a misspelled field in a key `PUT` or a config file would then be
dropped silently instead of answered with 400; it does not help this change, which stores nothing in `Key`.

### D5. Budgets keep naming a key by its id
The budget subject stays `key:<name>`, so a key created again under the same name keeps its counters and its binding.

**Rejected: subject `key:<uid>`** - a re-created key would start from zero counters, which is a behaviour change for
spending limits and needs a migration of the existing counters and of `PolicyAssignment` rules that name the key.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Row of a chain started with an API-managed key | `api_key.id` | also `api_key.uid` | Uid of an API-managed key in the analytics row |
| Per-request key of a chain started with an API-managed key | `keyId` | also `keyUid` | Uid of an API-managed key in the analytics row |
| Background job record of such a chain | `keyId` | also `keyUid` | Uid of an API-managed key in the analytics row |

## Effect per request

| | Today | After |
|---|---|---|
| Pass of a chain started with an API-managed key | per-request key with `keyId` | also `keyUid`, a 36-character string |
| Any other pass | - | none |
| Full rebuild | one listing with metadata | the same listing; one name-based UUID per key blob |
| Another pod's key change event | one blob read | the same read, returning metadata too (`getResourceWithMetadata`) |

No new Redis or blob round trip; measured by the API tests' row assertions and by reading the replaced call.

## Risks / Trade-offs

- [A key blob without `created_at` and without a storage creation date] -> the key has no uid and its row carries
  `api_key.id` only. Core writes `created_at` on every blob write, so only a blob copied into storage outside Core lacks it.
- [A blob copied into storage outside Core, without its user metadata] -> it gets the storage creation date, so its uid
  changes. Copy blobs with their user metadata, or use the system export and import.
- [A key deleted and created again within the same millisecond] -> it keeps the uid. Two writes under the admin lock in
  one millisecond do not happen in practice.
- [Budgets still follow the name] -> a re-created key spends from the old key's counters; stated in the docs (D5).

## Migration Plan

None: nothing is stored. Keys that exist before the upgrade get their uid on the first load. Rollback drops `keyUid` from
new per-request keys and `api_key.uid` from rows; nothing to undo.

## Code map

- `config/.../Key.java` - `uid`, `@JsonIgnore`.
- `server/.../security/KeyUid.java` (new) - `resolve(String canonicalId, @Nullable Long createdAt)`: the name-based UUID
  string, null without `createdAt`.
- `server/.../config/MergedConfigStore.java` - the rebuild loop over `resourceService.listResources` sets `uid` on an
  added `PROJECT_KEY` from `item.getKey().getCreatedAt()` before `apiKeysByCanonicalId.put`; `applyReplicaEvent` reads
  the blob with `resourceService.getResourceWithMetadata` instead of `getResource` and sets `uid` before
  `apiKeyStore.addOrUpdateKey`.
- `server/.../controller/ConfigResourceController.java:handlePut` - set `uid` on `keyEntity` from the `meta` that
  `resourceService.putResource` returns, before `apiKeyStore.addOrUpdateKey` and `applyEntityWrite`.
- `server/.../service/config/ConfigApplyService.java:applyKey` - the same from its `putResource` result; the file-config
  migrate (`ConfigFileMigrateController`) goes through it.
- `storage/.../service/ResourceService.java:putResource`, `getResourceWithMetadata`, `listResources` - return
  `createdAt`; no change.
- `server/.../data/ApiKeyData.java` - `keyUid` (`@JsonInclude(NON_NULL)`); `initFromContext` sets it beside `keyId`.
- `server/.../ProxyContext.java` - `keyUid`, beside `keyId`: from the per-request key, or `key.getUid()` on a root
  request with no token.
- `server/.../data/BackgroundJobRecord.java` - `keyUid`, from `ProxyContext.getKeyUid()` in `from`.
- `server/.../log/AnalyticsLogContext.java:from(ProxyContext, String)`, `from(BackgroundJobRecord, ...)` - `apiKeyUid`.
- `server/.../log/GfLogStore.java:append(AnalyticsLogContext, LogEntry)` - `uid` after `id` inside `api_key`.
- `server/.../limiter/budget/BudgetCaller.java:resolveSubjectId` - stays on `keyId` (D5); no change.
- Tests: `KeyUidTest`, `ApiKeyAnalyticsLogApiTest`, `GfLogStoreTest`, `AdminSystemImportApiTest`,
  `MergedConfigStoreReplicaUpdateTest`, `MergedConfigStorePolicyTest`.
- Docs: `docs/tracing.md` (API key in analytics), `docs/dynamic-settings/keys.md` (`id`).
