# Review

## What shipped

- The initiator's reach for an explicit entry counts the initiator's org-unit roles with writes, the review copies they
  may read (their own, and those their unit roles review), and admin rights as `READ` at any hop, only with a non-empty
  `access.admin.rules`; global-reader rights do not count. A folder that spans units keeps only the rights the roles give
  in every unit it spans; admin rights add `READ`.
- An entry granted in the key writes in an org unit; the key still never approves, reviews or manages roles
  (`OrgUnitSubjects.isRoleHolder` / `heldRoles` unchanged).
- Docs: `docs/dynamic-settings/applications.md`, what the initiator's reach counts; `docs/org-units.md`, an entry
  granted in the key writes in a unit.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for `AccessServiceTest`, `ResourceDependencyApiTest` (with `GlobalReader`),
  `ResourceDependencyOrgUnitApiTest` (with `FlagOff`), `ResourceDependencyResolutionApiTest`,
  `ResourceDependencyConsentApiTest`, `OrgUnitKeysApiTest`, `OrgUnitApprovalApiTest`, `OrgUnitApprovalsTest`,
  `PublicationApiTest`, `PublicationServiceTest`, `ProjectPublicationApiTest`, `SkillPublicationApiTest`: pass.
- The new positive tests fail on `development`.
- `npx -y @fission-ai/openspec@1.14.3 validate initiator-reach-full-rights --strict`: valid.

## Drift from design.md

- A folder that spans units first kept the owning unit's rights once every unit was readable, which let an editor of
  the owning unit write in a child unit they only read; it now keeps the rights the roles give in every spanned unit
  (`OrgUnitGrants.accessInEveryUnitUnder`). D1, the requirement and a scenario say so.

## Not done

- Task 1.4: the effect per request is estimated from the code path (design.md), not counted.
