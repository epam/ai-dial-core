# Proposal

## Why

An alias lets its callers call its target without rights on the target. Core records that right in the per-request
key the alias pass gives the target pass, in a field of its own, `lentDeployment`: one deployment name. Next to it the
key already has a general record of what its holder may use, `perRequestSharedResources`: resource urls with the
rights on each. The lending is so not a resource right that the listing, the access checks and the
resource-dependencies machinery know, and a resource target needs an `attachedDeployments` entry next to it to be read.

A config deployment has a resource url of its own: the platform bucket of its type, `models/platform/gpt-4` for the
model `gpt-4`, as the config store already names it. With that url the alias's right fits the general record: the
target pass holds `READ` on its target's url, as any other grant. The alias's `target` then reads as a resource
dependency with one entry, and the grant is baked the way a resource dependency's is.

The rate limits of a call through an alias come from all the caller's roles today, so a role outside the alias's
`userRoles` can widen or narrow what the alias's users get. They come from the roles the alias admits instead.

## What Changes

- The alias pass grants its target pass `READ` on the target's url in `perRequestSharedResources`: a resource target's
  url, or `<type>/platform/<name>` for a config target (`models`, `applications`, `toolsets`, `routers`). The alias's
  `target` is turned into a resource-dependency list of one entry, and its grant baked as a resource dependency's is.
  The key no longer has `lentDeployment`; for a resource target it no longer has the `attachedDeployments` entry.
  Next to the entry the alias pass records the target's url as `grantedDeployment`, the one deployment Core granted
  the call of, and the alias's name, `aliasName`, which grants nothing: the target pass finds the alias by it for the
  limits, and a router's answer reads it.
- The key's holder may call the deployment `grantedDeployment` names: Core then checks neither the deployment's
  `userRoles` nor `features.accessibleByPerRequestKey`, as for `lentDeployment` today. `READ` on a deployment's url
  from another source (the per-request permission API, an application's resource dependencies) does not give that
  right.
- The per-request permission API refuses a url in the platform bucket with `403`: only Core grants rights on a config
  deployment. A global reader holds `READ` on every resource, so an application it calls could otherwise pass `READ`
  on admin config on to another application.
- The grant goes on, as the lending does today, to the interceptors in front of the target and to calls back for the
  target itself, and stops at a router's decision. What goes on is `grantedDeployment` and `READ` on that url, for the
  deployment the pass acts for, with the key's `aliasName`.
- The rate limits of the target pass of an alias call come from the caller's roles that are in the alias's
  `userRoles`. An alias without `userRoles` takes the target's limits as a direct call of the target does: the caller's
  roles in the target's `userRoles`, or all of them when the target has none. **Behaviour change**: today the target
  pass uses all the caller's roles.
- Unchanged: who may call an alias, the two passes and the execution path, limits charged under the target's name, a
  router's choice checked against the caller's own rights, consent.

Out of scope, each a later change if wanted:

- `execute` as a right of its own; `READ` stands for it.
- A resource-dependency list on the alias in the API (`GET` of an alias), and declaring a delegated dependency in an
  application.
- Config deployments in `resourceDependencies` of an application.
- The Auto Router's decide-time grant.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-aliases`: ADDED "Limits of a call through an alias", "Grant of the target in the per-request key" and
  "Alias name in the per-request key".
- `resource-access-control`: MODIFIED "Grant per-request permissions" (a platform url is refused).

## Impact

- Code: `server` module. The alias pass's key (`ApiKeyData`), the grant check of a deployment (`DeploymentService`,
  the four controllers that check `accessibleByPerRequestKey`, `RouterDecisionFlow`), the bake of a resource
  dependency (`ResolveResourceDependenciesFn`), the per-request permission API (`PerRequestPermissionService`) and the
  limits' roles (`RateLimiter`). No config or settings change.
- Records: the per-request key loses `lentDeployment` and gains a `perRequestSharedResources` entry, `grantedDeployment`
  and `aliasName`; the two strings are stored only in the keys of an alias call. A key written by 0.50 or 0.51 still
  decodes: Core ignores the unknown field. The Migration Plan in design.md says what a rolling upgrade loses.
- Motivation: issue #2285. Of its points this change takes the move of the alias's grant into
  `perRequestSharedResources`; it marks the grant by `grantedDeployment` in the key, not by a flag on the entry, and
  leaves out the fallback for a key written with `lentDeployment`. And "Delegated link v1 — the alias cut" (10 Nov 2026), whose
  idea of the alias target as a one-entry resource dependency this change takes. From that document's separate lend
  set it takes the separation of the call right from a plain `READ` share, as one string, `grantedDeployment`; it does
  not take the `execute` right.
- Supersedes: deployment-alias-config "Granting the target" (the record of the grant) and "Limits of the target pass"
  (all the caller's roles for a lent call); alias-router-target decision 4, in where the alias's name comes from (the
  key's `aliasName`, not the execution path).
- Dependencies: none open.
