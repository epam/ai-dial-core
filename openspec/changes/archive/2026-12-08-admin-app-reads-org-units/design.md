# Design

## Context

A call an application makes with its per-request key is never admin: admin rights count only on the user's own
request. Outside org units the application reads public content through the read rules, judged on its user's claims;
inside a unit only roles grant reads, and the application reads through the roles its user holds there. A schema-rich
application's public dependencies are not attached to its key, on the assumption that the key reads public content
anyway. So an admin who holds no role in a unit can write and publish into it, but every application they call gets
`403` there, while an admin who calls the same toolset directly gets `200`. A key's covered star (an application whose
resources an admin consented to) already reads with the admin's rights, read only.

## Decisions

### D1. An admin's application reads every unit, not all public content and not only declared dependencies

Inside units, roles play the part the read rules play outside them, and an admin holds no role by default, so units
are where the admin's application is cut off; a public folder under no unit with no rules is readable by everyone's
application already. Read only, so an admin's application changes nothing in a unit without a review.

**Rejected: all public content, rules included** - it would override "an application is never admin" for reads and let
every application an admin uses read rule-restricted folders too, a wider change than #2442 asks for.

**Rejected: attach only the toolsets and applications a schema-rich application declares** - a toolset an agent picks
at runtime, or one a plain application calls, would still be refused.

**Rejected: require the admin's consent to the application's star** - the star is the existing way to lend an admin's
reach, but #2442 is about an admin using what they published, with no extra consent step.

### D2. An admin's application may create publication requests into a unit

Creating a request needs read on the targets, as it does for a reader-role application; the unit's approvers still
decide, and the admin's application cannot approve or reject.

**Rejected: refuse publication requests from an admin's application** - it would need a second, publication-only
check, and a reader-role application can already queue the same request.

### D3. The unit list endpoints still show an admin's application no units

Listing units and role assignments is management, which an application never does through roles; folder listings show
the unit folders, which is all a picker needs.

**Rejected: list every unit to an admin's application** - it would open the unit management endpoints to applications.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| An admin's application reads unit content | `403` | `200`, read only | Applications acting for an admin read every unit |
| An admin's application lists a unit folder, or `public/` | units' items left out | every unit-owned item; folders under no unit as the read rules show them | same |
| An admin's application lists a unit folder's publication rules | `403` | `200` | same |
| An admin's application attaches a folder spanning units | `403` | accepted when the rules allow its part under no unit | same |
| An admin's application creates a publication request into a unit | `403` | `200` | same |

## Effect per request

An admin's application skips the role and unit-policy reads it made before. Every application's key now also matches
the admin rules against its user's claims, in memory, on each unit check of a request. Listing a unit folder's
publication rules reads the unit tree once more for an admin's application. Other callers do the same reads as today.

## Risks / Trade-offs

- [Any application an admin uses, a user-authored one included, reads every unit's content and can pass it to its
  endpoint] → read only, no writes or decisions; admins choose which applications they call; the star with admin
  consent remains the way to grant more.
- [The admin rules match at any hop, so an application that an admin's application calls in turn, which the admin
  never chose, reads every unit too] → as every other right an application gets from its user's claims; limiting it to
  the first hop, or to applications the admin consented to, is the reviewer's call on D1.
- [A `REGEX` admin rule is compiled on each check] → the default rule is `CONTAIN`; acceptable until measured otherwise.

## Migration Plan

None.

## Code map

- `AccessService.getUnitRoleAccess` - for a key whose initiator is admin, `READ` on what `OrgUnitGrants.insideUnits`
  returns; otherwise `OrgUnitGrants.access` as today.
- `AccessService.filterForbidden` - every item `OrgUnitGrants.insideUnits` returns stays for such a key, in place of
  `OrgUnitGrants.visibleInListing`, so it lists what it reads.
- `AccessService.readsEveryPartBelow` - such a key reads every unit below; `hasFolderHiddenByRulesBelow` still applies.
- `AccessService.hasReadAccessBesidesRolesBelow` - true for such a key on a folder in a unit; used by
  `PublicationController.checkRuleAccess`.
- `AccessService.isInitiatorAdmin` - reuse: the admin rules at any hop, none when the rules are empty.
- `OrgUnitGrants.insideUnits` - new: the public content units own; reuses `candidates` and `outsideUnits`.
- Unchanged and relied on: `PublicationService.validatePublicationResources` (via `AccessService.hasPublicAccess`),
  `OrgUnitApprovals`, `OrgUnitController` and `UserOrgUnitsController` (`AccessService.hasExplicitAdminAccess`).
- Tests: `OrgUnitToolSetAdminApiTest` (new), `AccessServiceTest`.
