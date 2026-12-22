## What shipped

Implemented locally: legacy required input is ignored at every JSON value type and omitted from ordinary model/write/status output. Ungranted entries no longer prevent origin invocation. Otherwise-valid legacy links can now grant permitted exact-target READ by holder authority without resource consent/admin dependency approval. Config-file individual-link behavior and validated uniqueness checks are preserved. Raw backup paths are unchanged. Operator docs/OpenAPI remove the field and clarify covered as coverage, not guaranteed access.

## Verification

Config/server compilation and Checkstyle passed. ResourceDependencyTest passed. Targeted server classes passed: AdminApplyApiTest, AdminValidateApiTest, ConfigFileMigrateApiTest, ConsentApiTest, CustomApplicationApiTest, RequiredStarApiTest, ResourceConsentDuringCallApiTest, ResourceDependencyApiTest, ResourceDependencyOrgUnitApiTest, ResourceDependencyResolutionApiTest, RouterApiTest, UserResourceConsentApiTest, AliasServiceTest, ConfigPostProcessorTest, ApiKeyDataTest, ResolveResourceDependenciesFnTest, ConsentServiceTest, DeploymentServiceGrantTest, ResourceDependencyValidatorTest, ResourceDependencyLegacyWriteApiTest, ResourceDependencyLegacyRuntimeApiTest, ResourceDependencyLegacySecurityApiTest, ResourceDependencyConsentApiTest, RouterDecisionApiTest and AccessServiceTest; nested classes included.
LegacyWrite/LegacySecurity additional assertions have passing whole-class evidence. The strengthened first-migration API/blob comparison passed and its wrong-expectation control failed as intended. Independent source reviews are recorded with their limits. Normal OpenAPI generation/replacement/lint/diff, applied-docs compile/main Checkstyle and strict OpenSpec validation passed. After archive, strict validation of the merged specs passed; both capabilities exactly match the deltas and unrelated specs remain unchanged.

## Drift from design.md

The earlier guard-documentation drift is closed: D5 now describes contribution-only OWN-app-data/SHARED guards, entry-free/attachment paths and possible downstream work on recovered paths. It promises neither a full no-subject fix nor zero work. The one-time OpenAPI input-property deletion used an explicit owner-approved CODE_STYLE exception without changing the merger.

## Not done

Not every optional Cartesian permutation was executed, and no legacy-specific backup/cosmetic test was added. Fresh independent original-scope review found no original requirement lacking evidence; all scenarios and security invariants remain in the reconciled checklist. The old no-subject, alias-retarget, dependency access:[null] and duplicate-id runtime risks remain separate, unfixed and not declared safe. Full-suite CI for a new published head remains pending. Publication requires the owner; no commit, push or GitHub mutation occurred. Release notes remain waived.
