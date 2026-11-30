# Proposal

## Why

A router in decision mode names the deployments that may serve a request, and Core serves the first one the caller
may call. So every deployment a router can choose has to be open to the router's callers directly. An operator
cannot offer a few routed names and keep the models behind them closed: a caller who may be routed to a model may
also call it by name, past the router and its rules.

An alias already solves this for one fixed target: its target is a delegated link, a one-entry resource dependency
that grants the alias's callers the right to call the target, whatever their rights on it. A router has no such
link, and the grant an alias gives over a router stops at the router's decision. So a chain of an alias, a router, a
second alias and a model works only when the second alias is open to every caller of the first.

This change gives a router the same link, generalised as the design of the delegated link describes: the router
declares the deployments it may choose as delegated links, and Core grants the chosen one for that request.

## What Changes

- A router in decision mode may declare `resourceDependencies`: delegated links, entries with `delegate: true`, to the
  config models, applications and aliases and to the stored aliases it may choose. For a candidate the router has a
  link to, Core does not check whether the caller may call it: neither the candidate's `userRoles`, nor what an alias
  without `userRoles` takes from its target, nor its `features.accessibleByPerRequestKey`. A candidate without a link
  is checked as today, the next one of the same walk included.
- `delegate` is a new field of a resource dependency entry. Only a router may hold delegated links: a write of an
  application with one answers `400`. A router's entry that is not a delegated link, or that targets something a
  router cannot choose, is rejected when the router is loaded or written.
- **Behaviour change for a router that declares delegated links**: Core no longer checks the caller's rights on what
  the router chooses among them. Whatever lets a caller steer the router's choice, such as a header the router
  reads, now reaches every linked deployment. Today a steered choice is still refused by the caller's roles.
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
  has the link.
- Unchanged: a router without delegated links; the verdict and the decide request; a router, or an alias over a
  router, named as a candidate (`502`); consent; budgets, cost and the call chain; the analytics rows; who may call
  an alias or a model directly; the resource dependencies of an application.

Out of scope, each a later change if wanted:

- A folder as the target of a delegated link, and a name pattern.
- `execute` as a right of its own: `read` stands for it in a delegated link, as `READ` does in the key since
  alias-grant-as-shared-resource.
- A delegated link in an application, and an application or toolset resource as the target of a router's link.
- An alias's `target` shown or written as a delegated link in the API.
- A grant for a router in proxy mode, where the router calls Core back with the per-request key.
- Refusing a candidate without a link that the caller may call by their own rights.
- The `userRoles` of a router called directly as the roles of its granted candidates' limits; all the caller's roles
  count there.
- Stored responses of a granted candidate that has interceptors of its own.
- The user's consent to a deployment the user cannot call directly: its consent requests still check the caller's
  own rights. Admin consent for a router's links: the admin who writes the router is the consent, as for an alias.
- A field in the analytics rows that tells a granted candidate from one the caller may call.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `router-deployment`: ADDED "Granted candidates", "Delegated links of a router", "Grant of a candidate in the
  per-request key", "Limits of a granted candidate" and "Stored response of a granted candidate"; MODIFIED "Chosen
  deployment served as if called directly".
- `deployment-aliases`: MODIFIED "Alias to a router", "Alias name in the per-request key" and "Limits of a call through
  an alias"; "Calling an alias" and "Who may call a stored alias" name the granted candidate as the one exception to
  their `403`.
- `resource-dependencies`: ADDED "Delegated links" (the `delegate` field, and that only a router may use it).

## Impact

- Code: `config` module (the router entity and the resource dependency entry) and `server` module: the validation of
  a router and of an application's entries (`ConfigPostProcessor`, `ResourceDependencyValidator`), the candidate's
  lookup in the deciding pass (`DeploymentService`, `AliasService`), the key a deciding pass mints (`ApiKeyData`), the
  limits' roles (`DeploymentService`, `RateLimiter`) and the stored response requests (`ResponseItemController`). Two
  new config fields, `resourceDependencies` of a router and `delegate` of an entry; no setting.
- Records: the per-request key of a granted candidate gains `grantedDeployment`, a `perRequestSharedResources` entry
  and, behind an alias with `userRoles`, `aliasName`; the key of a granted alias's target may have no `aliasName`. The
  fields exist already: the entry and `aliasName` since alias-grant-as-shared-resource, `grantedDeployment` since
  alias-granted-deployment. A stored router may hold `resourceDependencies`.
- Motivation: "Delegated link v1 — the alias cut" (10 Nov 2026), section 5, "The Auto Router instance — the same link,
  one generalization", which alias-grant-as-shared-resource left out as "the Auto Router's decide-time grant", and
  issue #2361, open item "Three-hop lend spike (router workstream)". This change covers of that section: the router's
  reach declared as delegated links in `resourceDependencies` with concrete targets; Core's check of the chosen
  deployment against the declared links; only the chosen deployment in the key; each hop granting by its own
  declaration; a router's link to an alias, which an alias's own `target` still may not name; and the url that
  addresses a config alias in a link, `aliases/platform/<name>`. It leaves out: folder targets, which that document
  also keeps out of its first version; `execute` and the separate lend set, for which Core already has `READ` and
  `grantedDeployment`; and refusing a candidate outside the declared links that the caller may call anyway. It
  differs in one point: a decision router does not call Core back for the chosen deployment, so Core applies the
  declaration when it serves the candidate, not at a re-entry.
- Supersedes: alias-router-target decision 9, in what a chosen deployment is checked against when the router grants
  it (the alias's own grant still stops at the decision); alias-grant-as-shared-resource D7, in which alias a granted
  alias's key names; alias-granted-deployment D1, in who writes `grantedDeployment` (a pass that serves a granted
  candidate does too) and in what the grant check reads (the pass's own grant next to the key's field).
- Dependencies: alias-granted-deployment (`grantedDeployment` in the key), not merged yet; this change is written on
  top of it. alias-open-without-user-roles is independent: it changes what an alias without `userRoles` means, not
  what a granted alias does. alias-override-headers, a separate change, lets an alias set a header the client cannot
  replace; it is one answer to the steering this change opens, and neither change needs the other.
