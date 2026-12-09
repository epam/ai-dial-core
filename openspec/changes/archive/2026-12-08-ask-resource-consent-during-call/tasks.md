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

## 3. The refusal that asks (D1, D2)

- [x] 3.1 Tests first, in `ResourceConsentDuringCallApiTest`: `testReadWithoutTheStar`, `testThroughAnAlias`,
  `testApplicationWithoutList`, `testListingInsideProject`, `testCopyKeepsThePlainRefusal`, `testAfterTheConsent` ("Consent asked during the call");
  `testUserCannotReadEitherFile`, `testNoChannel` (coded all the same), `testApiKey`, `testWriteBeyondDeclared`, `testWriteWithReadOnlyConsent`,
  `testWriteOnTheUsersApplication`, `testAdminApprovalWithdrawnDuringTheCall`, `testApplicationTheUserMayNoLongerCall` ("When a refusal asks"); `AccessServiceTest`
  cases for the check.
- [x] 3.2 `AccessService`: the check "would a consent fix this access", run only after a refusal; the coded body via
  `ResourceConsentRequiredException` in `AccessControlBaseController` and `ComplexResourceMetadataController`;
  audit `resource_dependency_consent_required`.
- [x] 3.3 Verify: checkstyle; `--tests` the classes above, `ResourceStarApiTest`, `ResourceApiTest`,
  `UniversalFileMetadataControllerTest`.

## 4. The client channel unchanged (review of #2468)

- [x] 4.1 The channel field of the key, the Core-written question and the No in Core removed; `ClientChannelController`
  and `ClientChannelService` as on development; `ClientChannelApiTest` unchanged.

## 6. Docs, record and archive

- [x] 6.1 Count Redis and resource-service calls on a refusal that asks and on one that does not (Effect per request).
- [x] 6.2 `docs/error_codes.md` (the code on the Resource API), `docs/dynamic-settings/applications.md` (asking during the
  call: the refusal, how an application asks through the client channel, what a client does with the question and a No),
  the audit table; regenerate `docs/open_api_core.yaml`.
- [x] 6.3 `review.md`; archive; `validate --specs --strict`.
