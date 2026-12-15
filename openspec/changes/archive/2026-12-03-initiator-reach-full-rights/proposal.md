# Proposal

## Why

An explicit entry is resolved against a narrow reach of the initiator: the own bucket, shares and public resources
outside org units, read only, without review copies, admin rights or org-unit roles; unit roles only restrict a folder
that spans units. A unit member's approved entry on the unit's folder grants nothing, and an admin's approved `read`
entry on a public folder the admin reads and the folder rules hide grants nothing either.

## What Changes

- The initiator's reach counts their unit roles with writes, the review copies they may read, and admin rights as
  `READ`, where `access.admin.rules` is configured and not empty, at every hop. Global-reader rights, the calling key's
  grants, `appdata` and own definition stay out.
- An explicit entry granted in the key writes through it also in an org unit.

Out of scope: `write` on `applications` and `toolsets` stays refused.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: "The initiator's reach"; added "Folder targets that span org units".
- `org-units`: "Applications only read through unit roles" (an entry granted in the key).

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930).
- Code: `server` (`AccessService.lookupInitiatorPermissions`, `initiatorPermissionRules`). Docs:
  `docs/dynamic-settings/applications.md`.
- Supersedes: decision 6 of 2026-11-09-resource-dependencies, in the initiator's reach.
