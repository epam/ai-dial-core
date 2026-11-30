# Proposal

## Why

A router in decision mode names the deployments that may serve a request, and Core serves the first one the caller
may call. So every deployment a router can choose has to be open to the router's callers directly. An operator
cannot offer a few routed names and keep the models behind them closed: a caller who may be routed to a model may
also call it by name, past the router and its rules.

An alias already solves this for one fixed target: it grants its callers the right to call the target, whatever
their rights on it. A router has no such grant, and the grant an alias gives over a router stops at the router's
decision. So a chain of an alias, a router, a second alias and a model works only when the second alias is open to
every caller of the first.

This change lets a router declare the deployments it may choose for its callers whatever their own rights on them,
and Core grants the chosen one for that request.

## What Changes

- A router in decision mode may declare `decision.grants`, a list of names of config deployments and stored aliases.
  For a candidate named there Core does not check whether the caller may call it: neither the candidate's
  `userRoles`, nor what an alias without `userRoles` takes from its target, nor its
  `features.accessibleByPerRequestKey`. A candidate not named there is checked as today, the next one of the same
  walk included, and an entry that names another resource grants nothing.
- **Behaviour change for a router that declares `grants`**: Core no longer checks the caller's rights on what the
  router chooses from the list. Whatever lets a caller steer the router's choice, such as a header the router reads,
  now reaches every deployment in the list. Today a steered choice is still refused by the caller's roles.
- A granted candidate that is an alias grants its own target, as on any call. So a chain of an alias, a router, a
  second alias and a model can be served with only the first alias open to callers.
- The per-request key Core mints while it serves a granted candidate holds the right to call the candidate
  (`grantedDeployment` and `READ` on its url), so the interceptors in front of it and calls back for it are
  accepted. **Behaviour change**: today no key holds the grant of a deployment a router chose; only the key an alias
  candidate mints for its own target holds a grant, as on any alias call. The grant does not let its holder call
  another deployment, and the decide request key does not get it.
- The limits of a granted candidate come from the caller's roles in the `userRoles` of the alias the router was
  called through, or from all the caller's roles when the router was called directly or through an alias without
  `userRoles`. A granted alias passes the same roles on to its target.
- The requests for a stored response (read, cancel, delete) that a granted candidate created in the router's pass are
  served to a caller who may call the alias or router the response was created through, as long as the router still
  grants the candidate.
- Unchanged: a router without `grants`; the verdict and the decide request; a router, or an alias over a router,
  named as a candidate (`502`); consent; budgets, cost and the call chain; the analytics rows; who may call an alias
  or a model directly.

Out of scope, each a later change if wanted:

- A grant for a router in proxy mode, where the router calls Core back with the per-request key.
- Read access to a candidate that is an application or toolset resource: `grants` gives none.
- A folder or a name pattern in `grants`, and the declaration as a link list (`resourceDependencies` on a router).
- The `userRoles` of a router called directly as the roles of its granted candidates' limits; all the caller's roles
  count there.
- Stored responses of a granted candidate that has interceptors of its own.
- The user's consent to a deployment the user cannot call directly: its consent requests still check the caller's
  own rights.
- A field in the analytics rows that tells a granted candidate from one the caller may call.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `router-deployment`: ADDED "Granted candidates", "Entries of grants", "Grant of a candidate in the per-request key",
  "Limits of a granted candidate" and "Stored response of a granted candidate"; MODIFIED "Chosen deployment served as
  if called directly" and "Decision router settings".
- `deployment-aliases`: MODIFIED "Alias to a router", "Alias name in the per-request key" and "Limits of a call through
  an alias"; "Calling an alias" and "Who may call a stored alias" name the granted candidate as the one exception to
  their `403`.

## Impact

- Code: `config` module (the router's `decision` object) and `server` module: the candidate's lookup in the deciding
  pass (`DeploymentService`, `AliasService`), the key a deciding pass mints (`ApiKeyData`), the limits' roles
  (`DeploymentService`, `RateLimiter`), the stored response requests (`ResponseItemController`) and the router's
  validation (`ConfigPostProcessor`). One new config field, `decision.grants`; no setting.
- Records: the per-request key of a granted candidate gains `grantedDeployment`, a `perRequestSharedResources` entry
  and, behind an alias with `userRoles`, `aliasName`; the key of a granted alias's target may have no `aliasName`. The
  fields exist already: the entry and `aliasName` since alias-grant-as-shared-resource, `grantedDeployment` since
  alias-granted-deployment.
- Motivation: issue #2361, open item "Three-hop lend spike (router workstream)", and the "decide-time grant" that
  alias-grant-as-shared-resource left out of scope. From "Delegated link v1 — the alias cut" (10 Nov 2026), section
  5, this change takes the router's declared reach with concrete targets, Core's check of the chosen deployment
  against it, each hop granting by its own declaration, and only the chosen deployment in the key. It leaves out
  folders, the link-list form of the declaration, the `execute` right, and refusing a candidate outside the
  declaration that the caller may call anyway. It differs from that document in two points: a model may be named in
  `grants`, not only an alias, and the grant passes `accessibleByPerRequestKey`, as an alias's grant does.
- Supersedes: alias-router-target decision 9, in what a chosen deployment is checked against when the router grants
  it (the alias's own grant still stops at the decision); alias-grant-as-shared-resource D7, in which alias a granted
  alias's key names; alias-granted-deployment D1, in who writes `grantedDeployment` (a pass that serves a granted
  candidate does too) and in what the grant check reads (the pass's own grant next to the key's field).
- Dependencies: alias-granted-deployment (`grantedDeployment` in the key), not merged yet; this change is written on
  top of it. alias-open-without-user-roles is independent: it changes what an alias
  without `userRoles` means, not what a granted alias does. alias-override-headers, a separate change, lets an alias
  set a header the client cannot replace; it is one answer to the steering this change opens, and neither change
  needs the other.
