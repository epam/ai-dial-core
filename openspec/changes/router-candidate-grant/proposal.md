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
  For a candidate named there Core checks neither the candidate's `userRoles` nor its
  `features.accessibleByPerRequestKey`. A candidate not named there is checked as today.
- **Behaviour change for a router that declares `grants`**: Core no longer checks the caller's rights on what the
  router chooses from the list. Whatever lets a caller steer the router's choice, such as a header the router reads,
  now reaches every deployment in the list. Today a steered choice is still refused by the caller's roles.
- A granted candidate that is an alias grants its own target, as on any call. So a chain of an alias, a router, a
  second alias and a model can be served with only the first alias open to callers.
- The per-request key Core mints while it serves a granted candidate holds the right to call the candidate
  (`grantedDeployment` and `READ` on its url), so the interceptors in front of it and calls back for it are
  accepted. **Behaviour change**: today no key past a router's decision holds a grant. The grant does not let its
  holder call another deployment, and the decide request key does not get it.
- The limits of a granted candidate, when the router was called through an alias that has `userRoles`, come from the
  caller's roles in them, and a granted alias passes them on to its target. Otherwise the candidate keeps its own
  rule.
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
- The roles of a router called directly as the roles of its granted candidates' limits.
- Stored responses of a granted candidate that has interceptors of its own.
- The user's consent to a deployment the user cannot call directly: its consent requests still check the caller's
  own rights.
- A field in the analytics rows that tells a granted candidate from one the caller may call.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `router-deployment`: ADDED "Granted candidates", "Grant of a candidate in the per-request key", "Limits of a granted
  candidate" and "Stored response of a granted candidate"; MODIFIED "Chosen deployment served as if called directly"
  and "Decision router settings".
- `deployment-aliases`: MODIFIED "Alias to a router", "Alias name in the per-request key" and "Limits of a call through
  an alias".

## Impact

- Code: `config` module (the router's `decision` object) and `server` module: the candidate's lookup in the deciding
  pass (`DeploymentService`, `AliasService`), the key a deciding pass mints (`ApiKeyData`), the limits' roles
  (`DeploymentService`, `RateLimiter`), the stored response requests (`ResponseItemController`) and the router's
  validation (`ConfigPostProcessor`). One new config field, `decision.grants`; no setting.
- Records: the per-request key of a granted candidate gains `grantedDeployment`, a `perRequestSharedResources` entry
  and, behind an alias with `userRoles`, `aliasName`. The fields exist since alias-grant-as-shared-resource.
- Motivation: issue #2361, open item "Three-hop lend spike (router workstream)", and the "decide-time grant" that
  alias-grant-as-shared-resource left out of scope. From "Delegated link v1 — the alias cut" (10 Nov 2026), section
  5, this change takes the router's declared reach with concrete targets, Core's check of the chosen deployment
  against it, each hop granting by its own declaration, and only the chosen deployment in the key. It leaves out
  folders, the link-list form of the declaration, the `execute` right, and refusing a candidate outside the
  declaration that the caller may call anyway. It differs from that document in two points: a model may be named in
  `grants`, not only an alias, and the grant passes `accessibleByPerRequestKey`, as an alias's grant does.
- Supersedes: alias-router-target decision 9, in what a chosen deployment is checked against when the router grants
  it (the alias's own grant still stops at the decision); alias-grant-as-shared-resource D7, in which alias a granted
  alias's key names.
- Dependencies: alias-grant-as-shared-resource with its review fixes (`grantedDeployment` in the key), not merged
  yet; this change is written on top of it. alias-open-without-user-roles is independent: it changes what an alias
  without `userRoles` means, not what a granted alias does.
