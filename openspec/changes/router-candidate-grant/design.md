# Design

## Context

A router in decision mode answers a list of candidate deployments, and Core serves the first usable one in the
router's own pass, as if the client had called it. Each candidate is looked up with the key that pass was called
with, so it is checked against the caller's roles and, when that key is a per-request key, against the candidate's
`accessibleByPerRequestKey`. An alias works the other way: it grants its target, and the key it mints for the target
pass names the one deployment Core granted. When an alias targets a router, that grant covers the router only: Core
does not carry it past the decision, so a deployment the router chooses must be open to the caller. An alias named
as a candidate is checked twice by its `userRoles`, when it is found and when its target is resolved. The limits of
an alias's target come from the caller's roles the alias admits, found through the alias name in the key. A stored
response remembers the deployment that created it and the name the router was called by, and each later request for
it looks that deployment up again with the caller's key. Core has one shape for a declared link, the resource
dependency: on an application it is a request, granted within the caller's own reach after an admin's consent, and
an alias's target is compiled into a one-entry list of it, granted by the alias's own authority.

## Decisions

### D1. The router declares its reach as delegated links in `resourceDependencies`
The design of the delegated link makes the router the second holder of the link an alias already is: the alias's
link names one target, the router's links name the deployments its choice is made among. So the router gets the
section an application has, with entries of the same shape, and each entry says what it is with `delegate: true`: a
right the holder gives its callers by its own authority, not a request bounded by the caller's reach. Whoever writes
the router writes the links: an admin, in the config file or the platform bucket. That is the consent, as the
`target` of an alias is, so no admin consent step applies. One section and one entry shape serve the validator and
the documentation, and a folder can join later as one more form of the target.

**Rejected: a plain list of names in the router's `decision` object** - shorter to write, and a second way to declare
reach next to the one Core has; a folder target, and any view of declared links, would need it translated.
**Rejected: `access: ["execute"]`, as the design of the delegated link writes it** - Core has no such access type:
alias-grant-as-shared-resource decided that `READ` stands for the right to call, and the grant is baked as `READ`.
**Rejected: `delegate` implied by the entry standing on a router** - the entry would mean two things by where it
stands. With the field a link reads the same anywhere, and an application's entry stays a request.
**Rejected: the links on each alias in front of the router** - what a router chooses for the callers of one alias is
the router's own configuration, which changes without a change of Core's config; a copy per alias in Core would have
to follow it. A router called directly would grant nothing.
**Rejected: a folder or a name pattern as the target** - config deployments have no folders, and a pattern grants
deployments that are added later and that nobody reviewed.
**Rejected: a flag that grants every candidate** - every deployment of the config would be reachable through one
router.

### D2. A link adds a right and does not close the list of candidates
A candidate without a link is checked as today. A router without links does not change, and one router can choose
both open and granted deployments. A candidate with a link is granted whether or not the caller may call it: Core
does not read the caller's roles on it.

**Rejected: with links declared, refuse every candidate without one** - the design of the delegated link refuses a
choice outside the declared links, at the router's call back to Core, where every choice is lent. A decision router
may also choose open deployments, and nothing is granted outside the links either way. Once every candidate is
closed to callers, the two rules give the same answers.
**Rejected: grant only when the caller's own rights fail** - the limits of the same candidate would then depend on
which check passed.

### D3. The grant is the router's own, a fact of the pass that serves the candidate; an alias's grant of the router still stops at the decision
The candidate is served in the pass that decided, so the right belongs to that pass: its router has a delegated link
to the current candidate. The pass holds the name it was granted, and `DeploymentService.isGranted` answers true for
it next to the key's `grantedDeployment`. So the checks that an alias's grant passes are passed the same way: the
roles when the candidate is found, `accessibleByPerRequestKey`, and the check of an alias candidate when its target
is resolved. That last check is the alias's `userRoles` or, for an alias without them, what it takes from its target:
the target's roles, or the caller's read access to a resource target. A granted alias passes it whole, as an alias
whose `userRoles` admit the caller does. The name moves with the candidate walk: the next candidate is granted only
if the router has a link to it too. Nothing is taken from the incoming key: each hop grants by its own declaration.

**Rejected: writing the candidate into the incoming key's `grantedDeployment`** - that key is the caller's, or the
alias pass's own record shared in process; it holds one url, the router's; a root request has no per-request key.
**Rejected: carrying the alias's grant past the decision** - the alias grants one target, the router; what the router
may choose is the router's to declare.

### D4. The key of what serves a granted candidate holds the grant, as the key of an alias's target does
The interceptors in front of the candidate and its call backs, such as a translator's, call Core for the candidate
with a key Core minted. Without the grant in that key they answer `403`. So a key that a pass mints for the origin
or the interceptors of the deployment it was granted (D3) gets that deployment's url in `grantedDeployment` and
`READ` on it. This holds for the deciding pass and for the pass of a stored response request (D6), which goes
through the candidate's interceptors too. From there the existing rule applies unchanged: the grant goes on for the
deployment a pass acts for, and for no other. A granted alias mints the grant of its target, as any alias pass does.
A decide request key, the first or a later one, gets no candidate's grant; behind an alias it keeps the grant of the
router itself and the alias's name, as today. Only the chosen deployment is in the key, never the router's whole
reach, and one url in `grantedDeployment` stays enough: a key serves the pass of one deployment and candidates are
served one at a time, so the set of urls that alias-granted-deployment expected a router's grant to need is not
needed.

**Rejected: reading the right from the execution path (the router just before the deployment)** - a path is not a
right: every pass below the candidate would pass too.

### D5. The limits of a granted candidate follow the alias the router was called through, or else all the caller's roles
The roles that count for the limits are the ones that admitted the caller. When the router was called through an
alias with `userRoles`, those are the alias's: the candidate stands where the alias's target stands on a plain alias
call. The decision already holds that alias's name for the answer; for a granted candidate it is also the calling
alias, taken from the decision and not from the incoming key, and it goes into the keys of D4 and into the key a
granted alias mints for its target. When no such alias admitted the caller (the router was called directly, or
through an alias without `userRoles`), the pass has no calling alias and those keys carry no alias name, and a
deployment that is granted with no alias named takes the limits of all the caller's roles, as a deployment without
`userRoles` does. An alias the key names that is gone since keeps today's rule, the deployment's own roles. The
`userRoles` of the granted candidate itself are not read (D2), an alias's included.

**Rejected: all the caller's roles in every case** - a role outside the alias's audience would widen or narrow what
the alias's callers get, which alias-grant-as-shared-resource removed.
**Rejected: the candidate's own `userRoles`** - a hidden candidate admits no role, so only the `default` role's
limits would apply: hiding a model would switch its role limits off.
**Rejected: the router's `userRoles` when it is called directly** - the key has no field for a router's name; left
for a later change (see the proposal).

### D6. A stored response of a granted candidate is opened by the router's declaration as it is then
The response mapping already holds the name the router was called by. For a request for such a response Core finds
that alias or router, checks that the caller may call it, and checks that the router still has a link to the
deployment that created the response; the pass is then granted that deployment as in D3. The lookup only adds the
grant: when the alias or router is gone, does not admit the caller or has no link to the deployment, the request is
checked as today, by the caller's own rights on the deployment. Nothing about the grant is stored. A response
created behind the candidate's own interceptors is saved by another pass, which does not know the router, and stays
closed.

**Rejected: a `granted` flag in the mapping** - a stored right that outlives the declaration: dropping a link would
not close the responses created through it.
**Rejected: leaving these requests `403`** - hiding a model would break the read back of every response created
through the router, a background job's included.

### D7. A link targets a config model, application or alias, or a stored alias, by url, and Core does not check that the target exists
A config deployment is addressed as `<type>/platform/<name>`, the url alias-grant-as-shared-resource gave the grant
of a config deployment, whether it comes from the config file or the platform bucket; so a config alias is
`aliases/platform/<name>`. A stored alias is addressed by its own url, `aliases/public/<name>`. A router's link may
name an alias, which an alias's own `target` may not: the chain of the proposal needs it, and it cannot loop,
because a router, or an alias over a router, is refused as a candidate. The entry keeps the shape rules of an
application's entry (kind, link id, target, access). On top, a router's entry must be delegated, ask for `read` only
and target one of these urls. The rules run wherever a router is validated: at the config load and on every write.
A target may be added later, so Core does not check that it exists, and a link whose target is missing grants
nothing.

**Rejected: rejecting unknown targets when the router is loaded or written** - the validation of a router sees that
router only, and an alias whose target is missing is accepted the same way.
**Rejected: an application or toolset resource as the target** - the read check of a resource runs in more places
than the lookup (the auto-share step of an interceptor chain), and a resource is named in two forms, encoded and
decoded.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A router declares `resourceDependencies` | the config file load fails, a `PUT` answers `400` (unknown field) | read and checked as delegated links | router-deployment "Delegated links of a router" |
| An application's entry with `delegate: true` | unknown field: `400`, a config file fails to load | `400` `Invalid resource dependencies`; from a config file it adds nothing to the key | resource-dependencies "Delegated links" |
| A granted candidate that the caller's roles do not admit, a choice the caller steered included | skipped, reason `forbidden` | served | router-deployment "Granted candidates" |
| A granted candidate closed to per-request keys, the router called with one (behind an alias, or by an application) | skipped, reason `forbidden` | served | router-deployment "Granted candidates" |
| A granted alias whose `userRoles` do not admit the caller | skipped, reason `forbidden` | served; it grants its target | router-deployment "Granted candidates" |
| A granted alias without `userRoles` whose target the caller may not use | skipped: `forbidden` for a config target, `unavailable` for a resource target the caller cannot read | served; it grants its target | router-deployment "Granted candidates" |
| Key for the origin or the interceptors of a granted candidate | no grant of the candidate, no `aliasName` | `grantedDeployment`, `READ` on the url, and behind an alias with `userRoles` its `aliasName` | router-deployment "Grant of a candidate in the per-request key" |
| Limits of a granted candidate, router behind an alias with `userRoles` | the candidate's own rule | the caller's roles that the alias admits | router-deployment "Limits of a granted candidate" |
| Limits of a granted candidate, router called directly or behind an alias without `userRoles` | the candidate's own rule | all the caller's roles | router-deployment "Limits of a granted candidate" |
| Key of the target of a granted alias | `aliasName` is the candidate alias | `aliasName` is the alias the router was called through when that alias has `userRoles`, else none | deployment-aliases "Alias name in the per-request key" |
| Requests for a stored response of a granted candidate | `403` for a caller without rights on the candidate | served while the router has the link | router-deployment "Stored response of a granted candidate" |
| A candidate without a link, a router without links | - | unchanged | - |

## Effect per request

None: no pass, body copy, Redis call or blob call is added, today and after. What is added is in memory: one lookup
per candidate in the set of the router's link urls, and for a request for a stored response created through a router
one lookup of that router and of the alias in front of it in the config (a stored public alias cannot target a
router). The key of a granted candidate holds one more `perRequestSharedResources` entry and up to two strings.
Measured by the request counts the `RouterDecisionApiTest` cases assert, which show no added pass or call to an
origin; no test counts Redis or blob calls, so that part rests on the code.

## Risks / Trade-offs

- Core trusts the router's choice among its links: any caller of the router, or of an alias over it, can be served
  by any linked deployment when the router chooses it. A caller can steer a router that reads request headers,
  because a client's value wins over the `defaultHeaders` of the router and of an alias. Where the choice must
  depend on which alias was called, either the router must take that from something the caller cannot set (the
  separate change alias-override-headers adds such a header), or each audience needs a router of its own with its
  own links.
- A deployment closed to per-request keys that a router has a link to is served to every application that calls the
  router with a caller's key. To keep applications out, the router itself has to be closed to them.
- A granted alias without `userRoles` is served whatever its target lets the caller do, a resource the caller cannot
  read included: the alias then grants `READ` on it for the call. Both the router's link and the alias's `target` are
  written by an admin.
- The router's links and the router service's own configuration name the same deployments in two places. A missing
  link shows only as a candidate skipped with `forbidden` in the decision record, and the next candidate serves.
- The section is long: one entry per deployment the router may choose, until a folder can be a target.
- For a candidate the caller may call anyway, a link changes which of the caller's roles count for its limits (D2,
  D5).
- A deployment that asks for the user's consent cannot be served as a hidden candidate: the consent requests check
  the caller's own rights on it.
- Dropping a link closes the stored responses created through it (D6), and a granted candidate with interceptors of
  its own never opens them. A background job that is still running through the dropped link ends early: Core's poll
  is refused, and the job's rows are written without the result and its usage.

## Migration Plan

none for existing routers and applications: without delegated links nothing changes. `resourceDependencies` of a
router and `delegate` of an entry are new fields. A node of an earlier version cannot load a config file that
declares either: a reload keeps the previous config for every entity, and a restart fails. From the platform bucket
it skips only that router. Declare links after every node runs this version, and remove them before rolling back.

## Code map

- The names are those of the branch of alias-granted-deployment, which this change is written on:
  `ApiKeyData.java:isServedDeploymentGranted` and `DeploymentGrants.java:isGranted` with a config argument are not on
  `development` yet.
- Declaration: `Router.java` gets the section as `Application.java` declares it, in both spellings;
  `ResourceDependency.java` gets `delegate`, left out of the JSON when false. A router's entries are checked in
  `ConfigPostProcessor.java:validateRouterInvariants`, next to `ConfigPostProcessor.java:validateDecision`, which runs
  at the config load and on every write; the entry rules to reuse are in
  `ResourceDependencyValidator.java:collectShapeIssues`, which also gets the refusal of `delegate` on an application
  (`ResourceDependencyValidator.java:findShapeError` is what the write paths call).
  `ResolveResourceDependenciesFn.java:apply` skips a delegated entry of a config-file application. Docs
  `docs/dynamic-settings/routers.md`; `docs/open_api_core.yaml` is generated from the entities by the
  `generate_openai_spec` job of the PR.
- The pass's grant: a field of `ProxyContext.java`, set for the current candidate where the four deciding
  controllers serve it (`ChatCompletionsController.java:serveCandidate`, `ResponsesController.java:serveCandidate`,
  `MessagesBaseController.java:serveCandidate`, `DeploymentPostController.java:handleDeployment`) from
  `RouterDecision.java:current` and the router's links, and by `ResponseItemController.java:loadMapping` (D6). A
  candidate is matched by its url: `DeploymentGrants.java:urlOf` for a config deployment, the name itself for a
  stored alias, whose name holds only letters, digits, `.`, `_` and `-`. Read by `DeploymentService.java:isGranted`,
  which `DeploymentService.java:findDeployment`, `findStoredAlias` and the `accessibleByPerRequestKey` checks already
  call (`ChatCompletionsController.java:setupDeployment`, `ResponsesController.java`, `MessagesBaseController.java`,
  `DeploymentPostController.java:handleDeployment`). One check does not call it yet: `AliasService.java:hasAccess`
  behind `AliasService.java:resolveUsableTarget`; a granted alias passes it whole, the read access to a resource
  target included (D3). `DeploymentPostController.java:handleDeployment` is the only path of embeddings and re-enters
  itself per candidate, so the grant is set there per candidate too.
- Key: `ApiKeyData.java:initFromContext` (the alias pass branch and the carry branch, which a decision stops today),
  `ApiKeyData.java:grant`, `DeploymentGrants.java:urlOf`: the new branch reads the pass's grant, not the decision, so
  it also serves a stored response request, whose interceptor hop starts in `ResponseItemController.java:dispatch`.
  The key of a candidate's interceptors is minted in `BaseInterceptorController.java:handle`, after
  `RouterDecisionFlow.java:handOffToInterceptors` or, on deployments POST, after
  `DeploymentPostController.java:handleDeployment` closed the decision itself. `RouterDecisionFlow.java:mintDecideKey`
  and `mintKeyLike` stay as they are: the pass's grant must not reach a decide request key.
- Limits: the alias the router was called through is `RouterDecisionFlow.java:aliasCalled`, kept in the field
  `RouterDecision.java:answerName` (`getAnswerName` falls back to the router's name and cannot be used).
  `DeploymentService.java:findCallingAlias` reads the incoming key's `aliasName`, which is right for a key's grant and
  wrong for the pass's grant: an application reached through one alias may call the router. Only an alias with
  `userRoles` becomes the calling alias of a granted candidate, and the `Alias` the pass found when it looked the
  router up (`ProxyContext.java:callingAlias`) is kept for the candidates.
  `findCallableDeployment`, `RateLimiter.java:getLimitByUser` (a deployment granted with no alias named, by the pass
  or by the key: all the caller's roles, where today the deployment's own `userRoles` are read; a named alias that
  is gone since keeps the deployment's own).
- Stored responses: `ResponseItemController.java:loadMapping`, `ReplaceResponseIdFn.java:saveIdMapping` and
  `ResponsesController.java:rewriteResponseId` (`ResponseMapping.router`, written only where the pass has the
  decision), `AliasTargets.java:isRouterPath` and `AliasTargets.java:resolve` to find the router behind an alias,
  `BackgroundJobService.java:poll` sends the `GET` with the job's key, so D6 has to hold for that key too: a `403`
  there makes Core give up, and the job's rows are written without the result and its usage. A job through a chain
  of aliases is one job per pass, each polled with its own key. `BackgroundJobService.java:processResult` looks the
  deployment up in the config without an access check.
- Not touched: `AutoShareDeploymentFn.java:apply` and `DeploymentService.java:toResourceDescriptor`, which check the
  read access to a resource (D7); `ConsentService.java:buildConsent`.
- Tests: `RouterDecisionApiTest` with `dial-config/router-decision.json` and `router-decision-interceptors.json`
  (`forbiddenFirstCandidateSkipped`, `decisionThroughAnAlias`, `aliasOverRouterAfterGlobalInterceptor`,
  `storedResponseThroughAnAliasReadBackNamesTheAlias`), `AliasInProcessApiTest.routerInDecisionModeBehindAnAlias`,
  `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheGrant`, `ApiKeyDataTest`, `DeploymentServiceGrantTest`,
  `ConfigPostProcessorTest`, `ResourceDependencyValidatorTest`, `ResourceDependencyApiTest`,
  `ResolveResourceDependenciesFnTest`.
