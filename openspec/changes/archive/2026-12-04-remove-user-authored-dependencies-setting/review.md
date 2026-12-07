# Review

## What shipped

- The static setting `applications.allowUserAuthoredDependencies` is removed: a user's write that changes
  `resource_dependencies` passes the same shape rules as an admin's; a non-admin write that omits the list keeps the
  stored one; a non-admin change of an approved list withdraws the approval, as before.
- A value still configured is ignored with a warning at startup.
- Settings (built-in and sample), README, `docs/error_codes.md` and `docs/dynamic-settings/applications.md` updated.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for `CustomApplicationApiTest`, `ResourceDependencyOrgUnitApiTest`,
  `ResourceDependencyConsentApiTest`, `ResourceDependencyApiTest`, `UserResourceConsentApiTest`: pass.
- `npx -y @fission-ai/openspec@1.14.3 validate remove-user-authored-dependencies-setting --strict`: valid.

## Drift from design.md

- `inheritOrGuardDependencies` is renamed `inheritDependencies` rather than kept; the scenarios "Same list resubmitted"
  and "Malformed section" are dropped (the first can no longer fail, the second is the write-time shape requirement) and
  "Editor changes the approved list" is added.

## Not done

None.
