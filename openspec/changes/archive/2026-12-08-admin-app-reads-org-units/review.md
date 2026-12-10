## What shipped

An application's per-request key whose user matches `access.admin.rules` reads every unit's content with no role
assignment: it calls a unit's toolset, lists unit folders in full and their publication rules, attaches unit folders,
and creates publication requests into a unit. It still writes, approves, rejects and manages role assignments nowhere
in a unit, the unit lists show it nothing, and the read rules under no unit still decide for it. `docs/org-units.md`
says what such an application reaches.

## Verification

- `OrgUnitToolSetAdminApiTest` covers the four scenarios, with outsider and viewer controls; its admin-through-app
  tests failed before the fix with `403` and pass after it.
- `AccessServiceTest.testApplicationOfAdminReadsUnitContentOnlyWithAdminRulesConfigured`: empty admin rules make no
  application's user an admin.
- `./gradlew checkstyleMain checkstyleTest` and `:server:test` for `OrgUnitToolSetAdminApiTest` and
  `AccessServiceTest`: pass.

## Drift from design.md

None.

## Not done

D1 (an admin's application reads every unit without admin consent) needs a human reviewer's approval.
