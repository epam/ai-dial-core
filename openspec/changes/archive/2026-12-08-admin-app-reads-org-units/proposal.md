# Proposal

## Why

A full admin can publish a toolset into a folder under an org unit, but an application they call cannot use it: the
application's per-request key is never admin, and inside a unit only roles grant reads, so the call answers `403`
until the admin is given a role in the unit (#2442).

## What Changes

- An application's per-request key whose user matches `access.admin.rules` reads every unit's content (read only),
  lists unit folders in full and their publication rules, and attaches or hands on unit folders, with no role
  assignment.
- It still does not write, approve, reject, manage role assignments or list units; read rules on public folders
  outside units still apply to it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `org-units`: a new requirement, "Applications acting for an admin read every unit".

## Impact

- **Code:** `AccessService`, `OrgUnitGrants` (server module). **API:** calls an admin's application makes with its key
  into units answer `200` where they answered `403`; nothing else changes. **Docs:** `docs/org-units.md`.
- **Motivation:** #2442, covered in full.
- **Out of scope:** attaching the declared dependencies of a schema-rich application (public ones are still not
  attached to its key); applications called by global readers; the text of the `403` "Forbidden deployment" message;
  what the unit list endpoints show an admin's application.
