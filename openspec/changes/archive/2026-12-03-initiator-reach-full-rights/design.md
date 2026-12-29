# Design

## Context

`AccessService.lookupInitiatorPermissions` decides whether the initiator can reach an entry's target with the declared
rights. It runs only the initiator's own bucket, shares and public resources under the folder rules; org-unit roles
only restrict a folder that spans units, and admin, global-reader and review rights do not count, so an approved
entry on a unit folder never grants.

## Decisions

### D1. The reach is the initiator's rights, with admin rights as read only and no global-reader rights

The initiator's unit roles count with writes and the review copies they may read count, evaluated from the claims in
the key at any hop; `OrgUnitSubjects.isRoleHolder`, which gates approvals, review and role management, stays
unchanged. A folder that spans units keeps only the rights the roles give in every unit it spans, as a grant on
it reaches them all. Admin rights count as `READ` wherever the admin's own token reads, unit folders included, only when
`access.admin.rules` is not empty (an empty list matches everyone): writes in the public bucket, review copies and
public code-app sources would change what everyone uses, bypassing review. Global-reader rights do not count: they read
every user's private data, and an application with an approved entry would pass it to whatever endpoint its editors
set.

**Rejected: keep the narrow reach** - a unit editor's approved write entry on the unit's folder grants nothing.

**Rejected: admin rights with writes** - an application an admin calls would rewrite the public bucket and review copies.

**Rejected: global-reader rights as read** - one approved entry on a user bucket would read another user's data.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A unit role holder's application with an approved unit-folder `read` entry | not granted | granted | The initiator's reach |
| A unit editor's application with an approved unit-folder `write` entry | not granted | granted | The initiator's reach, Applications only read through unit roles |
| An admin's application with an approved `read` entry the admin's token reads | not granted | granted | The initiator's reach |
| An admin's application with an approved public `write` entry | not granted | not granted | same |
| A global reader's application with an approved `read` entry on another user's bucket | not granted | not granted | same |

## Effect per request

| Request | Today | After |
|---|---|---|
| Call of an application with explicit entries, target in a user bucket | own bucket, shares, public | + admin rules (in memory); no read |
| Same, public target inside an org unit | own bucket, shares, public | + the unit tree and the roles of the units concerned, as any unit role check reads them |
| Attaching or passing on a public folder that spans units | stops at the first unit without read | the same |
| Same, target in a publication review bucket | own bucket, shares, public | + the requester's publication list, as the general chain reads it for a unit approver |

Estimated from the code path; not counted.

## Risks / Trade-offs

- An approved explicit entry now grants a unit editor writes in the unit's folder.
- An admin's approved `read` entry reads what the admin reads in the public bucket and review copies.

## Migration Plan

None.

## Code map

- `AccessService.java:lookupInitiatorPermissions`, `initiatorPermissionRules`, `getInitiatorAdminAccess`,
  `getInitiatorReviewAccess`, `getInitiatorUnitRoleAccess`, `isInitiatorAdmin`, `hasExplicitAdminAccess`;
  `RuleMatcher.java:match`; `OrgUnitGrants.java:initiatorAccess`, `accessInEveryUnitUnder`, `readsEveryUnitUnder`;
  `OrgUnitSubjects.java:isRoleHolder`, `rolesToReadWith`; `OrgUnitApprovals.java:initiatorMayReadReviewCopy`,
  `mayReadReviewCopy`.
