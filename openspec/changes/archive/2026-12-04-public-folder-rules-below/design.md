# Design

## Context

A grant on a public folder, an attached folder or a folder target in a per-request key, covers every URL below it.
Read on the folder is decided by the folder rules from the root down to the folder itself, so a folder below with
stricter rules was covered too. A folder that spans org units already needs read in every unit it spans (folder
attachments and grants) or keeps only the rights the roles give in all of them (dependency targets, #2445). The rules
are one cached document keyed by folder path, without type; org units remove the rules inside them when created, and
rules inside a unit grant nothing.

## Decisions

### D1. A folder below counts by its rule key, whatever is stored there
The check reads only the rules document: a folder below whose rules the caller does not match keeps the folder from
being handed on. A rule left on an empty folder, a rules-only publication before any content, and a key that names no
valid folder all count. A folder grant is a prefix grant, so content put at that path while the key lives would be
covered too; deciding by path is also how spanning a unit works (`spansUnit` does not look at content).

**Rejected: look at the content below** - a storage listing on every hand-on, and content added after the check
would still be covered.
**Rejected: skip a key that names no valid folder** - silently skips a record on a request path.

### D2. All or nothing
A folder with any such folder below is not handed on at all, as a folder spanning an unreadable unit is not. The caller
can hand on the folders below that they do read.

**Rejected: a grant with exclusions** - grants, attachments and keys have no way to carry one.

### D3. Rules inside an org unit are ignored
The rule keys below are matched against the unit tree by path; a key inside a unit counts for nothing, as rules grant
nothing there. Units remove their rules when created; a rule left by a failed removal must not refuse a caller whom
the roles let in.

**Rejected: count every rule** - a stray rule inside a unit would override the unit's roles.

### D4. Who is unaffected
Admins and global readers read every public folder; a folder the caller's key already holds was checked when it was
granted; a write-only grant passes no read, and the rules decide only read. A dependency target of an admin initiator
keeps `READ` (#2445).

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Attaching a public folder with a folder below the caller may not read | succeeds | `403` | Handing on a public folder |
| `per-request-permissions/grant` with `READ` on such a folder | `200` | `403` | Handing on a public folder |
| Such a folder as a schema-rich application's file property, on `PUT` | saved | `403` `No read access to file: <url>` | Handing on a public folder |
| Such a folder attached in a deployment's response | granted to the caller's key | left out | Handing on a public folder |
| Resource dependency on such a folder | granted | not granted (a `required` one fails the call) | The initiator's reach |
| The same with the folder below empty, or its rule inside an org unit | — | empty: refused; inside a unit: unchanged | Handing on a public folder |

## Effect per request

Counted as resource-service calls by the code path.

| Call | Today | After |
|---|---|---|
| Hand-on of a public folder the caller reads by the rules (attachment, `READ` grant, dependency target) | the rules document once (cached) | the rules document once more (cached) and one scan of its keys; with org units on and a key below the caller fails, the unit tree once |
| Anything else | — | none |

## Risks / Trade-offs

- **Stale rules** (D1). Rules stay after their folder's content is deleted or unpublished; such a rule keeps refusing
  the folders above it until an admin removes it. Removing rules with the last content is out of scope.
- **Wider folders become harder to hand on** (D2). Attaching or granting `public/` itself needs the caller to pass every
  rule below it outside org units.

## Migration Plan

none

## Code map

- `RuleService.java:listForbiddenFolderKeysBelow`, `getAllowedPublicResources`, `ruleUrl`, `getCachedRules`.
- `AccessService.java:hasReadAccessToEverythingUnder`, `readsEveryPartBelow`, `hasFolderHiddenByRulesBelow`,
  `mayPassOnFolder`, `lookupInitiatorPermissions`, `restrictToSpannedUnits`.
- `OrgUnitGrants.java:anyOutsideUnits`, `readsEveryUnitUnder`, `accessInEveryUnitUnder`; `OrgUnitService.java:ownerOf`.
- `PerRequestPermissionService.java:validatePermissions`; `CollectRequestAttachmentsFn.java:shareAttachment`;
  `CollectResponseAttachmentsFn.java`; `ResourceController.java:validateSchemaBasedApplication`.
