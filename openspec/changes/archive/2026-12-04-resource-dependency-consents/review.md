# Review

## What shipped

- The star `*` in `resource_dependencies`: one per list, never a delegated link; a key with a covered star reaches what
  the initiator reaches at each access ("The initiator's reach" of #2445), no more than read on applications and
  toolsets, never share; the covering record is re-read once per request, so a revocation, a narrowed consent and a
  withdrawn approval reach the next request.
- The user's resource consent: record `USER_RESOURCE_CONSENT`; `POST /v1/consent/{id}` with `resourceConsent` (the star
  for any application, other entries as declared), `GET /v1/consent`, `DELETE /v1/consent/{id}[?url=]`; audit line
  `resource_dependency_user_consent`.
- Cover at key issue: the administrator's approval, else the user's consent with the rights both declared and consented,
  while the application keeps its creation time and the user may call it along the path of the call (one check,
  `DeploymentService.mayInitiatorCall`, at POST, in the consent document and at key issue).
- The consent document carries `resourceConsentStatus` also when accepted; acceptance follows `features.consentRequired`
  alone and a stored deployment consent is compared without `resources`; unknown body fields are ignored.
- A key with the star cannot sign the user in to or out of a toolset.
- Docs: `applications.md` (the star, the user's consent, the accepted risks), `admin_consent_api.md`, `error_codes.md`;
  `open_api_core.yaml` regenerated with descriptions.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for the classes in tasks.md and the touched ones (`UserResourceConsentApiTest`,
  `ResourceStarApiTest`, `ResourceCoverTest`, `UserResourceConsentServiceTest`, `ConsentServiceTest`, `ConsentApiTest`,
  `ResourceDependency*ApiTest`, `DelegatedLinkApiTest`, `AccessServiceTest`, `AliasApiTest`, `AliasPublicApiTest`,
  `ToolSetApiTest`, `UniversalFileApiTest`, `FileApiTest`, `ShareApiTest`, `PublicationApiTest`, …): pass.
- With the star rule removed from `AccessService`, 11 of the 14 star tests fail (the 3 others are refusals).
- `npx -y @fission-ai/openspec@1.14.3 validate resource-dependency-consents --strict`: valid.

## Drift from design.md

- The answer field of the consent document is `resourceConsentStatus`, not `resourceConsent`, and unknown body fields
  are ignored: a client posting the answer back otherwise failed or would have consented (D8).
- The call right is one check for POST, the document and key issue, without global-reader rights (D9).
- A key with the star cannot sign in to or out of a toolset (D5).
- `AccessService` reads the record through the `UserResourceConsentService` the proxy holds (D3).

## Not done

- Task 3.4: no API test for "The user may no longer call the application" through a delegated link.
- Task 6.2: the effect per request is estimated from the code path, not counted.
- The `access.admin.rules: []` case of "Administrator's rights are read only" is covered by #2445's unit tests only.
