# Tasks

## 1. Remove the setting

- [x] 1.1 Tests first: `ResourceDependencyOrgUnitApiTest.testUnitEditorOmittingTheListInheritsItAndKeepsApproval` keeps
  "Editor leaves the list out"; `ResourceDependencyOrgUnitApiTest.testUnitEditorChangingTheListDropsApproval` ("Editor changes the approved
  list"), `CustomApplicationApiTest.RemovedSetting.testRemovedSettingIgnored` ("Removed setting ignored", with the startup
  warning), `CustomApplicationApiTest.testUserSectionShapeRules`; the flag classes removed from `CustomApplicationApiTest` (`AllowUserResourceDependenciesOff`,
  `AllowUserResourceDependenciesOn`, `AdminRulesUnconfigured`), `ResourceDependencyOrgUnitApiTest` (`FlagOff`) and the
  flag overrides from `ResourceDependencyConsentApiTest`.
- [x] 1.2 `ApplicationService`: drop the field, its read, the check in `inheritOrGuardDependencies` and
  `sameDeclaration`, keeping inheritance; log a warning at startup when `applications.allowUserAuthoredDependencies` is
  still configured; drop the "user-authored ceiling" sentence from the `ResourceDependencyValidator` javadoc; remove the
  setting from both `aidial.settings.json` files; `README.md`, `docs/error_codes.md`,
  `docs/dynamic-settings/applications.md`.
- [x] 1.3 Verify: `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests` for `CustomApplicationApiTest`,
  `ResourceDependencyOrgUnitApiTest`, `ResourceDependencyConsentApiTest`, `ResourceDependencyApiTest`;
  `npx -y @fission-ai/openspec@1.14.3 validate remove-user-authored-dependencies-setting --strict`.
