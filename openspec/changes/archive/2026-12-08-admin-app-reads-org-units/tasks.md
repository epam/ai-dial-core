# Tasks

## 1. Admin's application reads every unit

- [x] 1.1 `OrgUnitToolSetAdminApiTest`: scenario "Application of an admin reads the unit" (toolset call, folder
  listing, attachment, outsider and viewer controls)
- [x] 1.2 `OrgUnitGrants.insideUnits` and the admin branches in `AccessService.getUnitRoleAccess`, `filterForbidden`,
  `readsEveryPartBelow` and `hasReadAccessBesidesRolesBelow`
- [x] 1.3 Unit folder rules: `testAdminApplicationListsUnitRules`
- [x] 1.4 Scenario "Application of an admin lists unit folders and rules": add the `GET /v1/metadata/files/public/`
  check to `OrgUnitToolSetAdminApiTest`
- [x] 1.5 Scenario "Application of an admin neither writes nor decides": add the publication-request creation check
  (answered `200`) to `testAdminApplicationNeitherApprovesNorManagesRoles`; write, approve, reject and role assignment
  are covered by `testAdminApplicationIsDeniedWritingUnitContent` and that test
- [x] 1.6 Scenario "Read rules outside units still decide": `testAdminApplicationKeepsReadRulesOutsideUnits`
- [x] 1.7 Empty `access.admin.rules`: `AccessServiceTest.testApplicationOfAdminReadsUnitContentOnlyWithAdminRulesConfigured`
- [x] 1.8 `docs/org-units.md`: what an application acting for an admin reaches
- [x] 1.9 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.OrgUnitToolSetAdminApiTest" --tests "com.epam.aidial.core.server.security.AccessServiceTest"`

## Workflow follow-up

- `review.md`, then `openspec archive admin-app-reads-org-units -y` and `openspec validate --specs --strict`.
