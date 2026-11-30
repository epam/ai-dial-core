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
it looks that deployment up again with the caller's key.

## Decisions

### D1. The router declares what it may grant as a list of names in `decision.grants`
A verdict names its candidates by deployment name, so the declaration uses the same names: config deployments and
stored aliases. Whoever writes the router writes the list: an admin, in the config file or the platform bucket. That
is the consent, as the `target` of an alias is. The list is the concrete-target form of the declared reach in
"Delegated link v1"; a folder or a link form can be added later behind the same check.

**Rejected: `resourceDependencies` on the router** - on an application that list is a request, bounded by the
caller's own reach and by admin consent. The same field on a router would mean the opposite: a right the caller does
not have. The delegated form of an entry (a `delegate` flag, an `execute` right) is not in Core, and
alias-grant-as-shared-resource kept its one-entry list internal.
**Rejected: the list on each alias in front of the router** - what a router chooses for the callers of one alias is
the router's own configuration, which changes without a change of Core's config; a copy per alias in Core would have
to follow it. A router called directly would grant nothing.
**Rejected: a folder or a name pattern** - config deployments have no folders, and a pattern grants deployments that
are added later and that nobody reviewed.
**Rejected: a flag that grants every candidate** - every deployment of the config would be reachable through one
router.

### D2. `grants` adds a right and does not close the list of candidates
A candidate outside `grants` is checked as today. A router without `grants` does not change, and one router can
choose both open and granted deployments. A candidate in `grants` is granted whether or not the caller may call it:
Core does not read the caller's roles on it.

**Rejected: with `grants` declared, refuse every candidate outside it** - a second meaning of the field, a filter,
which the router's own configuration already is. A router would need the full list before it could grant one name.
**Rejected: grant only when the caller's own rights fail** - the limits of the same candidate would then depend on
which check passed.

### D3. The grant is the router's own, a fact of the pass that serves the candidate; an alias's grant of the router still stops at the decision
The candidate is served in the pass that decided, so the right belongs to that pass: its router names the current
candidate in `grants`. The pass holds the name it was granted, and `DeploymentService.isGranted` answers true for it
next to the key's `grantedDeployment`. So the checks that an alias's grant passes are passed the same way: the roles
when the candidate is found, `accessibleByPerRequestKey`, and the check of an alias candidate when its target is
resolved. That last check is the alias's `userRoles` or, for an alias without them, what it takes from its target:
the target's roles, or the caller's read access to a resource target. A granted alias passes it whole, as an alias
whose `userRoles` admit the caller does. The name moves with the candidate walk: the next candidate is granted only
if `grants` names it too. Nothing is taken from the incoming key: each hop grants by its own declaration.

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
router itself and the alias's name, as today. One url in `grantedDeployment` stays enough: a key
serves the pass of one deployment and candidates are served one at a time, so the set of urls that
alias-granted-deployment expected a router's grant to need is not needed.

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
that alias or router, checks that the caller may call it, and checks that the router's `grants` still names the
deployment that created the response; the pass is then granted that deployment as in D3. The lookup only adds the
grant: when the alias or router is gone, does not admit the caller or does not grant the deployment, the request is
checked as today, by the caller's own rights on the deployment. Nothing about the grant is stored. A response
created behind the candidate's own interceptors is saved by another pass, which does not know the router, and stays
closed.

**Rejected: a `granted` flag in the mapping** - a stored right that outlives the declaration: dropping a deployment
from `grants` would not close the responses it created.
**Rejected: leaving these requests `403`** - hiding a model would break the read back of every response created
through the router, a background job's included.

### D7. `grants` names config deployments and stored aliases, and Core does not check that they exist
An entry may name a deployment added later. A name that matches no candidate grants nothing; a router, or an alias
over a router, named there is refused when it is chosen, as today. An entry that names an application or toolset
resource grants nothing: the pass is granted only a config deployment or a stored alias, so such a resource is read
and checked with the caller's own rights. Only a blank or `null` entry is rejected.

**Rejected: rejecting unknown names when the router is loaded or written** - the validation of a router sees that
router only, and an alias whose target is missing is accepted the same way.
**Rejected: read access to a resource candidate** - the read check runs in more places than the lookup (the
auto-share step of an interceptor chain), and a resource is named in two forms, encoded and decoded.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A candidate in `grants` that the caller's roles do not admit, a choice the caller steered included | skipped, reason `forbidden` | served | router-deployment "Granted candidates" |
| A candidate in `grants` closed to per-request keys, the router called with one (behind an alias, or by an application) | skipped, reason `forbidden` | served | router-deployment "Granted candidates" |
| An alias in `grants` whose `userRoles` do not admit the caller | skipped, reason `forbidden` | served; it grants its target | router-deployment "Granted candidates" |
| An alias in `grants` without `userRoles` whose target the caller may not use | skipped: `forbidden` for a config target, `unavailable` for a resource target the caller cannot read | served; it grants its target | router-deployment "Granted candidates" |
| Key for the origin or the interceptors of a granted candidate | no grant of the candidate, no `aliasName` | `grantedDeployment`, `READ` on the url, and behind an alias with `userRoles` its `aliasName` | router-deployment "Grant of a candidate in the per-request key" |
| Limits of a candidate in `grants`, router behind an alias with `userRoles` | the candidate's own rule | the caller's roles that the alias admits | router-deployment "Limits of a granted candidate" |
| Limits of a candidate in `grants`, router called directly or behind an alias without `userRoles` | the candidate's own rule | all the caller's roles | router-deployment "Limits of a granted candidate" |
| Key of the target of an alias in `grants` | `aliasName` is the candidate alias | `aliasName` is the alias the router was called through when that alias has `userRoles`, else none | deployment-aliases "Alias name in the per-request key" |
| Requests for a stored response of a candidate in `grants` | `403` for a caller without rights on the candidate | served while the router grants it | router-deployment "Stored response of a granted candidate" |
| A candidate not in `grants`, a router without `grants` | - | unchanged | - |

## Effect per request

None: no pass, body copy, Redis call or blob call is added, today and after. What is added is in memory: one lookup
in the router's `grants` set per candidate, and for a request for a stored response created through a router one
lookup of that router and of the alias in front of it in the config (a stored public alias cannot target a router).
The key of a granted candidate holds one more `perRequestSharedResources` entry and up to two strings. Measured by
the request counts the `RouterDecisionApiTest` cases assert, which show no added pass or call to an origin; no test
counts Redis or blob calls, so that part rests on the code.

## Risks / Trade-offs

- Core trusts the router's choice inside `grants`: any caller of the router, or of an alias over it, can be served
  by any deployment in the list when the router chooses it. A caller can steer a router that reads request headers,
  because a client's value wins over the `defaultHeaders` of the router and of an alias. Where the choice must
  depend on which alias was called, either the router must take that from something the caller cannot set (the
  separate change alias-override-headers adds such a header), or each audience needs a router of its own with its
  own `grants`.
- A deployment closed to per-request keys and named in `grants` is served to every application that calls the
  router with a caller's key. To keep applications out, the router itself has to be closed to them.
- A granted alias without `userRoles` is served whatever its target lets the caller do, a resource the caller cannot
  read included: the alias then grants `READ` on it for the call. Both `grants` and the alias's `target` are written
  by an admin.
- `grants` and the router service's own configuration name the same deployments in two places. A name missing from
  `grants` shows only as a candidate skipped with `forbidden` in the decision record, and the next candidate serves.
- For a candidate the caller may call anyway, naming it in `grants` changes which of the caller's roles count for
  its limits (D2, D5).
- A deployment that asks for the user's consent cannot be served as a hidden candidate: the consent requests check
  the caller's own rights on it.
- Dropping a deployment from `grants` closes the stored responses created through it (D6), and a granted candidate
  with interceptors of its own never opens them. A background job that is still running through the dropped
  deployment ends early: Core's poll is refused, and the job's rows are written without the result and its usage.

## Migration Plan

none for existing routers: without `grants` nothing changes. `grants` is a new field of the router's `decision`
object. A node of an earlier version cannot load a config file that declares it: a reload keeps the previous config
for every entity, and a restart fails. From the platform bucket it skips only that router. Set `grants` after every
node runs this version, and remove it before rolling back.

## Code map

- The names are those of the branch of alias-granted-deployment, which this change is written on:
  `ApiKeyData.java:isServedDeploymentGranted` and `DeploymentGrants.java:isGranted` with a config argument are not on
  `development` yet.
- Declaration: `Router.java:Decision`; `ConfigPostProcessor.java:validateDecision`; docs
  `docs/dynamic-settings/routers.md`. `docs/open_api_core.yaml` is generated from `Router.java:Decision` by the
  `generate_openai_spec` job of the PR.
- The pass's grant: a field of `ProxyContext.java`, set for the current candidate where the four deciding
  controllers serve it (`ChatCompletionsController.java:serveCandidate`, `ResponsesController.java:serveCandidate`,
  `MessagesBaseController.java:serveCandidate`, `DeploymentPostController.java:handleDeployment`) from
  `RouterDecision.java:current` and the router's `grants`, and by `ResponseItemController.java:loadMapping` (D6). Read
  by `DeploymentService.java:isGranted`, which `DeploymentService.java:findDeployment`, `findStoredAlias` and the
  `accessibleByPerRequestKey` checks already call (`ChatCompletionsController.java:setupDeployment`,
  `ResponsesController.java`, `MessagesBaseController.java`, `DeploymentPostController.java:handleDeployment`). One check
  does not call it yet: `AliasService.java:hasAccess` behind `AliasService.java:resolveUsableTarget`; a granted alias
  passes it whole, the read access to a resource target included (D3). `DeploymentPostController.java:handleDeployment`
  is the only path of embeddings and re-enters itself per candidate, so the grant is set there per candidate too. A
  stored alias's name holds only letters, digits, `.`, `_` and `-`, so a verdict names it as its `name` does.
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
  `ConfigPostProcessorTest`.
