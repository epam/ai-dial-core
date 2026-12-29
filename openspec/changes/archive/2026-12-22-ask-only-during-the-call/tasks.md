# Tasks

## 1. Input and records
- [x] Remove the model field; discard the old `required` for every valid JSON value without weakening other parsing or
      shape checks (`ResourceDependency`; `ResourceDependencyTest`).
- [x] Cover star and concrete inputs on custom and platform PUT, admin apply, validate and file migrate, config files
      and stored records, and legacy link and router inputs (`IgnoredRequiredPropertyApiTest`,
      `IgnoredRequiredPropertyCallApiTest`, `DelegatedLinkWithRequiredApiTest`).
- [x] Omit the flag from writes, serialization and application, direct and chain status output; keep other fields and
      approvals, including the first-migration API and blob equality.
- [x] Keep raw stored bytes on reads, calls and raw backup paths; no bulk migration.

## 2. Runtime and authorization
- [x] No refusal before the start for any initiator; remove the chain walk on the call
      (`ConsentService.findDependenciesWithoutStarConsent`, call-time use of `DependencyChainWalker`,
      `DeploymentService.isUsersOwnCall` if unused); keep the walk for `dependencyResourceConsentStatus`.
- [x] Remove the coded refusal from chat completions, Responses, Messages, MCP and the deployment routes
      (`respondConsentRequired`, `AnthropicLimitResponses.consentRequired`, OpenAPI descriptions); audit that
      `resource_consent_required` appears only during the call on the Resource API.
- [x] Remove the obsolete start-failure audit event; keep grant and denial records.
- [x] Check the deployment routes, MCP without forwarding, file and project examples and same-key user consent
      (`ResourceConsentDuringCallApiTest`, `ResourceDependencyResolutionApiTest`); `IgnoredRequiredPropertyCallApiTest`
      covers a call that goes on (user, API key, no subject).
- [x] Keep initiator reach, star caps, plain versus askable refusals, approval snapshots, identity and creation-time
      binding, revocation, chain and alias boundaries and deployment consent.
- [x] Legacy links grant exact-target `read` by holder authority (design D3); config-file individual-link checks and
      validated uniqueness unchanged (D4); contribution-only guards (D5).

## 3. Documentation and checks
- [x] Update `applications.md` (the section on asking before the start goes), `error_codes.md`,
      `admin_consent_api.md`; regenerate OpenAPI; reword `covered` as coverage, not guaranteed access; keep unrelated
      `required` keywords and `features.consentRequired`.
- [x] The delta scenarios are exercised by the classes above and the existing resource-dependency API tests; no claim
      of an exhaustive Cartesian test. A line-by-line map of scenarios to selectors was not redone after the test
      reduction.
- [x] Checkstyle, targeted test classes, OpenAPI generation, lint and diff, and strict OpenSpec validation before and
      after archive (verification.md).

## Limits
Optional spelling, caller, coverage and status permutations and a legacy-specific backup round trip were not added.
Alias-retarget, `access: [null]`, no-subject and duplicate-config risks are separate and not fixed. Full-suite CI
belongs to the published head.
