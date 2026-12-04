# Tasks

Scenarios kept word for word in a MODIFIED requirement, or moved unchanged to a renamed one, keep their existing tests;
each group lists the new and changed ones.

## 1. Shape

- [x] 1.1 Tests first, in `ResourceDependencyApiTest`: `testStarStoredAndReturned` ("Star stored and returned"),
  `testSecondStarRefused` ("Second star refused"), `testDelegatedStarRefused` ("Star as a delegated link refused"),
  `testStarIsAnAcceptedTarget` ("Accepted targets"); in `ResourceDependencyValidatorTest` `acceptsTheStarWithReadAndWrite`,
  `rejectsSecondStar`, `rejectsDelegatedStar`, `rejectsStarInsidePath` ("Rejected targets").
- [x] 1.2 `ResourceDependencyValidator`: the star branch at the top of `collectUrlIssues`, the one-star count and the
  delegated-star refusal in `collectShapeIssues`; one `isStar` predicate shared with the resolver and the consent API.
- [x] 1.3 Verify: `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests` for
  `ResourceDependencyValidatorTest`, `ResourceDependencyApiTest`.

## 2. The consent record and its API

- [x] 2.1 Tests first, in `UserResourceConsentApiTest` (new): `testConsentToTheStar` ("Consent to the star"),
  `testStarOfApplicationWithoutList` ("Star of an application that does not declare it"), `testEntryNotDeclared`
  ("Entry that is not declared"), `testRightsWiderThanDeclared` ("Rights wider than declared"), `testEmptyDecision`
  ("Empty decision"), `testLaterDecisionSetsTheNamedUrls` ("A later decision sets the named URLs only"),
  `testDecisionForNonApplication` ("Decision for an id that is not an application"), `testDecisionThroughAnAlias`
  ("Decision through an alias"), `testDecisionOnRecreatedApplication` ("Decision on a re-created application"),
  `testRecordOutOfReach` ("Record out of the Resource API's reach"), `testAliasThatAdmitsTheUser` ("Alias that admits
  the user"), `testBothTogether` ("Both together"), `testOneOfTheTwoInvalid` ("One of the two invalid"), `testNeither`
  ("Neither"), `testProjectApiKeyRefused` ("Project API key"), `testApplicationTheUserMayNotCall` ("Application the user
  may not call"), `testRecordPathTooLong` ("Long application path"), `testListConsents` ("List"),
  `testStaleRecordListed` ("Stale record listed"), `testRevokeOneEntry` ("Revoke one entry"),
  `testRevokeForDeletedApplication` ("Revoke for a deleted application"), `testRevokeEncodedName` ("Encoded name"),
  `testAliasNameRemovesNothing` ("Alias name removes nothing"), `testDeploymentConsentKept` ("Deployment consent kept"),
  `testPerRequestKeyCannotRevoke` ("Per-request key"), `testUserConsentRoutes` ("User consent list and revoke");
  `RouteTemplateTest.userConsentListAndRecordRoutes`.
- [x] 2.2 `storage` `ResourceTypes.USER_RESOURCE_CONSENT` (compressed, the cache expiry of `ADMIN_CONSENT`, not in `of()`
  or the event types); `UserResourceConsentService`: read, set the rights of each named URL under a lock
  (`computeResource`) replacing a record of another creation time, remove all or one entry, list the caller's records;
  record names encoded as `AdminConsentService.adminConsentDescriptor` encodes them; no Resource API route for the type.
- [x] 2.3 `ConsentService` / `ConsentController`: `resourceConsent` in `POST /v1/consent/{id}` (the star always, other
  entries against the declaration, rights in any case, empty `entries` or `access` refused, `404` for a non-application
  id, the API-key refusal, the call right through the alias `{id}` names or the application itself, both fields checked
  before either write), `DELETE /v1/consent/{id}` with `url` (by the record name as listed and encoded, no alias
  resolution, no call-right check), `GET /v1/consent` with `stale`; routes in `RouteTemplate` and `ControllerSelector`;
  OpenAPI annotations, the decision and the status of `resourceConsent` as two schemas.
- [x] 2.4 Audit lines for decisions and revocations in `ResourceDependencyAuditLog` (`resource_dependency_user_consent`).
- [x] 2.5 Verify: checkstyle and `--tests` for `UserResourceConsentApiTest`, `ConsentApiTest`, `RouteTemplateTest`,
  `ResourceDependencyConsentApiTest`; the answer field is `resourceConsentStatus` and unknown body fields are ignored,
  so `ConsentApiTest.testUserConsentWorkflow` ("Answer posted back") passes.

## 3. Cover and resolution

- [x] 3.1 Tests first, in `ResourceCoverTest` (new) for the cover function: admin approval; the user's consent for what
  the approval does not cover; the rights both declared and consented; an undeclared star; a removed declared star.
- [x] 3.2 Tests first, in `UserResourceConsentApiTest`: `testStarInTheKey` ("Star in the key"),
  `testStarApprovedByAnAdministrator` ("Star approved by an administrator", "Administrator approval covers"),
  `testStarOfApplicationWithoutListInTheKey` ("Star of an application without a list in the key"),
  `testNoInitiatorAccessWithoutStar` ("Key without a covered star"), `testRequiredStarWithoutCover` ("Required star
  without cover"), `testExplicitEntryConsentedByTheUser` ("Explicit entry consented by the user"),
  `testApprovedEntryAndTheUsersStar` ("Approved entry and the user's star"), `testWidenedEntryKeepsTheConsentedPart`
  ("Widened entry keeps the consented part"), `testStarRemovedFromTheList` ("Star removed from the list"),
  `testEditsKeepTheConsent` ("Edits keep the consent"), `testRemovedEntryComesBack` ("Removed entry comes back"),
  `testExplicitEntryAfterRevocation` ("Explicit entry after a revocation"), `testAdministratorEditsTheApprovedList`
  ("Administrator edits the approved list"), `testMoveAndCopy` ("Move and copy"), `testOverwriteIsAnEdit` ("Overwrite is
  an edit"), `testReCreatedApplication` ("Re-created application"), `testDecisionThroughAnAlias` ("Through an alias that
  admits the user", the alias part), `testApiKeyInitiator` ("API-key initiator"), `testConsentDocumentOfApplicationWithoutList`
  ("Application without a list"). Existing `ResourceDependencyResolutionApiTest` keeps "Required entry without approval",
  "Optional entry without approval", "List changed after approval".
- [x] 3.3 `ResolveResourceDependenciesFn`: read the user's consent for every application with a user initiator, alias
  passes (`AliasPass`) skipped; the per-entry cover in place of the all-or-nothing admin check; the star split off before
  `resolveEntry`; the call right through the alias of the call when there is one; `initiatorAccess` in `ApiKeyData`
  (`@JsonInclude(NON_NULL)`, `InitiatorAccess` with `coveredBy` as an enum).
- [ ] 3.4 Scenario "The user may no longer call the application" (a delegated-link call without the user's own right)
  (deferred: needs a call through a delegated link by a user without their own right; the shared check
  `DeploymentService.mayInitiatorCall` is exercised by "Alias that admits the user", "Through an alias that admits the
  user" and `UserResourceConsentApiTest.GlobalReader.testGlobalReaderOnAnotherUsersApplication`).
- [x] 3.5 Verify: checkstyle and `--tests` for `ResourceCoverTest`, `ResolveResourceDependenciesFnTest`, `ApiKeyDataTest`,
  `ResourceDependencyResolutionApiTest`, `UserResourceConsentApiTest`, `DelegatedLinkApiTest`.

## 4. Access

- [x] 4.1 Tests first, in `ResourceStarApiTest` (new): `testReadOnlyStar` ("Read-only star"), `testNoShare` ("No
  SHARE"), `testApplicationsAndToolsetsReadOnly` ("Applications and toolsets are read only"),
  `testRevocationReachesTheNextRequest` ("Revocation reaches the next request"), `testNarrowedConsent` ("Narrowed
  consent reaches the next request"), `testWithdrawnApproval` ("Withdrawn approval reaches the next request"),
  `testStarNotCovered` ("Star not covered"), `testStarOfCalledApplication` ("Star of a called application"),
  `testStarOfTheCallingApplicationOnly` ("Star of the calling application only"), `testInterceptorInFrontOfStarApplication`
  ("Interceptor in front of a star application"), `testStarOnMcpKey` ("Star on an MCP key"),
  `testPassOnThroughPerRequestGrant` ("Pass-on through a per-request grant"), `testOwnSpaceEveryType` ("Own space, every
  type"), `testFileInsideTheUsersProject` ("File inside the user's project"), `testShareNotWidened` ("Share not
  widened"), `testAdministratorsRightsReadOnly` ("Administrator's rights are read only", with folder rules; the `[]`
  case is not tested), `testAdministratorsStarKeyCannotApprove` ("Administrator's star key cannot approve"),
  `testAdministratorsStarKeyReadsReviewCopy` ("Administrator's star key reads a review copy"),
  `OrgUnits.testStarKeyWritesThroughTheUnitRole` ("Org unit by role", "Star key writes through the unit role"),
  `GlobalReader.testStarKeyOfGlobalReader` ("Star key of a global reader"). The positive tests fail with the star rule
  removed.
- [x] 4.2 `AccessService`: the star rule after the key's own grants — read the record named by
  `initiatorAccess.coveredBy` once per request (memoised on the `ProxyContext`) through the proxy's `ResourceService`
  with a descriptor built in place, intersect its rights with the key's, then `lookupInitiatorPermissions`, never
  `SHARE`, no more than `READ` on `applications` and `toolsets`. `hasAdminAccess`, `hasGlobalReaderAccess` and
  `OrgUnitSubjects.isRoleHolder` / `heldRoles` stay as they are; the listing filter stays on `hasAdminAccess`.
- [x] 4.3 Verify: checkstyle and `--tests` for `ResourceStarApiTest`.

## 5. Deployment consent

- [x] 5.1 Tests first, in `ConsentServiceTest`: `testBuildConsent_DeclaringApplicationFollowsConsentRequiredAndCarriesItsEntries`
  (replacing `testBuildConsent_IncludesDeclaredResourcesRegardlessOfConsentRequiredFlag`),
  `testBuildConsent_StoredConsentIsComparedWithoutResources`; the accepted answers of an application carry the document
  and `resourceConsent` (`ConsentApiTest.testRequestConsent_WhenNoDeploymentsHaveConsentRequired`,
  `ResourceDependencyConsentApiTest.userConsentDocumentLeavesTheLinksOut`).
- [x] 5.2 `ConsentService.buildConsent`: drop the rule, compare without `resources`, return the document with
  `resourceConsent` also when accepted (`ReviewConsentResponse`).
- [x] 5.3 Verify: checkstyle and `--tests` for `ConsentServiceTest`, `ConsentApiTest`, `ResourceDependencyConsentApiTest`.

## 6. Docs and measurement

- [x] 6.1 `docs/dynamic-settings/applications.md` (the star, its reach and its exception, cover, the user's consent,
  edits keep it, sharing for writing shares that trust, the accepted risks of design.md),
  `docs/dynamic-settings/admin_consent_api.md` (the list is still approved as a whole; a user's star does not touch it;
  the user-consent audit line), `docs/error_codes.md`; regenerated `docs/open_api_core.yaml`.
- [ ] 6.2 Measure: count resource-service calls for a star key reading 100 files, for a key with an approved explicit
  entry, and for a call of an application without a list, as Effect per request states (deferred: estimated from the
  code path).
- [x] 6.3 Verify: `npx -y @fission-ai/openspec@1.14.3 validate resource-dependency-consents --strict`, checkstyle and all
  touched test classes.
