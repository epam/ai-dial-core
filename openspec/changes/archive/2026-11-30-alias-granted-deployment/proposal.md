# Proposal

## Why

The target pass of an alias call may call the target whatever its `userRoles` and
`features.accessibleByPerRequestKey`. Today that right is `READ` on the target's url in the key's
`perRequestSharedResources`, whoever wrote the entry. The per-request permission API and an application's resource
dependencies write such entries too: an application that reads a resource deployment can share `READ` on it with
another application, or with itself, and that application can then call the deployment although it is closed to
per-request keys. Issue #2285 says such grants must not skip `accessibleByPerRequestKey` or the limits' role match.

Two smaller faults of the same key: every per-request key is stored with `"aliasName": null`, which a 0.50 or 0.51 node
rejects, so during a rolling upgrade any call that crosses versions fails, with or without an alias. And an
interceptor's hop on deployments POST loses the grant when the target's decoded name holds a `%`.

## What Changes

- The alias pass names the target's url in a new key field, `grantedDeployment`, next to the `READ` entry. Only that
  field is the right to call; Core writes it, and nothing else does. The `READ` entry stays: a resource target is read
  through it, and the listing shows it. **Behaviour change**: a `READ` share of a deployment from the per-request
  permission API or a resource dependency no longer skips its `userRoles` and `accessibleByPerRequestKey`.
- The field goes on with the grant, to the target's interceptors and to calls back for the target, and stops at a
  router's decision, as the grant does today.
- `aliasName` and `grantedDeployment` are stored only when set, so only the keys of an alias call carry them.
- A resource deployment is matched by its name as it is; an interceptor's hop also tries the initial deployment
  encoded. Nothing is decoded.
- Unchanged: the url of a target, the `READ` entry, `aliasName`, the limits, the platform url refusal of the
  per-request permission API.

Out of scope: a fallback for a key written with `lentDeployment` (design.md D4); a grant of more than one deployment
in a key.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-aliases`: MODIFIED "Grant of the target in the per-request key" (`grantedDeployment`, a plain `READ` is
  not the right to call) and "Limits of a call through an alias" (a scenario for an alias without `userRoles`, whose
  sentence had none).

## Impact

- Code: `server` module. The key (`ApiKeyData`) and the grant check (`DeploymentGrants`, `DeploymentService`). No
  config or settings change.
- Records: the per-request key of an alias call gains `grantedDeployment`; a key without an alias has no `aliasName`.
- Motivation: issue #2285. This change takes its provenance marker, as a key field rather than a flag on the entry,
  and leaves out its fallback for a key written with `lentDeployment`.
- Supersedes: alias-grant-as-shared-resource D1 (the right to call is `READ` on the url), D2 (the grant check reads that
  entry), D5 (the url is decoded and encoded again).
- Dependencies: none open.
