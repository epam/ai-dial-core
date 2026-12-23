# Tasks

Spec scenarios and their tests. `ServiceAccountApiTest` (new, extends `ResourceBaseTest`) unless named otherwise.

`service-accounts`: "Unknown field": `testUnknownFieldRefused`. "Field of another type": `testFieldOfOtherTypeRefused`. "Two accounts with one display name":
`testDisplayNameNotUnique`. "Create": `testCreateGeneratesId`. "Body with an id": `testCreateWithIdRefused`.
"Read a missing record": `testReadMissing`. "Update": `testUpdate`. "Id Core did not generate": `testPutToUnknownIdRefused`. "Malformed id":
`testPutMalformedId`. "Body with another id": `testPutBodyWithOtherId`. "Stale update": `testUpdateWithStaleEtag`.
"Disable": `testDisable`. "Delete refused": `testDeleteRefused` (and `testPostOnRecordRefused`). "Create without
roles": `testCreateWithoutRolesWarns`. "Non-admin create": `testNonAdminRefused`. "Other bucket":
`testOtherBucketNotFound`. "List": `testListRecords`. "File declares an account":
`FileConfigStoreTest.testServiceAccountsInFileRefused`. "Blob with a wrong id":
`MergedConfigStoreApiTest.testServiceAccountBlobWithWrongIdIsInvalid`. In `ServiceAccountBucketApiTest` (new):
"Write and read a file": `testAdminWritesFile`. "Disabled account keeps its space": `testDisabledKeepsSpace`.
"Non-admin refused": `testNonAdminRefused`. "Owner of an unrelated bucket refused": `testProjectKeyRefused`.
"Application of an admin refused": `testPerRequestKeyOfAdminRefused`. "Application bucket unchanged":
`testApplicationBucketUnchanged`. "Admin stores a key": `testAdminStoresKey`. "Key of a service account does not
authenticate": `testStoredKeyDoesNotAuthenticate`. "Non-admin key write": `testNonAdminKeyWriteRefused`. "Keys
listing": `testKeysListing`.

`config-store`: "Service account bucket is bound for keys only": `EntityBucketBindingTest.testServiceAccountBucket`.
"Service account bucket of a key": `ServiceAccountBucketApiTest.testKeyBucketBoundForNonAdmin`. "Non-admin write to a
service account bucket": `testNonAdminKeyWriteRefused`. "Service account key body with another id":
`testKeyBodyWithOtherId`. "File key with a service account id":
`FileConfigStoreTest.testFileKeyWithServiceAccountIdRefused`.

`resource-access-control`: "Service account bucket": `testAdminWritesFile`. "Segment that only resembles an account
id": `ResourceDescriptorFactoryTest.testSegmentThatResemblesAccountId` and `testResemblingSegmentApi`. "Admin writes a
service account bucket": `testAdminWritesFile`. "Admin permissions in a service account bucket":
`testAdminPermissionsAreReadWrite`.

`request-routing`: "Service account entity" and "Service account creation": `RouteTemplateTest`.

## 1. The record, the type and the routes

- [x] 1.1 Tests first: `ServiceAccountTest` in `config` (the id pattern accepts `sa-` and a lowercase UUID and refuses
  uppercase, a short suffix, a second segment; a record binds the six fields and refuses an unknown one) and
  `RouteTemplateTest` for the two routing scenarios, including `POST /v1/service_accounts/platform` and
  `GET /v1/metadata/service_accounts/platform/`. Verify they fail before 1.2.
- [x] 1.2 `ServiceAccount.java` in `config` (design D2, D3), `Config.serviceAccounts` with `@JsonIgnore`, the key id
  prefix helper next to `Key.ID_PREFIX`; `ResourceTypes.SERVICE_ACCOUNT` with `of` and `EVENT_TYPES`; the type list of
  `CONFIG_RESOURCE` and `CONFIG_RESOURCE_METADATA` and a template for the bare collection URL; `EntityBucketBinding`
  (`service_accounts` on `platform`, `keys` also on a `sa-<UUID>` bucket) with `EntityBucketBindingTest`.
- [x] 1.3 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :config:test --tests "com.epam.aidial.core.config.ServiceAccountTest"` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.data.RouteTemplateTest" --tests "com.epam.aidial.core.server.security.EntityBucketBindingTest"`.

## 2. The record API and the merged config

- [x] 2.1 Tests first: `ServiceAccountApiTest` with the `service-accounts` record scenarios above, and
  `FileConfigStoreTest.testServiceAccountsInFileRefused`, `MergedConfigStoreApiTest.testServiceAccountBlobWithWrongIdIsInvalid`,
  and a replica-event case in `MergedConfigStoreReplicaUpdateTest` (a foreign `senderPodId`, a `service_accounts` write
  applies and a delete removes). The warning test attaches a log appender and asserts the new id in the message.
  Verify they fail before 2.2.
- [x] 2.2 `ServiceAccountService` and `ServiceAccountController` (design D1, D2) with the `@Api*` annotations of
  `PolicyController` (the `x-preview` extension, tag `Service Accounts`, `201` on `POST`, `405` on `DELETE`);
  `ControllerSelector` dispatch for the type and the bare-collection `POST`; the id generation; the warning for an
  account without roles; `If-Match` through `ProxyUtil.etag`.
- [x] 2.3 `MergedConfigStore` (`MANAGED_TYPES`, replica deserialize, decrypt switch, apply write and delete, short-name
  keying), `PlatformEntityLocationStrategy`, the id check of `ConfigPostProcessor`, the refusal in `FileConfigStore`
  (design D5).
- [x] 2.4 Docs: new `docs/dynamic-settings/service-accounts.md` (the record, the fields, the create, update and
  close calls with `curl` examples, the `roles` warning, that it is not declarable in a file), and a link from
  `docs/dynamic-settings/keys.md`. `docs/open_api_core.yaml` is generated by CI: check the annotations render with
  `./gradlew :openapi-generator:generateOpenApiSkeleton`.
- [x] 2.5 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.ServiceAccountApiTest" --tests "com.epam.aidial.core.server.config.FileConfigStoreTest" --tests "com.epam.aidial.core.server.MergedConfigStoreApiTest" --tests "com.epam.aidial.core.server.config.MergedConfigStoreReplicaUpdateTest"`.

## 3. The bucket class and its admin grant

- [x] 3.1 Tests first: `ResourceDescriptorFactoryTest` (a `sa-<UUID>` segment gives bucket name the segment and
  location `ServiceAccounts/<id>/`; the resembling segments still fail to decrypt), `AccessServiceTest` (the new rule:
  an admin gets `READ` and `WRITE` on `ServiceAccounts/` and nothing on `Users/` or `Keys/`; a non-admin and a
  per-request key get nothing; no `SHARE`), and `ServiceAccountBucketApiTest` with the `testAdminWritesFile`,
  `testDisabledKeepsSpace`, `testNonAdminRefused`, `testProjectKeyRefused`, `testPerRequestKeyOfAdminRefused`,
  `testApplicationBucketUnchanged`, `testAdminPermissionsAreReadWrite` and `testResemblingSegmentApi`, `testResemblingSegmentInResourceReference` scenarios.
  Verify they fail before 3.2.
- [x] 3.2 `BucketBuilder` pattern `ServiceAccounts/%s/`, the third case in `ResourceDescriptorFactory.fromUrl`
  (design D3), the `READ_WRITE` set in `ResourceAccessType` and the new rule in `AccessService` (design D4), and the
  `ConfigResourceMetadataController` bucket location. Confirm by a search that no other site assumes a private bucket
  segment decrypts (`ShareService` and `UserAccessPolicy` stay as they are) and that no `Keys/` pattern site changed.
- [x] 3.3 Docs: a section "The space of a service account" in `docs/dynamic-settings/service-accounts.md` (the bucket
  segment is the plain id, who may use it, that `SHARE` is not granted, that closing keeps the data) and a line in
  `docs/universal-file-api.md` if it lists bucket classes; otherwise state in review.md that it does not.
- [x] 3.4 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.util.ResourceDescriptorFactoryTest" --tests "com.epam.aidial.core.server.security.AccessServiceTest" --tests "com.epam.aidial.core.server.ServiceAccountBucketApiTest" --tests "com.epam.aidial.core.server.ResourceApiTest"`.

## 4. Keys in a service account bucket

- [x] 4.1 Tests first, in `ServiceAccountBucketApiTest`: `testAdminStoresKey`, `testStoredKeyDoesNotAuthenticate`,
  `testNonAdminKeyWriteRefused`, `testKeyBucketBoundForNonAdmin`, `testKeyBodyWithOtherId`, `testKeysListing`; and in
  `FileConfigStoreTest` `testFileKeyWithServiceAccountIdRefused`. Verify they fail before 4.2.
- [x] 4.2 `ServiceAccountKeyController` (design D6) and its `ControllerSelector` dispatch; the `AdminRoleAuthorizationService`
  branch; the metadata listing of a VU bucket. Confirm `ConfigResourceController` is unchanged and a platform key
  write still registers its secret (`ConfigApiTest`, `ConfigEntityWriteApiTest`).
- [x] 4.3 Docs: a section "Keys of a service account" in `docs/dynamic-settings/service-accounts.md` (stored, not a
  credential yet) and the key id forms in `docs/dynamic-settings/keys.md`.
- [x] 4.4 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.ServiceAccountBucketApiTest" --tests "com.epam.aidial.core.server.ConfigApiTest" --tests "com.epam.aidial.core.server.ConfigEntityWriteApiTest" --tests "com.epam.aidial.core.server.config.FileConfigStoreTest"`.

## 5. Integration

- [x] 5.1 `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`; `CLAUDE.md` needs no line (no module, setting
  or build step changes), and `review.md` says so.
- [ ] 5.2 (deferred: needs the CI full suite) `./gradlew :server:test` in CI, with the flaky classes in the project
  memory re-run in isolation before a failure is attributed to this change.

## Workflow follow-up

- Open a draft PR with `proposal.md` and the spec deltas before applying, so the approach is reviewed first.
- Write `review.md`, archive with `npx -y @fission-ai/openspec@1.14.3 archive add-service-account-record -y`, then
  `validate --specs --strict`.
