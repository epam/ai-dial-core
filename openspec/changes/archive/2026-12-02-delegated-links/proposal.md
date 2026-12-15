# Proposal

## Why

Today a deployment can send a request on to another deployment only with the caller's own rights:

- A router in decision mode names the deployments that may serve a request, and Core serves the first one the
  caller may call.
- An application, or a router in proxy mode, calls Core back with the key it received, and Core checks that call
  against the caller's roles too.

So every deployment behind a router or an application has to be open to their callers directly. An operator cannot
offer a few routed names, or an application, and keep the models behind them hidden.

An alias already solves this for one fixed target. Its target is a delegated link: a one-entry resource dependency
that grants the alias's callers the right to call the target, whatever their rights on it. A router and an
application have no such link, and the grant an alias gives over a router stops at the router's decision. So a chain
of an alias, a router, a second alias and a model works only when the second alias is open to every caller of the
first.

This change gives a router and an application the same link, generalised as the design of the delegated link
describes. The holder declares the deployments it may reach as delegated links, and Core grants the one it chooses
or calls, for that request. Every rule is stated for one hop, so any chain of aliases, routers and applications is
served hop by hop, not only the chain above.

## What Changes

### The rules in short

A holder is a router or an application that declares delegated links. design.md D1 has the terms and a full
example.

1. Core checks the first deployment of a request by the caller's own rights, as today.
2. Inside the request, deployment X may call or choose deployment Y when the caller could call Y themself, or X has
   a delegated link to Y. Only X uses the links of X: a router in decision mode to choose candidates, an
   application and a proxy router to call.
3. The per-request key Core mints while it serves a granted Y holds one grant and no more: of Y, or of the target
   of Y when Y is an alias.
4. The roles for the limits of Y are found as today. When that finds none of the caller's roles and Y is granted,
   they are the caller's roles in the `userRoles` of the deployment the client called first.
5. A router answers under the name it was called by, as today.
6. A stored response of a granted candidate opens when a call of the name it was created through would pass now.
   Core's own poll of a background response is the exception: it reaches the alias that started it, and a router
   behind it, with the key of that alias's pass.

### Example

```
alias front  -> application app    admits the role basic
application app                     link to the alias strong
alias strong -> router r            admits nobody
router r (decision mode)            admits nobody, link to the alias opus
alias opus   -> model m             admits nobody
model m                             admits nobody
```

A caller with the role `basic` calls `front`. While `app` serves the call, it sends a chat completion to `strong`
with the key it received.

- Today: `403`.
- After: `200` with the answer of `m` and `"model": "strong"`.
- The same caller still gets `403` from `strong`, `r`, `opus` and `m` directly.

### Declaring a link

- `delegate` is a new field of a resource dependency entry. An entry with `delegate: true` is a delegated link: a
  right the holder gives its callers.
- Only a deployment that an admin alone can write may hold one: a router, and an application of the config file or
  the platform bucket. A write of any other application with one answers `400`.
- A link targets a config model, application, router or alias, or a stored alias, by its encoded url, with `read`
  as its access and no `required`.
- Any other link is rejected when the router is loaded or written, or when the platform application is written. A
  link that breaks these rules in a config-file application grants nothing.
- A delegated link needs no admin consent and is not part of one. An admin's write that leaves an application with
  links only withdraws its approval.

### What a link grants

- A router in decision mode grants the candidates it has a link to. Core does not check whether the caller may call
  such a candidate: neither its `userRoles`, nor what an alias without `userRoles` takes from its target, nor its
  `features.accessibleByPerRequestKey`. A candidate without a link is checked as today, the next one of the same
  walk included.
- An application and a router in proxy mode grant a deployment they have a link to when they use the per-request
  key they received for one of these requests: a call of it, a feature request for it, a request for a stored
  response it created, or a request for one of its views. Core reads the links of the deployment the key was
  issued to when the request arrives.
- The views are its description, limits and usage under `/v1/deployments/<name>`, and its single-item endpoint:
  `/openai/models/<name>`, `/openai/deployments/<name>`, `/openai/applications/<name>`, `/v1/routers/<name>` or
  `/anthropic/v1/models/<name>`. A listing does not show a deployment because of a link.
- Such a link grants that deployment only. What a router chooses for the application is granted by the router's
  own links. A key of another deployment, of a route or of a router in decision mode gets nothing from the links.
- A link to a router grants a call of the router. An application or a proxy router calls it, the router answers
  under its own name, and what it chooses is granted by the router's own links. A link to an alias over a router
  works the same way, and the router answers under the alias's name.
- A link to an alias of type `toolset` grants nothing.
- A granted deployment that is an alias grants its own target, as on any call. So a chain of an alias, a router, a
  second alias and a model can be served with only the first alias open to callers.
- **Behaviour change for a holder that declares delegated links**: Core no longer checks the caller's rights on what
  the holder chooses or calls among them. Whatever lets a caller steer that choice, such as a header a router reads
  or a prompt an application follows, now reaches every linked deployment. Today it is still refused by the
  caller's roles.

### The per-request key

- The key Core mints while it serves a granted deployment holds the right to call it: `READ` on its url in
  `perRequestSharedResources`. So the interceptors in front of it and calls back for it are accepted.
- **Behaviour change**: today no key holds the grant of a deployment a router chose or an application called. Only
  the key an alias mints for its own target holds a grant.
- The grant does not let its holder call another deployment, and a decide request key gets no candidate's grant.
- No key gets a new alias name. A key that holds a link's grant names no alias, and an alias behind a link records
  its own name in the key of its target, as any alias does.

### Limits

- The limits of a deployment are found as today, by the alias in front of it or by its own `userRoles`.
- A granted deployment that admits none of the caller's roles this way, such as a hidden model or the target of a
  hidden alias, takes the caller's roles in the `userRoles` of the deployment the client called in the request that
  started the chain. Every per-request key names that deployment.
- An alias without `userRoles` counts as its target there. All the caller's roles count when there are no
  `userRoles` to read.

### Stored and background responses

- The requests for a stored response (read, cancel, delete) that a granted candidate created in the router's pass
  are served when a call of the alias or router the response was created through would pass for that request, by
  the caller's roles or by a delegated link. The router must still have the link.
- Core follows a background response that the pass of a linked alias started to its end. The request Core makes
  with the key it issued to that pass reaches the alias, so the job's rows carry the result and its usage.
- **Behaviour change**: the same holds for an alias the caller called by their own rights that stops admitting
  them while the job runs. Today Core's poll is then refused.

### Unchanged

- A router and an application without delegated links.
- The entries of an application that are not delegated links.
- The verdict and the decide request. Its key changes in one case: it holds the grant of the router when a
  holder's link granted the router.
- A router, or an alias over a router, named as a candidate (`502`), with or without a link to it.
- The alias name in a per-request key and the name in an answer.
- The user's consent; budgets, cost and the call chain; the analytics rows, except those of a background
  response that Core now follows to its end.
- Who may call an alias or a model directly.

### Out of scope, each a later change if wanted

- A delegated link in an application outside the config file and the platform bucket. It needs a rule for who may
  create one and a way for the target's owner to revoke it.
- Interceptors and toolsets as holders.
- A resource that is not a deployment (a file, a prompt) as the target of a delegated link, and an application or
  toolset resource of a bucket.
- A toolset and an alias of type toolset as the target of a link.
- The alias's name in the answer of an alias over a model or an application: only a router answers under the name
  it was called by, as today.
- The MCP endpoint, the MCP resources and the routes of a linked application: they keep checking the caller's own
  roles. The MCP part belongs with toolsets as targets of a link, and a route needs rules of its own first.
- A sign-in through a link. A toolset sign-in has no linked target, because a link grants no toolset. The
  requests for an external service of an application keep checking the caller's rights on the application.
- A folder as the target of a delegated link, and a name pattern.
- `execute` as a right of its own: `read` stands for it in a delegated link, as `READ` does in the key since
  alias-grant-as-shared-resource.
- An alias's `target` shown or written as a delegated link in the API.
- Refusing a deployment without a link that the caller may call by their own rights.
- A call back of a router in decision mode with its decide request key: its links grant candidates only.
- The limits of a hidden deployment by the last name the caller could call on the way, where that is not the name
  the client called: an application open to more roles than an alias it calls.
- Stored responses of a granted candidate that has interceptors of its own.
- The user's consent to a deployment the user cannot call directly: its consent requests still check the caller's
  own rights. So a holder must not list a hidden deployment in its `dependencies`.
- A field in the analytics rows that tells a granted deployment from one the caller may call, and listing a linked
  deployment to a caller who may not call it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `resource-dependencies`
  - ADDED: "Delegated links" (the `delegate` field and who may hold it), "Delegated links of an application",
    "Links to routers and aliases", "Call through a delegated link", "Views of a linked deployment", "Limits of a
    granted deployment", "Background response behind a delegated link", "Delegated links need no consent".
  - MODIFIED: "Resource dependencies in an application" (the field joins the entry, and only a delegated link gives
    access of its own).
- `router-deployment`
  - ADDED: "Granted candidates", "Delegated links of a router", "Delegated links of a proxy router", "Grant of a
    candidate in the per-request key", "Limits of a granted candidate", "Stored response of a granted candidate".
  - MODIFIED: "Chosen deployment served as if called directly".
- `deployment-aliases`
  - MODIFIED: "Alias to a router", "Limits of a call through an alias", and "Alias name in the per-request key"
    (what the key records is unchanged; its last sentence now points to the limits requirement, and a scenario
    shows the name behind a delegated link).
  - MODIFIED: "Calling an alias", "Who may call a stored alias", "Who may use an alias" and "Granted access is for
    the target pass only" name the exceptions this change adds: an alias behind a delegated link, and Core's own
    request for a stored response.

## Impact

- **Code**, in the `config` module (the router entity and the resource dependency entry) and the `server` module:
  - the validation of a router and of an application's entries (`ConfigPostProcessor`,
    `ResourceDependencyValidator` and the write paths of an application);
  - the lookup of a deployment and the grant check (`DeploymentService`, `AliasService`);
  - the keys Core mints (`ApiKeyData`);
  - the limits' roles (`DeploymentService`, `RateLimiter`);
  - the name a router answers under (`RouterDecisionFlow`, which has to keep reading the key alone);
  - the stored response requests (`ResponseItemController`);
  - the admin and user consent (`AdminConsentService`, `ConsentService`, `ResolveResourceDependenciesFn`).
- **Config**: two new fields, `resourceDependencies` of a router and `delegate` of an entry; no setting.
- **Records**:
  - The per-request key of a granted deployment gains a `perRequestSharedResources` entry, which exists since
    alias-grant-as-shared-resource.
  - No key field is new or changes its meaning: `aliasName` and `rootDeployment` are written as today, and the
    limits now read `rootDeployment` too.
  - A stored router may hold `resourceDependencies`, and a stored platform application an entry with `delegate`.
- **Motivation**:
  - "Delegated link v1 — the alias cut" (10 Nov 2026), which makes the alias the first delegated link and names the
    router as the next holder (section 5, "The Auto Router instance — the same link, one generalization").
  - Issue #2361, open item "Three-hop lend spike (router workstream)".
  - alias-grant-as-shared-resource took the alias and left out "the Auto Router's decide-time grant" and "declaring
    a delegated dependency in an application".
- **This change covers**:
  - the `delegate` field of the link, gated by who may write the holder and not by the kind of holder;
  - a holder's reach declared as delegated links with concrete targets;
  - Core's check of what the holder chooses or calls against its links;
  - only that one deployment in the key;
  - each hop granting by its own declaration, in a chain of any shape;
  - a link to an alias, which an alias's own `target` still may not name, and to a router;
  - the url that addresses a config alias in a link, `aliases/platform/<name>`.
- **It leaves out**:
  - folder targets and links created by users, which "Delegated link v1" also keeps out of its first version;
  - `execute` and the separate lend set, for which Core has `READ` in `perRequestSharedResources`;
  - refusing a deployment outside the links that the caller may call anyway.
- **It differs in one point**: a decision router does not call Core back for the chosen deployment, so Core applies
  the links when it serves the candidate.
- **Supersedes**:
  - alias-router-target D9 (its decision 9), in what a chosen deployment is checked against when the router grants it (the
    alias's own grant still stops at the decision);
  - alias-grant-as-shared-resource D2, in what the grant check reads (the pass's own grant, next to the key's
    entry);
  - alias-grant-as-shared-resource D5, in what goes on past a router's decision (the grant of a granted
    candidate);
  - alias-grant-as-shared-resource D7, in the roles of the limits of an alias's target when the alias admits none
    of the caller's roles (the alias name in the key stays as that D7 has it).
- **Dependencies**: none open.
  - analytics-root-deployment, archived, put the name of the deployment the client called into every per-request
    key, which this change reads for the limits.
  - alias-open-without-user-roles is independent: it changes what an alias without `userRoles` means, not what a
    granted alias does.
