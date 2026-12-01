# Proposal

## Why

A deployment that sends a request on to another one can do it only with the caller's own rights. A router in
decision mode names the deployments that may serve a request, and Core serves the first one the caller may call. An
application, or a router in proxy mode, calls Core back with the key it received, and that call is checked against
the caller's roles too. So every deployment behind a router or an application has to be open to their callers
directly: an operator cannot offer a few routed names, or an application, and keep the models behind them closed.

An alias already solves this for one fixed target: its target is a delegated link, a one-entry resource dependency
that grants the alias's callers the right to call the target, whatever their rights on it. A router and an
application have no such link, and the grant an alias gives over a router stops at the router's decision. So a chain
of an alias, a router, a second alias and a model works only when the second alias is open to every caller of the
first.

This change gives a router and an application the same link, generalised as the design of the delegated link
describes: the holder declares the deployments it may reach as delegated links, and Core grants the one it chooses
or calls for that request.

## What Changes

- `delegate` is a new field of a resource dependency entry. An entry with `delegate: true` is a delegated link: a
  right the holder gives its callers. Only a deployment that an admin alone can write may hold one: a router, and an
  application of the config file or the platform bucket. A write of any other application with one answers `400`.
- A link targets a config model, application or alias, or a stored alias, by its encoded url, with `read` as its
  access and no `required`. Any other link is rejected when the router is loaded or written, or when the platform
  application is written. A link that breaks these rules in a config-file application grants nothing.
- A router in decision mode grants the candidates it has a link to: Core does not check whether the caller may call
  such a candidate, neither its `userRoles`, nor what an alias without `userRoles` takes from its target, nor its
  `features.accessibleByPerRequestKey`. A candidate without a link is checked as today, the next one of the same
  walk included.
- An application and a router in proxy mode grant a deployment they have a link to when they use the per-request key
  they received to call it, to send a feature request for it, or to ask for its description, limits or usage under
  `/v1/deployments/<name>`. Core reads the links of the deployment the key was issued to when the request arrives.
  The link grants that deployment only: what a router chooses for the application is granted by the router's own
  links. A key of another deployment, of a route or of a router in decision mode gets nothing from them.
- A link to an alias grants nothing when the alias is of type `toolset` or its target is a router.
- **Behaviour change for a holder that declares delegated links**: Core no longer checks the caller's rights on what
  the holder chooses or calls among them. Whatever lets a caller steer that choice, such as a header a router reads
  or a prompt an application follows, now reaches every linked deployment. Today it is still refused by the
  caller's roles.
- A granted deployment that is an alias grants its own target, as on any call. So a chain of an alias, a router, a
  second alias and a model can be served with only the first alias open to callers.
- The per-request key Core mints while it serves a granted deployment holds the right to call it (`READ` on its url
  in `perRequestSharedResources`), so the interceptors in front of it and calls back for it are accepted.
  **Behaviour change**: today no key holds the grant of a deployment a router chose or an application called; only
  the key an alias mints for its own target holds a grant. The grant does not let its holder call
  another deployment, and the decide request key does not get it.
- The limits of a granted deployment come from the caller's roles in the `userRoles` of the alias the holder was
  called through, or from all the caller's roles when the holder was called directly or through an alias without
  `userRoles`. A granted alias passes the same roles on to its target.
- The requests for a stored response (read, cancel, delete) that a granted candidate created in the router's pass are
  served to a caller who may call the alias or router the response was created through, as long as the router still
  has the link.
- A delegated link needs no admin consent and is not part of one. An admin's write that leaves an application with
  links only withdraws its approval.
- Unchanged: a router and an application without delegated links; the entries of an application that are not
  delegated links; the verdict and the decide request; a router, or an alias over a router, named as a candidate
  (`502`); the user's consent; budgets, cost and the call chain; the analytics rows; who may call an alias or a model
  directly.

Out of scope, each a later change if wanted:

- A delegated link in an application outside the config file and the platform bucket. It needs a rule for who may
  create one and a way for the target's owner to revoke it.
- Interceptors and toolsets as holders.
- A resource that is not a deployment (a file, a prompt) as the target of a delegated link, and an application or
  toolset resource of a bucket.
- A router, an alias over a router, a toolset and an alias of type toolset as the target of a link.
- The routes of a linked application, and the single-item views of a linked deployment under `/openai/`: they keep
  checking the caller's own roles.
- A folder as the target of a delegated link, and a name pattern.
- `execute` as a right of its own: `read` stands for it in a delegated link, as `READ` does in the key since
  alias-grant-as-shared-resource.
- An alias's `target` shown or written as a delegated link in the API.
- Refusing a deployment without a link that the caller may call by their own rights.
- A call back of a router in decision mode with its decide request key: its links grant candidates only.
- The `userRoles` of a holder called directly as the roles of the limits of what it grants; all the caller's roles
  count there.
- Stored responses of a granted candidate that has interceptors of its own.
- The user's consent to a deployment the user cannot call directly: its consent requests still check the caller's
  own rights.
- A field in the analytics rows that tells a granted deployment from one the caller may call, and listing a linked
  deployment to a caller who may not call it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `resource-dependencies`: ADDED "Delegated links" (the `delegate` field and who may hold it), "Delegated links of an
  application", "Links to aliases", "Call through a delegated link", "Limits of a deployment called through a
  delegated link" and
  "Delegated links need no consent"; MODIFIED "Resource dependencies in an application" (the field joins the entry,
  and only a delegated link gives access of its own).
- `router-deployment`: ADDED "Granted candidates", "Delegated links of a router", "Delegated links of a proxy
  router", "Grant of a candidate in the per-request key", "Limits of a granted candidate" and "Stored response of a
  granted candidate"; MODIFIED "Chosen deployment served as if called directly".
- `deployment-aliases`: MODIFIED "Alias to a router", "Alias name in the per-request key" and "Limits of a call through
  an alias"; "Calling an alias" and "Who may call a stored alias" name the alias behind a delegated link as the one
  exception to their `403`.

## Impact

- Code: `config` module (the router entity and the resource dependency entry) and `server` module: the validation of
  a router and of an application's entries (`ConfigPostProcessor`, `ResourceDependencyValidator` and the write paths
  of an application), the lookup of a deployment and the grant check (`DeploymentService`, `AliasService`), the keys
  Core mints (`ApiKeyData`), the limits' roles (`DeploymentService`, `RateLimiter`), the stored response requests
  (`ResponseItemController`) and the admin and user consent (`AdminConsentService`, `ConsentService`,
  `ResolveResourceDependenciesFn`). Two new config fields, `resourceDependencies` of a router and `delegate` of an
  entry; no setting.
- Records: the per-request key of a granted deployment gains a `perRequestSharedResources` entry and, behind an alias
  with `userRoles`, `aliasName`; the key of a granted alias's target may have no `aliasName`. Both exist since
  alias-grant-as-shared-resource. A stored router may hold `resourceDependencies`, and a stored platform application
  an entry with `delegate`.
- Motivation: "Delegated link v1 — the alias cut" (10 Nov 2026), which makes the alias the first delegated link and
  names the router as the next holder (section 5, "The Auto Router instance — the same link, one generalization"),
  and issue #2361, open item "Three-hop lend spike (router workstream)". alias-grant-as-shared-resource took the
  alias and left out "the Auto Router's decide-time grant" and "declaring a delegated dependency in an application".
  This change covers: the `delegate` field of the link, gated by who may write the holder and not by the kind of
  holder; a holder's reach declared as delegated links with concrete targets; Core's check of what the holder
  chooses or calls against its links; only that one deployment in the key; each hop granting by its own
  declaration; a link to an alias, which an alias's own `target` still may not name; and the url that addresses a
  config alias in a link, `aliases/platform/<name>`. It leaves out: folder targets and links created by users, which
  that document also keeps out of its first version; `execute` and the separate lend set, for which Core has `READ`
  in `perRequestSharedResources`; and refusing a deployment outside the links that the caller may call anyway.
  It differs in one point: a decision router does not call Core back for the chosen deployment, so Core applies
  the links when it serves the candidate.
- Supersedes: alias-router-target decision 9, in what a chosen deployment is checked against when the router grants
  it (the alias's own grant still stops at the decision); alias-grant-as-shared-resource D2, in what the grant check
  reads (the pass's own grant, next to the key's entry), D5, in what goes on past a router's decision (the grant of
  a granted candidate and the name of the alias the router was called through), and D7, in which alias a granted
  alias's key names.
- Dependencies: none open. alias-open-without-user-roles is independent: it changes what an alias without
  `userRoles` means, not what a granted alias does.
