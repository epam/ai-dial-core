## What shipped

- Every row that carries `api_key.id` for a key managed through the API also carries `api_key.uid`, after `id`: the
  root's row, the rows below it, the router's row and a background job's row. A file key has none.
- The uid is the name-based UUID of the key's canonical id and its blob's `created_at` (`KeyUid.resolve`), set on
  `Key.uid` (never serialized) on the full rebuild, on another pod's change event, on `PUT /v1/keys/...` and on a
  manifest apply, which the file-config migrate goes through. An update keeps it, a delete and a new create change it, a
  system import keeps it, and a `uid` in a key body is ignored and never read back.
- The per-request key carries `keyUid` beside `keyId` (left out when null), and so does the background job record.
- Docs: `docs/tracing.md` "API key in analytics"; the `id` bullet in `docs/dynamic-settings/keys.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passed.
- `KeyUidTest`, `GfLogStoreTest`, `MergedConfigStoreReplicaUpdateTest`, `MergedConfigStorePolicyTest`,
  `ApiKeyAnalyticsLogApiTest`, `AdminSystemImportApiTest`, `KeyIdApiTest`, `ConfigFileMigrateApiTest`,
  `BackgroundJobServiceTest`, `ApiKeyBudgetApiTest`, `KeyBudgetBindingApiTest`, `AdminApplyApiTest`,
  `CostObjectAnalyticsLogApiTest`: passed.
- `validate analytics-stable-key-uid --strict` and `validate --all --strict` before the archive, `validate --specs
  --strict` after it: passed.

## Drift from design.md

- The uid is its own requirement, "Uid of an API-managed key in the analytics row", added beside "API key in the
  analytics row" instead of modifying it: merged into one, the requirement text was over the length strict validation
  allows.
- The scenario "System import keeps the uid" imports with `mode=replace` over the existing key instead of deleting it
  first: replace deletes every blob of the bucket anyway, and a delete through the API would still be waiting to sync
  when the import writes the blob.
- The scenario "Migrated file key" is tested in `ApiKeyAnalyticsLogApiTest`, whose config has a model to call, not in
  `ConfigFileMigrateApiTest`.

## Not done

- `BackgroundJobRecord.from` copying `ProxyContext.getKeyUid()` has no test of its own; the row written from a record
  with the uid is tested (`GfLogStoreTest.testApiKeyUidFromBackgroundJobRecord`).
- Budgets keep naming a key by its id (D5); moving them to the uid is a separate change, if wanted.
- Consumers that map row fields to columns still have to map `api_key.uid`.
