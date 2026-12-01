# Design

## Context

A router in decision mode answers a list of candidate deployments, and Core serves the first usable one in the
router's own pass, as if the client had called it. An application, and a router in proxy mode, receive a per-request
key with the request and call Core back with it; the key records which deployment Core issued it to. In both cases
the deployment that is reached is checked against the caller's own roles and, with a per-request key, against its
`accessibleByPerRequestKey`. An alias works the other way: it grants its target, and the key it mints for the target
pass holds `READ` on the target's url, which is the right to call it; over a router that grant stops at the decision. An alias named as a
candidate is checked twice by its `userRoles`, when it is found and when its target is resolved. The limits of an
alias's target come from the caller's roles the alias admits, found through the alias name in the key, which a
router behind the alias also answers under; the key carries the name the client called first as well. A stored
response remembers the deployment that created it and the name the router was called by, and each later request for
it looks that deployment up again with the caller's key. Core has one shape for a declared link, the resource
dependency: on an application it is a request, granted within the caller's own reach after an admin's consent, and
an alias's target is compiled into a one-entry list of it, granted by the alias's own authority.

## Decisions

### D1. A holder declares its reach as delegated links in `resourceDependencies`
The design of the delegated link makes the alias the first holder of a link and names the router as the next: the
alias's link names one target, the links of another holder name the deployments it chooses among or calls. So a
router gets the section an application has, with entries of the same shape, and each entry says what it is with
`delegate: true`: a right the holder gives its callers by its own authority, not a request bounded by the caller's
reach. One section and one entry shape serve the validator and the documentation, and a folder can join later as
one more form of the target.

**Rejected: a plain list of names in the router's `decision` object** - shorter to write, and a second way to declare
reach next to the one Core has; an application would need a third, and a folder target would need each translated.
**Rejected: `access: ["execute"]`, as the design of the delegated link writes it** - Core has no such access type:
alias-grant-as-shared-resource decided that `READ` stands for the right to call, and the grant is baked as `READ`.
**Rejected: `delegate` implied by where the entry stands** - an application holds requests and links in one section,
so the entry has to say which it is.
**Rejected: the links on each alias in front of the router** - what a router chooses for the callers of one alias is
the router's own configuration, which changes without a change of Core's config; a copy per alias in Core would have
to follow it. A router called directly would grant nothing.
**Rejected: a folder or a name pattern as the target** - config deployments have no folders, and a pattern grants
deployments that are added later and that nobody reviewed.
**Rejected: a flag that grants everything a holder reaches** - every deployment of the config would be reachable
through one router or application.

### D2. Who may hold a link is decided by who can write the holder, not by the kind of holder
A delegated link gives the holder's callers a right they do not have, so whoever writes it must have that right to
give. The design of the delegated link gates the field by the authority of the creator and starts with admins only.
In Core that is a deployment only an admin can write: a router, and an application of the config file or of the
platform bucket. The admin who writes the holder is the consent, as the `target` of an alias is. An application of
another bucket is refused with a link, an admin's write included: its owner, or a later publication, can change what
the application does while the link stays.

**Rejected: routers only** - a rule by the kind of object, where the design has a rule by authority; an application
that calls a model its users may not call needs the same link.
**Rejected: any application, the link taking effect with the admin consent** - the approval covers requests within
the caller's own reach, and a non-admin write keeps it when only display fields change. A link would need its own
approval, tied to everything the application does, and a way for the target's owner to revoke it.
**Rejected: interceptors and toolsets as holders** - no section on them today and no call that needs it.

### D3. A link adds a right and does not close what a holder may reach
A deployment without a link is checked as today: a candidate of a router, and a deployment an application calls. A
holder without links does not change, and one holder can reach both open and granted deployments. A deployment with
a link is granted whether or not the caller may call it: Core does not read the caller's roles on it.

**Rejected: with links declared, refuse everything without one** - the design of the delegated link refuses a choice
outside the declared links, at the router's call back to Core, where every choice is lent. A holder may also reach
open deployments, and nothing is granted outside the links either way. Once everything behind a holder is closed to
callers, the two rules give the same answers.
**Rejected: grant only when the caller's own rights fail** - one more case to state and test for the same answers,
and the key of the same deployment would hold the grant for one caller and not for another.

### D4. For a decision router the grant is a fact of the pass that serves the candidate; an alias's grant of the router still stops at the decision
The candidate is served in the pass that decided, so the right belongs to that pass: its router has a delegated link
to the current candidate. The pass holds the name it was granted, and `DeploymentService.isGranted` answers true for
it next to the key's `READ` entry. So the checks that an alias's grant passes are passed the same way: the
roles when the candidate is found, `accessibleByPerRequestKey`, and the check of an alias candidate when its target
is resolved. That last check is the alias's `userRoles` or, for an alias without them, what it takes from its target:
the target's roles, or the caller's read access to a resource target. A granted alias passes it whole, as an alias
whose `userRoles` admit the caller does, and by the pass's grant alone: a `READ` entry on an alias's url in the key
does not open this check, as today, because the per-request permission API can write one for a stored alias. The
name moves with the candidate walk: the next candidate is granted only
if the router has a link to it too. Nothing is taken from the incoming key: each hop grants by its own declaration.

**Rejected: adding the candidate's `READ` entry to the incoming key** - that key is the caller's, or the alias pass's
own record shared in process, and a root request has no per-request key.
**Rejected: carrying the alias's grant past the decision** - the alias grants one target, the router; what the router
may choose is the router's to declare.

### D5. For an application and a proxy router Core reads the holder's links when the holder's request arrives, for the deployment that request names
These holders choose by calling: Core learns the target when the request arrives, with the key Core issued to the
holder. The key already names that holder, so Core looks the holder up among the applications and the proxy routers
of the config, and when it has a link to the deployment the request names, the pass is granted that deployment as
in D4, through the same field of the pass. The grant covers a call of the deployment, a feature request for it and
the requests under `/v1/deployments/<name>` for its description, limits and usage. Core reads the links for those
requests only. Every other request that looks a deployment up keeps checking the caller's own rights, also where
the key of an alias's target is honoured today: the single-item views under `/openai/`, the routes and MCP
resources of an application, a sign-in to a secured deployment and the consent requests. The grant covers that
deployment only: when the request names a router in decision mode, the candidates are granted by the
router's own links (D4), and the holder's links are not read for them. Nothing is added to the holder's key, and
the links are read as they are then: a link that is removed stops granting on the next request. Only an entry that
passes the link rules counts (D9). The key of a config route names the route in the field that names the holder,
and routes do not share the namespace of deployments, so a holder whose name a route also has grants nothing. The
key of an application's own route names the application, so that route's upstream acts for the application. A router in decision
mode is not a holder here, whatever key Core issued to it, a decide request key or the key of a feature request it
is forwarded: its links grant candidates.

**Rejected: the link as a right to call only** - the holder's origin asks for the deployment's description, limits
and feature endpoints with the same key, and the grant of an alias's target covers those too.
**Rejected: reading the holder's links for every deployment a pass looks up** - a router that the application calls
would then serve a candidate by the application's links, which the router does not grant.

**Rejected: baking `READ` on every linked deployment into the holder's key when the holder is called, as an
application's requests are** - the key would carry the holder's whole reach for a call that uses one deployment,
which the design of the delegated link warns against, and a removed link would grant until the key ends. The design
has Core check the choice against the declared links when the holder calls back; this is that check.
**Rejected: the same rule for a decide request key** - a decision router does not serve the request, and a key that
reaches every candidate before the choice is made is what D4 avoids.

### D6. The key of what serves a granted deployment holds the grant, as the key of an alias's target does
The interceptors in front of a granted deployment and its call backs, such as a translator's, call Core for it with
a key Core minted. Without the grant in that key they answer `403`. So a key that a pass mints for the origin or the
interceptors of the deployment it was granted (D4, D5) gets `READ` on that deployment's url, the record
alias-grant-as-shared-resource gave this right. This holds for the deciding pass, for the pass of a holder's call back and for the pass of a stored response
request (D8), which goes through the deployment's interceptors too. From there the existing rule applies unchanged:
the grant goes on for the deployment a pass acts for, and for no other. A key that holds a link's grant names no
alias: a link has no alias in front (D7). A granted alias mints the grant of its target and names itself in that
key, as any alias pass does. A decide request key, the first or a later one, gets no candidate's grant; behind an
alias it keeps the grant of the router itself and the alias's name, as today, and for a router that a holder's link
granted it holds the grant of that router, in the same way. Only the one deployment is in the key, never the
holder's whole reach.

**Rejected: reading the right from the execution path (the holder just before the deployment)** - a path is not a
right: every pass below the deployment would pass too.

### D7. The limits of a granted deployment that admits none of the caller's roles follow the deployment the client called
The roles of a deployment's limits are found as today: by the alias in front of it, or else by its own `userRoles`.
Behind a link that can leave a caller none of their roles: a hidden deployment admits none, and neither does a
hidden alias in front of its target. Core then takes the roles the caller entered the request with: the caller's
roles in the `userRoles` of the deployment the client called in the request that started the chain. An alias
without `userRoles` counts as its target there, as it does when Core decides who may call it. All the caller's
roles count when there are no `userRoles` to read, or that deployment is not found. The key carries its name since
analytics-root-deployment, and a root request knows it itself. This holds for a deployment that is granted, by a key
or by a link, and for no other: a deployment that is not granted is reached by the caller's own roles, and its own
rule applies as today.

The alias in front of a deployment is the alias the key names when that key itself holds the deployment's grant: an
alias pass wrote both. A link names no alias. So the alias in front of a holder is not read for what the holder
reaches, a key that holds a link's grant names no alias (D6), and every alias pass writes its own name, behind a
link as anywhere else. A router behind a linked alias therefore answers under that alias's name and its stored
response is read back by it, as router-deployment states for any alias.

**Rejected: the alias the holder was called through, named in the key of a granted alias's target in place of that
alias** - the key has one alias name, which a router answers under and a stored response is read back by. A router
behind a linked alias would answer under the wrong name, so a link to an alias over a router would have to grant
nothing, and the same would hold for anything else that answers under the alias's name.
**Rejected: a second alias name in the key, one for the answer and one for the limits** - the key already carries
the name the client called, and a Core of an earlier version refuses a stored key with a field it does not know.
**Rejected: the nearest name on the execution path that admits the caller** - exact where an open application calls
an alias on the way to a hidden deployment (see Risks), at the price of a lookup per name of the path;
alias-grant-as-shared-resource rejected reading an alias from the path.
**Rejected: all the caller's roles in every case** - a role outside the audience of the name the caller came
through would widen or narrow the limits, which alias-grant-as-shared-resource removed for an alias's target.
**Rejected: all the caller's roles when the client called an alias without `userRoles`** - such an alias is open to
the audience of its target only, so a caller would get the limits of a role outside it by choosing the alias as
the way in.
**Rejected: the `default` role's limits, which today's rule gives** - hiding a model would switch its role limits
off.

### D8. A stored response of a granted candidate is opened when a call of the name it was created through would pass now
The response mapping already holds the name the router was called by: the alias in front of it, or the router
itself. For a request for such a response Core finds the router behind that name and checks two things. The caller
reaches the router as a call would: the caller may call the name, or a link of the key's holder grants it (D5), or
the key holds the router's grant, which the pass of the alias in front minted after it checked the alias. And the
router still has a link to the deployment that created the response. The pass is then granted that deployment as in
D4. The lookup only adds the grant: when the name is gone or has no router behind it, the router is not reached
this way or it has no link to the deployment, the request is checked as today, by the caller's own rights on the
deployment. Nothing about the grant is stored. A response created behind the candidate's own interceptors is saved by another pass, which does not
know the router, and stays closed. A response an application created through a link to a model or to an alias over
one needs none of this: the application asks for it with its own key, and D5 grants the deployment again.

**Rejected: only the caller's own right to call the name** - a router that is linked, or behind a linked alias,
would serve a call and refuse the read back of the response it created.
**Rejected: a `granted` flag in the mapping** - a stored right that outlives the declaration: dropping a link would
not close the responses created through it.
**Rejected: leaving these requests `403`** - hiding a model would break the read back of every response created
through the router, a background job's included.

### D9. A link targets a config model, application, router or alias, or a stored alias, by url, and Core does not check that the target exists
A config deployment is addressed as `<type>/platform/<name>`, the url alias-grant-as-shared-resource gave the grant
of a config deployment, whether it comes from the config file or the platform bucket; so a config alias is
`aliases/platform/<name>` and a router `routers/platform/<name>`. A stored alias is addressed by its own url,
`aliases/public/<name>`. The url is the encoded one, as in the key's entry: a name with a character that needs
encoding is written encoded. A link may name an alias, which an alias's own `target` may not: a holder chooses among
names, and a name it is given is often an alias. A link may name a router, or an alias over one: an application and
a proxy router call a router as they call a model, and the router then grants its candidates by its own links (D5).
For a router in decision mode such a link does nothing, because a router, or an alias over one, is refused as a
candidate, and that rule stays. A link to an alias of type toolset grants nothing, as a toolset is not a target;
that is found when the link is used, because an alias can be retargeted after the holder is written. The entry
keeps the shape rules of an application's other entries (kind, link id, a target url, access), except the one on
declarable target types: a link has the targets named above. On top, a link must ask for `read` only, target one of these urls and not
set `required`: a link is not resolved when the holder is called, so the field would do nothing. A router's entries
are checked wherever a router is validated, at the config load and on every write; an application's on every write
and in the admin manifest API, as its other entries are. An entry with `delegate: true` is never a request, whether
or not it passes these rules, and it grants only when it does: a link of a config-file application that breaks them
is not refused and grants nothing. Core finds holders in the config only, so a link that reached an application of
another bucket grants nothing either. A target may be added later, so Core does not check that it exists, and a
link whose target is missing grants nothing.

**Rejected: no router, and no alias over a router, as the target** - an application in front of a routed name is as
usual a chain as a router in front of models, and D7 leaves no reason to refuse it.
**Rejected: rejecting unknown targets when the holder is loaded or written** - the validation of a holder sees that
holder only, and an alias whose target is missing is accepted the same way.
**Rejected: an application or toolset resource of a bucket as the target** - the read check of a resource runs in
more places than the lookup (the auto-share step of an interceptor chain), and a resource is named in two forms,
encoded and decoded.
**Rejected: a file, a prompt or another resource as the target** - it would let an application reach data its
callers cannot, which is a different right from calling a deployment and has its own open questions.

### D10. Delegated links stay out of the admin consent and of the user consent document
An approval is of an application's requests: its list has to equal the declared entries. A link is not a request
and needs no approval (D2), so the approval's list, the consent status and the user consent document count the
entries without `delegate: true`. The same holds for the rule that an admin's write which removes the list withdraws the
approval: a write that leaves links only withdraws it, or the approval would come back unreviewed when the requests
do.

**Rejected: counting the links in the approval** - adding a link would void the approval of the application's
requests, and an application with links only would need an approval that approves nothing.

### D11. Every rule is stated for one hop, so a chain of any shape is served hop by hop
The chain that motivates this change is one of many: an alias, a router in decision mode, a second alias and a
model. Other chains are as likely: an application in front of a routed name, an application that calls another
application, a router that an application calls. So no rule reads the shape of the chain. A hop is allowed by the
caller's own rights or by a link of the deployment that makes it (D3 to D5). The key of what is reached holds the
right to that deployment only (D6). A router answers under the name it was called by, its own or that of the alias
in front, as today (D7, D8). The limits of a hidden deployment follow the deployment the client called (D7).
Everything a hop needs is in its pass or in the incoming key.

**Rejected: rules for the chain of an alias, a router, a second alias and a model** - an application in front of a
routed alias, and a router that an application calls through a link, would each need a case of their own or stay
without a grant.

### D12. Core's own request for a stored response reaches an alias by the key Core issued to that alias's pass
Core follows a background response with the key of the pass that started it. The pass of an alias mints that key
for its target pass: it names the alias as its holder and grants the target only. When the alias was reached by a
link, neither the caller's roles nor that key open the alias again, so Core's poll would be refused and the job's
rows written without the result and its usage. So a request for a stored response is granted the alias that created
it when the request's key was issued to that alias's pass. Core sends that key to itself only, to the target pass
and with its polls, so the rule opens nothing to a holder or to an origin. A name a config route also has does not
count, as in D5. The grant is the pass's grant of D4: the request goes on as a call of the alias does, and the alias
grants its target for the next pass. It does not read the link the alias was reached by, so dropping that link does
not stop a job that is running; a router's link further down is still read (D8).

**Rejected: the alias's own grant in the key its pass mints** - the check made when an alias's target is resolved
would have to honour an entry of the key, which the per-request permission API can write for a stored alias (D4).
**Rejected: the same rule for every deployment** - a model or an application that was granted already has its
grant in the key Core mints for its origin (D6), and that key leaves Core.
**Rejected: leaving the poll refused** - the spend of a background response behind a holder's link would not be
recorded.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A router declares `resourceDependencies` | the config file load fails, a `PUT` answers `400` (unknown field) | read and checked as delegated links | router-deployment "Delegated links of a router" |
| An entry with `delegate: true` in an application of the config file or the platform bucket | unknown field: the config file load fails, a `PUT` answers `400` | a delegated link | resource-dependencies "Delegated links of an application" |
| An entry with `delegate: true` in an application of another bucket | `400` (unknown field) | `400` `Invalid resource dependencies` | resource-dependencies "Delegated links" |
| A candidate the router has a link to, which the caller's roles do not admit, a choice the caller steered included | skipped, reason `forbidden` | served | router-deployment "Granted candidates" |
| A linked deployment that an application or a proxy router calls back for, which the caller's roles do not admit | `403` | served | resource-dependencies "Call through a delegated link" |
| A feature request for a linked deployment, or a request under `/v1/deployments/<name>` for its description, limits or usage, with the holder's key | `403` | answered | resource-dependencies "Call through a delegated link" |
| A linked deployment closed to per-request keys, reached through the holder | skipped as `forbidden`, or `403` | served | router-deployment "Granted candidates", resource-dependencies "Call through a delegated link" |
| A linked alias whose `userRoles` do not admit the caller | skipped as `forbidden`, or `403` | served; it grants its target | the same two |
| A linked alias without `userRoles` whose target the caller may not use | skipped (`forbidden` for a config target, `unavailable` for a resource target the caller cannot read), or `403` | served; it grants its target | the same two |
| A linked router, or a linked alias over a router, that an application or a proxy router calls | `403` | the router decides, answers under its own name or the alias's, and grants its candidates by its own links | resource-dependencies "Links to routers and aliases" |
| Key for the origin or the interceptors of a granted deployment | no grant of the deployment, no `aliasName` | `READ` on the url, no `aliasName` | router-deployment "Grant of a candidate in the per-request key" |
| Limits of a granted deployment that admits none of the caller's roles, itself or by the alias in front of it | not reached: `403` | the caller's roles in the `userRoles` of the deployment the client called, an alias without `userRoles` counting as its target; all the caller's roles when there are none | resource-dependencies "Limits of a granted deployment", router-deployment "Limits of a granted candidate" |
| Core's poll of a background response that the pass of a linked alias started | not reached | answered: the key Core issued to that pass reaches the alias | resource-dependencies "Background response behind a delegated link" |
| Limits of a linked deployment that admits one of the caller's roles | its own rule | unchanged | resource-dependencies "Limits of a granted deployment" |
| Requests for a stored response of a granted candidate | `403` for a caller without rights on the candidate | served while the router is reached as a call reaches it and has the link | router-deployment "Stored response of a granted candidate" |
| A deployment without a link, a holder without links | - | unchanged | - |

## Effect per request

| What | Today | After | How it is measured |
|---|---|---|---|
| Core passes, body copies and parses | as many as the chain has hops | unchanged | the request counts the `RouterDecisionApiTest` cases assert |
| Redis and blob calls of a request that uses no link | - | unchanged: the new lookups are in the config, which is in memory (the router's link urls per candidate, the holder and its link urls on a request with a per-request key, the router and the alias in front of it on a request for a stored response) | rests on the code |
| Redis and blob calls of a pass that serves a granted deployment which admits none of the caller's roles | not reached | none when the deployment the client called is of the config; one read of the alias when it is a stored alias, as the alias a key names is read today, and one of its target when that alias has no `userRoles` and targets a resource | `DeploymentServiceTest`: the lookup runs in this case only |

## Risks / Trade-offs

- Core trusts the holder's choice among its links: any caller of a router or an application, or of an alias over
  it, can be served by any linked deployment when the holder chooses or calls it. A caller can steer a router that
  reads request headers, because a client's value wins over the `defaultHeaders` of the router and of an alias, and
  an application that follows what the request says. Where the choice must depend on who calls, the holder must
  take that from something the caller cannot set, or each audience needs a holder of its own with its own links.
- A per-request key acts for the holder it was issued to. Core sends that key to the holder's origin, to its feature
  endpoints, to the upstreams of its routes, to its translator and to its MCP endpoint, and each of them, and
  whoever they hand the key to, reaches the holder's links for as long as the key lives: the request, or a
  background job the holder started.
- A route that has the name of a holder switches the holder's links off at a call back (D5), and nothing reports
  it. A request that started at a route takes, for the limits of D7, the `userRoles` of a deployment that has the
  route's name, when there is one.
- The limits of a hidden deployment follow the deployment the client called, not the last name the caller could
  call on the way (D7). A caller who calls an application that is open to more roles than an alias, and reaches a
  hidden model through that alias, gets the limits of the roles the application admits; a direct call of the alias
  gives those of the alias's audience.
- A link of a router in decision mode to a router, or to an alias over one, is accepted and never used: such a
  candidate is refused with `502`, as today (D9).
- Closing a deployment to callers rests on its `userRoles`. A `READ` entry on a config deployment's url in a key
  passes them whoever wrote it. The per-request permission API writes such entries for a resource the caller can
  read and refuses urls of the platform bucket, so only Core writes one for a config deployment or a platform
  alias. For a stored alias the API can write one, and the check made when the alias's target is resolved keeps the
  alias closed; that check must go on ignoring the key's entry (D4).
- The key Core issues to an alias's pass reaches that alias again for a stored response request (D12). It is safe
  only while that key stays inside Core: a change that hands the key of an alias's pass to an origin or an
  interceptor would open the alias to it.
- A deployment closed to per-request keys that a holder has a link to is served to every application that calls the
  holder with a caller's key. To keep applications out, the holder itself has to be closed to them.
- A granted alias without `userRoles` is served whatever its target lets the caller do, a resource the caller cannot
  read included: the alias then grants `READ` on it for the call. Both the link and the alias's `target` are written
  by an admin.
- A router's links and the router service's own configuration name the same deployments in two places. A missing
  link shows only as a candidate skipped with `forbidden` in the decision record, and the next candidate serves.
- The section is long: one entry per deployment the holder may reach, until a folder can be a target.
- A link of a config-file application that breaks the entry rules is not reported: it grants nothing (D9).
- A deployment that asks for the user's consent cannot be served as a hidden deployment: the consent requests check
  the caller's own rights on it.
- Dropping a link closes the stored responses created through a router with it (D8), and a granted candidate with
  interceptors of its own never opens them. A background job that is running when a router's link is dropped may
  end early: the polls of the passes in front of the router are refused there, and their rows are written without
  the result and its usage. The pass that served the candidate keeps its key and ends as usual.

## Migration Plan

none for existing routers and applications: without delegated links nothing changes. `resourceDependencies` of a
router and `delegate` of an entry are new fields. A node of an earlier version cannot load a config file that
declares either: a reload keeps the previous config for every entity, and a restart fails. From the platform bucket
it skips only that router or application. Declare links after every node runs this version, and remove them before
rolling back.

## Code map

- Declaration: `Router.java` gets the section as `Application.java` declares it, in both spellings;
  `ResourceDependency.java` gets `delegate`, left out of the JSON when false. A router's entries are checked in
  `ConfigPostProcessor.java:validateRouterInvariants`, next to `ConfigPostProcessor.java:validateDecision`, which runs
  at the config load and on every write. An application's entries are checked by
  `ResourceDependencyValidator.java:collectShapeIssues` (`ResourceDependencyValidator.java:findShapeError` and
  `validateShape` are what the write paths call: `ResourceController.java:validateCustomApplication`,
  `ConfigResourceController.java:handleAppOrToolSetPut`, `ConfigApplyService.java`, `ConfigValidationService.java`);
  it needs to know whether the application is of the platform bucket, and `ResourceDependencyValidator.java:checkTarget`
  must not hold a link to the declarable types: a link's targets are those of D9. `ApplicationService.java` compares a
  non-admin's section with the stored one, as before. Docs `docs/dynamic-settings/routers.md` and
  `docs/dynamic-settings/applications.md`; `docs/open_api_core.yaml` is generated from the entities by the
  `generate_openai_spec` job of the PR.
- Consent (D10): one view of an application's entries without the links, for `AdminConsentService.java`,
  `ConsentService.java:resourceEntriesOf` and `ResolveResourceDependenciesFn.java:apply`, which must not resolve a
  link as a request, and for `ApplicationService.java:declaresDependencies` and its copy in
  `ExternalServiceService.java`, which decide whether a write withdraws the approval.
- The pass's grant: a field of `ProxyContext.java`. For a decision router it is set for the current candidate where
  the four deciding controllers serve it (`ChatCompletionsController.java:serveCandidate`,
  `ResponsesController.java:serveCandidate`, `MessagesBaseController.java:serveCandidate`,
  `DeploymentPostController.java:handleDeployment`) from `RouterDecision.java:current` and the router's links, and by
  `ResponseItemController.java:loadMapping` (D8). For a holder's request (D5) the same field is set before the
  lookup, only while the pass has no decision, so that a router's candidates are not granted by it: by
  `DeploymentService.java:findCallableDeployment`, which the calls, the feature requests
  (`DeploymentFeatureController.java`) and the stored response requests go through, and by the two views of D5
  (`DeploymentController.java:getDeploymentInfo`, `LimitController.java`). It is not set inside
  `DeploymentService.java:findDeployment`: that method also serves `ApplicationController.java:getApplication`,
  `ApplicationRouteController.java:getRoutes`, `McpResourceController.java`, `ResourceCredentialsController.java`,
  `ConsentService.java`, `AdminConsentService.java` and `ResourceController.java:validateCustomApplication`, which
  must not get the grant. The key's holder is `ApiKeyData.java:sourceDeployment`, looked up among the applications
  and the proxy routers of the config, and skipped when a route of the config has that name. A holder's links are
  its entries that pass the link rules (D9), without a link to an alias of type toolset
  (`Alias.java:getEffectivePresentation`). The lookup only sets the field and never clears it, so the grant of a
  stored response request (D8) stays. `DeploymentController.java:getDeployment` checks the caller's roles itself and
  stays as it is. A deployment is matched by its url:
  `DeploymentGrants.java:urlOf` for a config deployment, the name itself for a stored alias, whose name holds only
  letters, digits, `.`, `_` and `-`. `DeploymentService.java:isGranted` is what `DeploymentService.java:findDeployment`,
  `findStoredAlias` and the `accessibleByPerRequestKey` checks already call
  (`ChatCompletionsController.java:setupDeployment`, `ResponsesController.java`, `MessagesBaseController.java`,
  `DeploymentPostController.java:handleDeployment`). One check does not read a grant today:
  `AliasService.java:hasAccess` behind `AliasService.java:resolveUsableTarget`. A granted alias passes it whole, the
  read access to a resource target included, by the pass's grant only and never by the key's entry (D4):
  `DeploymentService.java:findStoredAlias` already lets a key with `READ` on a stored alias's url through, and this
  check is what keeps that alias closed. `DeploymentPostController.java:handleDeployment` is the only path of embeddings and re-enters
  itself per candidate, so the grant is set there per candidate too. Two callers of `isGranted` ask a narrower
  question, whether the alias the key names stands in front of the deployment, and have to read the key's entry
  alone (`DeploymentGrants.java:isGranted`), not the pass's grant: `RouterDecisionFlow.java:aliasCalled` and
  `DeploymentService.java:findCallingAlias`. Otherwise a router that an application reaches through a link would
  answer under the alias in front of the application (D7).
- Key: `ApiKeyData.java:initFromContext` (the alias pass branch and the carry branch, which a decision stops today),
  `ApiKeyData.java:grant`, `DeploymentGrants.java:urlOf`: the new branch reads the pass's grant, not the decision, so
  it also serves a call back and a stored response request, whose interceptor hop starts in
  `ResponseItemController.java:dispatch`. It sets no `aliasName`; the alias pass branch and the carry branch keep
  writing it as they do. `ApiKeyData.java:resolveRootDeployment` already puts the name the client called into every
  key. The key of a candidate's interceptors is minted in
  `BaseInterceptorController.java:handle`, after `RouterDecisionFlow.java:handOffToInterceptors` or, on deployments
  POST, after `DeploymentPostController.java:handleDeployment` closed the decision itself.
  `RouterDecisionFlow.java:mintDecideKey` and `mintKeyLike` stay as they are. The new branch grants only the
  deployment the key is minted for, when the pass's grant names it. A decide request key is minted for the router,
  so it never takes a candidate's grant; it takes the router's own when a holder's link granted the router (D5 sets
  it before the decision), as it keeps an alias's grant of the router today (D6). D5 skips a holder that is a
  router in decision mode.
- Limits: `RateLimiter.java:getLimitByUser` finds the roles as today, by the alias in front
  (`ProxyContext.java:callingAlias`, which `DeploymentService.java:findCallableDeployment` sets from
  `DeploymentService.java:findCallingAlias`) or by the deployment's own `userRoles`. New: when the caller has roles,
  none of them is found this way and the deployment is granted (`DeploymentService.java:isGranted`, by the key or by
  the pass), the roles are those of the deployment the client called. `ApiKeyData.java:resolveRootDeployment` gives
  its name, on a root request and from the incoming key. `DeploymentService.java:findAlias` and
  `Config.java:selectDeployment` find it. For an alias without `userRoles` the roles are those of its target
  (`AliasService.java:findTarget` with the config, which reads a resource target from storage). A name they do not
  find, a target that is missing, and a deployment without `userRoles` give all the caller's roles. `findAlias` may read a stored alias, so the lookup runs where `findCallableDeployment` runs, on the
  task executor, and only in this case; its result goes on the context next to the calling alias. `LimitController.java`
  asks `RateLimiter.java:getLimitStats` and `getDeploymentUsage` after a plain `findDeployment`, without the calling
  alias, today too; for a granted deployment the same lookup is made there, so that the two views report the limits
  a call is checked against. A calling alias that is gone since gives the deployment's own roles, as today, and
  when they leave the caller none, the same fallback. `RouterDecision.java:answerName` and
  `RouterDecisionFlow.java:aliasCalled` keep their one use, the name in the answer.
- Stored responses: `ResponseItemController.java:loadMapping`, `ReplaceResponseIdFn.java:saveIdMapping` and
  `ResponsesController.java:rewriteResponseId` (`ResponseMapping.router`, written only where the pass has the
  decision), `AliasTargets.java:isRouterPath` and `AliasTargets.java:resolve` to find the router behind an alias.
  The router is reached when the key's entry grants it (`DeploymentGrants.java:isGranted`), or when the stored name
  passes what `DeploymentService.java:findDeployment` checks: the caller's roles, or a link of the key's holder
  (D5).
  `BackgroundJobService.java:poll` sends the `GET` with the job's key, the one its pass minted
  (`BackgroundJobRecord.java:from`), so D8 has to hold for that key too: a `403` there makes Core give up, and the
  job's rows are written without the result and its usage. A job through a chain of aliases is one job per pass,
  each polled with its own key. The key of an alias's pass names the alias as its holder and grants the target
  only, so today its poll passes when the caller's roles admit the alias. D12 adds the case where they do not:
  in `loadMapping`, before the lookup, the pass is granted `ResponseMapping.deploymentName` when that name is an
  alias (`DeploymentService.java:findAlias`), equals `ApiKeyData.java:sourceDeployment` of the request's key and is
  not the name of a config route. The mapping and the key take the name from the same place, the deployment of the
  pass (`ReplaceResponseIdFn.java:saveIdMapping`, `ApiKeyData.java:initFromContext`).
  `BackgroundJobService.java:processResult` looks the deployment up in the config without an access check.
- Not touched: `AutoShareDeploymentFn.java:apply` and `DeploymentService.java:toResourceDescriptor`, which check the
  read access to a resource (D9); `ConsentService.java:buildConsent`.
- Tests: `RouterDecisionApiTest` with `dial-config/router-decision.json` and `router-decision-interceptors.json`
  (`forbiddenFirstCandidateSkipped`, `decisionThroughAnAlias`, `aliasOverRouterAfterGlobalInterceptor`,
  `storedResponseThroughAnAliasReadBackNamesTheAlias`), `AliasInProcessApiTest.routerInDecisionModeBehindAnAlias`,
  `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheLending` (how a test calls Core with the key an application
  received), `ApiKeyDataTest`, `DeploymentServiceGrantTest`, `ConfigPostProcessorTest`,
  `ResourceDependencyValidatorTest`, `ResourceDependencyApiTest`, `ResourceDependencyConsentApiTest`,
  `ResolveResourceDependenciesFnTest`.
