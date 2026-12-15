# Tasks

## 1. Widen the initiator's reach

- [x] 1.1 Tests first: `ResourceDependencyApiTest.testAdministratorReadsThroughAnEntry` ("Administrator reads through an
  entry"), `ResourceDependencyApiTest.GlobalReader.testGlobalReaderStandingDoesNotReach` ("Global reader standing does
  not reach");
  `ResourceDependencyApiTest.testAdminStandingDoesNotWidenTheReach` keeps "Administrator standing does not reach";
  `ResourceDependencyOrgUnitApiTest.testUnitEditorReachesUnitFolder` ("Unit editor reaches a unit folder"),
  `testUnitViewerReadsUnitFolder` ("Unit viewer reads a unit folder"), `testUnitEditorWritesInsideProjectThroughAnEntry`
  ("Unit editor writes inside a project through an entry"), `testUnitApproverReadsReviewCopyThroughAnEntry`
  ("Unit approver reads a review copy through an entry"), `testWriteOnFolderSpanningUnitTheUserOnlyReads`
  ("Write on a folder spanning a unit the user only reads"), `testAdministratorReadsFolderSpanningUnits` ("Administrator
  reads a folder spanning units");
  `testChainedHopWritesThroughTheInitiatorsUnitRole` (the unit write at a chained hop);
  `testUnitEditorReachesUnitFolder` also covers "Granted entry writes in the unit" (the upload, the refused approval and
  the user's own approval); `OrgUnitApprovalsTest.testApplicationReadsReviewCopiesOnlyAsItsUsersReach`; in
  `AccessServiceTest` the
  widened `lookupInitiatorPermissions` (unit roles with writes, review copies, admin as `READ` with non-empty rules),
  replacing `testLookupInitiatorPermissions_ReviewStandingDoesNotCount`, `…_AdminStandingDoesNotCount` becoming
  `…_AdminRightsCountAsReadOnly`, keeping `…_GlobalReaderStandingDoesNotCount`.
- [x] 1.2 `AccessService`: widen `initiatorPermissionRules` with the unit roles, review copies and admin as `READ`,
  evaluated from the claims in the key without the `isOriginalRequest` gate; admin `READ` satisfies a folder that spans
  units with `READ` only; a folder that spans units keeps the rights the roles give in every unit
  (`OrgUnitGrants.accessInEveryUnitUnder`); `OrgUnitSubjects.isRoleHolder` / `heldRoles` unchanged.
- [x] 1.3 `docs/dynamic-settings/applications.md`: what the initiator's reach counts, global-reader rights excluded;
  `docs/org-units.md`: an entry granted in the key writes in a unit.
- [ ] 1.4 Measure: count resource-service calls for a call with one approved explicit entry, before and after
  (deferred: estimated by the code path in review.md, not counted).
- [x] 1.5 Verify: `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests` for `AccessServiceTest`,
  `ResourceDependencyApiTest`, `ResourceDependencyOrgUnitApiTest`, `ResourceDependencyResolutionApiTest`,
  `OrgUnitKeysApiTest`, `OrgUnitApprovalApiTest`, `OrgUnitApprovalsTest`; `npx -y @fission-ai/openspec@1.14.3 validate initiator-reach-full-rights --strict`.
