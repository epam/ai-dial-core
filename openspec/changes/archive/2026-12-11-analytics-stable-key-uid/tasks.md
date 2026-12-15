# Tasks

## 1. The uid of an API-managed key

- [x] 1.1 `KeyUidTest`: the same id and creation time give the same uid, another creation time or another id a different
  one, no creation time gives none
- [x] 1.2 `KeyUid.resolve`; `Key.uid` (`@JsonIgnore`)
- [x] 1.3 Set `Key.uid` where a key blob is loaded or written: the `MergedConfigStore` rebuild loop,
  `MergedConfigStore.applyReplicaEvent` (read with `getResourceWithMetadata`), `ConfigResourceController.handlePut`,
  `ConfigApplyService.applyKey`
- [x] 1.4 `MergedConfigStoreReplicaUpdateTest` and `MergedConfigStorePolicyTest`: the replica event's read returns the
  blob's metadata; `projectKeyCreateFetchesDecryptsAndUpdatesKeyStoreBeforeApply` asserts the uid
- [x] 1.5 `./gradlew checkstyleMain checkstyleTest` and `KeyUidTest`, `KeyIdApiTest`,
  `MergedConfigStoreReplicaUpdateTest`, `MergedConfigStorePolicyTest` with `--tests`

## 2. The uid in the analytics row

- [x] 2.1 `ApiKeyAnalyticsLogApiTest`: `testKeyManagedThroughTheApi` (scenario "Key managed through the API"),
  `testModelCalledByAnApplicationWithApiManagedKey`, `testUpdateKeepsTheUid`, `testDeleteAndCreateAgainGivesAnotherUid`,
  `testSuppliedUidIsIgnoredAndNotReturned`, `testFileKeyHasNoUid` (scenario "Key from a config file") and
  `testMigratedFileKeyGetsUid` (scenario "Migrated file key"); the existing tests keep their scenarios
- [x] 2.2 Scenario "Background job with an API-managed key": `GfLogStoreTest.testApiKeyUidFromBackgroundJobRecord` (the
  row from the record) with `BackgroundJobRecord.from` copying `ProxyContext.getKeyUid()`, as `keyId`
- [x] 2.3 `AdminSystemImportApiTest`: `testSystemImportKeepsKeyUid` (scenario "System import keeps the uid")
- [x] 2.4 `GfLogStoreTest`: `testApiKeyUidIsWrittenAfterId`, `testApiKeyUidIsOmittedWhenNull`,
  `testApiKeyUidFromBackgroundJobRecord` and `testBackgroundJobRecordStoredWithoutKeyUidLoadsWithNone`
- [x] 2.5 `ApiKeyData.keyUid` (`NON_NULL`) set by `initFromContext`; `ProxyContext.keyUid`; `BackgroundJobRecord.keyUid`;
  `AnalyticsLogContext.apiKeyUid`; `GfLogStore.append` writes `uid` after `id`
- [x] 2.6 Docs: `docs/tracing.md` (API key in analytics: `uid`, when it changes, file keys, budgets follow the name),
  `docs/dynamic-settings/keys.md` (`id`: the row's `api_key.uid`)
- [x] 2.7 `./gradlew checkstyleMain checkstyleTest` and `ApiKeyAnalyticsLogApiTest`, `ConfigFileMigrateApiTest`,
  `AdminSystemImportApiTest`, `KeyUidTest`, `GfLogStoreTest`, `BackgroundJobServiceTest`, `ApiKeyBudgetApiTest`,
  `KeyBudgetBindingApiTest` with `--tests`; `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`
