# Tasks

## 1. Folders below count

- [x] 1.1 Tests first, in `BasePublicFolderRulesApiTest` (run by `PublicFolderRulesApiTest`, org units off, and
  `PublicFolderRulesOrgUnitsApiTest`, on): `testFolderAttachmentNeedsTheRulesOfEveryFolderBelow` ("Attachment over a
  folder the rules hide"), `testGrantedFolderNeedsTheRulesOfEveryFolderBelow` ("Grant over a folder the rules hide"),
  `testRuleWithNoContentBehindItStillCounts` ("Rule with nothing behind it"), `testFolderInResponseNeedsTheRulesOfEveryFolderBelow`
  ("Folder in a deployment's response"), `testFolderFilePropertyNeedsTheRulesOfEveryFolderBelow` ("Folder in a
  schema-rich application's file property"), `testRuleKeyWithoutValidFolderStillCounts`
  (D1); `OrgUnitEditApiTest.testRuleLeftInsideUnitBindsNoOne` ("Rule left inside a unit");
  `ResourceDependencyApiTest.testPublicFolderTargetNeedsTheRulesOfEveryFolderBelow` ("Public folder target over a
  folder the rules hide"); `AccessServiceTest` for the master copy of the key with org units on and off.
- [x] 1.2 `RuleService.listForbiddenFolderKeysBelow`, `OrgUnitGrants.anyOutsideUnits`, `AccessService` (folder
  attachments, `mayPassOnFolder`, `lookupInitiatorPermissions`).
- [x] 1.3 Docs: `docs/org-units.md`, `docs/dynamic-settings/applications.md`.
- [x] 1.4 Verify: `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests` for the classes above,
  `ResourceDependencyOrgUnitApiTest`, `OrgUnitKeysApiTest`, `PerRequestPermissionsApiTest`, `OrgUnitServiceTest`.
