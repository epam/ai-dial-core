# Proposal

## Why

Handing a public folder to an application hands on everything below it, but only the read rules of the folder itself
and of the folders above it were checked, so a folder below with stricter rules went along. A folder that spans org
units already needs read in every unit it spans; the rules below a folder need the same treatment.

## What Changes

- **Folders below count.** Attaching a public folder to a request, granting `READ` on one through
  `per-request-permissions/grant`, and a resource dependency on one need the caller to pass the read rules of the
  folder and of every folder below it that no org unit owns. Otherwise the attachment and the grant are refused with
  `403` and the dependency is not granted.
- **By path.** A rule counts by its folder path, whatever is stored there: a rule on an empty folder, or one a
  rules-only publication set before any content, still counts.
- **Unchanged.** Rules inside an org unit still bind no one (roles decide there); admins, global readers, a folder the
  caller's key already holds, write-only grants and every check of a file are unchanged.

Out of scope: removing a folder's rules when its content is deleted or unpublished; handing on part of a folder.

## Capabilities

### Modified Capabilities

- `resource-access-control`: handing on a public folder needs the rules of every folder below it.
- `resource-dependencies`: a public folder target in "The initiator's reach" follows that rule.

## Impact

- Depends on #2445 (`initiator-reach-full-rights`, merged): a folder target keeps only the rights the initiator's roles
  give in every unit it spans; this change adds the rules below to the same place.
- Code: `server` (`RuleService`, `AccessService`, `OrgUnitGrants`, `OrgUnitService`, `PerRequestPermissionService`).
  Docs: `docs/org-units.md`, `docs/dynamic-settings/applications.md`.
