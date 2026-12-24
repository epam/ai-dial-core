# Verification

Parsed models are identical across `required` values (selective ignoring), so the input-path tests and the independent
authorization tests give compositional coverage, not an exhaustive Cartesian matrix. A line-by-line map of delta
scenarios to selectors was not redone after the test classes were reduced.

Runs on the head with the development merge, the dead-code removal and the reduced test classes. Counts are per class,
from its result XML; a nested class is listed separately.

- Config and server compile, main and test Checkstyle: passed.
- `ResourceDependencyTest` (config): 51 passed.
- Authored classes: `IgnoredRequiredPropertyApiTest` 7, `IgnoredRequiredPropertyCallApiTest` 12,
  `DelegatedLinkWithRequiredApiTest` 12, `DuringCallConsentSecurityApiTest` 7, `SubjectLessReadApiTest` 1.
- Classes that read the renamed fixtures or share the helpers: `ConfigFileMigrateApiTest` 27, `CustomApplicationApiTest`
  25, `AdminApplyApiTest` 56, `ConsentApiTest` 17, `ResourceDependencyApiTest` 28, `RouterApiTest` 30.
- Classes the reduced tests rely on: `ResourceDependencyResolutionApiTest` 15, `ResourceConsentDuringCallApiTest` 31,
  `AdminValidateApiTest` 49, `UserResourceConsentApiTest` 54, `ResolveResourceDependenciesFnTest` 273.
- Remaining targeted classes: `CustomApplicationApiTest` (+1 nested), `ResourceDependencyOrgUnitApiTest` 27,
  `ResourceDependencyConsentApiTest` 26 (+3 nested), `RouterDecisionApiTest` 144, `AliasServiceTest` 17,
  `ConfigPostProcessorTest` 114, `ApiKeyDataTest` 24, `ResourceDependencyValidatorTest` 61, `AccessServiceTest` 115,
  `ResolveResourceDependenciesFnTest` 273, `ConsentServiceTest` 163, `DeploymentServiceGrantTest` 25,
  `ProxyContextTest` 21, `DeploymentServiceTest` 31, `UserResourceConsentServiceTest` 20.
  All of the above: 0 failures, errors or skips; the classes changed last (`ResolveResourceDependenciesFn` cleanup,
  per-entry `required` checks, handler failures rethrown) were rerun after the change, the others on the same
  production code. No full-suite run.
- Negative controls (each file restored byte for byte afterwards): a chain walk added to the call makes
  `testCallGoesOnWhenDependenciesAreMissingHiddenOrDangling` fail (`500`, expected `200`); an approval match that is
  always false fails the apply, validate and stored-record approval tests; dropping the duplicate-link-id check makes
  `platformRouterWithDuplicateLinkIdRejected` fail (`200`, expected `422`); removing the two no-subject guards in
  `AccessService` makes `SubjectLessReadApiTest` fail (`500`, expected `403`); a failing origin-handler assertion
  surfaces, as a suppressed exception, even when the call's own `verify` fails first; a wrong expectation in the
  first-migration comparison of `IgnoredRequiredPropertyApiTest` fails on the intended assertion.
- A direct call with a token that has neither subject nor project and no per-request key still fails in the first
  ownership rule; the guards cover only the per-request-key path. This is a limit, not a fix.
- Independent source reviews (AI) of the earlier head found no requirement without evidence; the pre-review of the
  current head is a local report, not a human review.
- OpenAPI generation, replacement (`replaceSpec -Plint`), lint and `checkOpenApiDiff` passed on the current head (lint
  gave warnings, no errors). The retired property is absent from the contract; against the head before the wording
  was shortened, the parsed document differs only in the descriptions of `ResourceDependency`, `covered` and
  `accepted`.
- Replay of the merged delta onto the specs of `development` in a scratch copy: `validate --all --strict` 38 passed,
  0 failed; archive applied 6 added, 11 + 1 modified, 9 removed; the resulting specs are identical to the specs of
  this branch; `validate --specs --strict` after archive 37 passed, 0 failed.

## Remaining limits

No full-suite CI result is claimed for the published head. Optional permutations and backup tests were not added.
The risks in design "Risks" are not fixed and not declared safe.
