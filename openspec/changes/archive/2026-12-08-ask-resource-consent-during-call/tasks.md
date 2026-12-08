# Tasks

## 1. The star decided on use for an application with a list (D3)

- [x] 1.1 Tests first: `ResourceStarApiTest.testConsentDuringTheCallOfApplicationWithList`,
  `testRequiredStarStillRefusedBeforeTheStart` ("A star no administrator covers is decided on use"); unit cases in
  `ResolveResourceDependenciesFnTest` (pending for a user initiator unless an administrator covers the star; baked
  for an administrator's cover; not set for an API key or a token without a user id).
- [x] 1.2 `ResolveResourceDependenciesFn`: for a user initiator, `pendingStar` unless an administrator's approval covers the
  star (then `initiatorAccess`).
- [x] 1.3 Verify: checkstyle; `--tests` `ResourceStarApiTest`, `ResolveResourceDependenciesFnTest`, `AccessServiceTest`,
  `UserResourceConsentApiTest`.

## 2. The channel on the key (D4)

- [x] 2.1 Tests first, in a new `ResourceConsentDuringCallApiTest`: `testNestedApplicationKeepsTheRootChannel`,
  `testNoChannelAtTheRoot` ("The root call's client channel"); `ApiKeyData` serialization: the field absent when unset.
- [x] 2.2 `ApiKeyData`: the channel field (`NON_NULL`), set in `initFromContext` from the root request, inherited by a child.
- [x] 2.3 Verify: checkstyle; `--tests` `ResourceConsentDuringCallApiTest`, `ApiKeyDataTest` (or the class covering
  `initFromContext`), `ClientChannelApiTest`.

## 3. The refusal that asks (D1, D2)

- [x] 3.1 Tests first, in `ResourceConsentDuringCallApiTest`: `testReadWithoutTheStar`, `testThroughAnAlias`,
  `testApplicationWithoutList`, `testListingInsideProject`, `testCopyKeepsThePlainRefusal`, `testAfterTheConsent` ("Consent asked during the call");
  `testUserCannotReadEitherFile`, `testNoChannel`, `testApiKey`, `testWriteBeyondDeclared`, `testWriteWithReadOnlyConsent`,
  `testWriteOnTheUsersApplication`, `testAdminApprovalWithdrawnDuringTheCall`, `testApplicationTheUserMayNoLongerCall` ("When a refusal asks"); `AccessServiceTest`
  cases for the check.
- [x] 3.2 `AccessService`: the check "would a consent fix this access", run only after a refusal; the coded body via
  `ResourceConsentRequiredException` in `AccessControlBaseController` and `ComplexResourceMetadataController`;
  audit `resource_dependency_consent_required`.
- [x] 3.3 Verify: checkstyle; `--tests` the classes above, `ResourceStarApiTest`, `ResourceApiTest`,
  `UniversalFileMetadataControllerTest`.

## 4. `resource/consent` (D5)

- [x] 4.1 Tests first: `testQuestionReachesTheRootChat`, `testTwoQuestionsOfOneApplication`, `testQuestionAfterTheAnswerWasDelivered`,
  `testWhoMayAsk`, `testWhoMayAskAfterTheCallRightIsLost`, `testWhoMayAskAfterTheApplicationIsDeleted`, `testWithoutId`, `testInBatch`
  ("Asking through the client channel"); `ClientChannelApiTest` unchanged for other methods.
- [x] 4.2 `ClientChannelController.interact`: for `resource/consent` with a key — the key's channel, id
  set by Core (shared while a question waits, new afterwards), params `{application, path}`; a JSON-RPC error for a user token, an API-key initiator, a key
  without a channel; the answer mapped back to each request's id.
- [x] 4.3 Verify: checkstyle; `--tests` `ResourceConsentDuringCallApiTest`, `ClientChannelApiTest`, `ClientChannelStateTest`.

## 5. The No (D6)

- [x] 5.1 Tests first: `testRefusalAfterNo`, `testConsentAfterNo`, `testDeclineWithConsent`,
  `testDeclineWithKey`, `testDeclineByProjectKeyOrForModel` ("Saying No"); the period in
  `ResourceConsentDeclineServiceTest`; audit in `testRefusalIsAuditedWithTheResource`, `testQuestionAndNoAreAudited`.
- [x] 5.2 `AcceptConsentRequest.resourceDecline`; `ConsentController.acceptConsent`; a decline store (Redis key per user and
  application name, TTL from `applications.resourceConsentDeclinePeriod`, code default 10 minutes, in both
  `aidial.settings.json`); a consent deletes it; the refusal check and `resource/consent` read it; audit
  `resource_dependency_user_consent` with action `DECLINE`.
- [x] 5.3 Verify: checkstyle; `--tests` `ResourceConsentDuringCallApiTest`, `UserResourceConsentApiTest`, `ConsentApiTest`.

## 6. Docs, record and archive

- [x] 6.1 Count Redis and resource-service calls on a refusal that asks and on one that does not (Effect per request).
- [x] 6.2 `docs/error_codes.md` (the code on the Resource API), `docs/dynamic-settings/applications.md` (asking during the
  call: the refusal, the channel, `resource/consent` with its id and params, the No, what a client and an application
  do), the settings doc (`applications.resourceConsentDeclinePeriod`); javadoc of the new field and request property;
  regenerate `docs/open_api_core.yaml`.
- [x] 6.3 `review.md`; archive; `validate --specs --strict`.
