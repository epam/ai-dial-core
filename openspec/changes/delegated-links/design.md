# Design

## Context

A router in decision mode answers a list of candidate deployments, and Core serves the first usable one in the
router's own pass, as if the client had called it. An application, and a router in proxy mode, receive a per-request
key with the request and call Core back with it; the key records which deployment Core issued it to. In both cases
the deployment that is reached is checked against the caller's own roles and, with a per-request key, against its
`accessibleByPerRequestKey`. An alias works the other way: it grants its target, and the key it mints for the target
pass holds `READ` on the target's url, which is the right to call it; over a router that grant stops at the decision. An alias named as a
candidate is checked twice by its `userRoles`, when it is found and when its target is resolved. The limits of an
alias's target come from the caller's roles the alias admits, found through the alias name in the key. A stored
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
**Rejected: grant only when the caller's own rights fail** - the limits of the same deployment would then depend on
which check passed.

### D4. For a decision router the grant is a fact of the pass that serves the candidate; an alias's grant of the router still stops at the decision
The candidate is served in the pass that decided, so the right belongs to that pass: its router has a delegated link
to the current candidate. The pass holds the name it was granted, and `DeploymentService.isGranted` answers true for
it next to the key's `READ` entry. So the checks that an alias's grant passes are passed the same way: the
roles when the candidate is found, `accessibleByPerRequestKey`, and the check of an alias candidate when its target
is resolved. That last check is the alias's `userRoles` or, for an alias without them, what it takes from its target:
the target's roles, or the caller's read access to a resource target. A granted alias passes it whole, as an alias
whose `userRoles` admit the caller does. The name moves with the candidate walk: the next candidate is granted only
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
the requests under `/v1/deployments/<name>` for its description, limits and usage: the requests that look a
deployment up the common way, where the key of an alias's target is honoured today. The single-item views under
`/openai/` and the routes of an application check the caller's roles themselves and are not covered. The grant
covers that deployment only: when the request names a router in decision mode, the candidates are granted by the
router's own links (D4), and the holder's links are not read for them. Nothing is added to the holder's key, and
the links are read as they are then: a link that is removed stops granting on the next request. Only an entry that
passes the link rules counts (D9). A route's key names the route in the field that names the holder, and routes do
not share the namespace of deployments, so a holder whose name a route also has grants nothing. A router in decision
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
the grant goes on for the deployment a pass acts for, and for no other. A granted alias mints the grant of its
target, as any alias pass does. A decide request key, the first or a later one, gets no candidate's grant; behind an
alias it keeps the grant of the router itself and the alias's name, as today. Only the one deployment is in the key,
never the holder's whole reach.

**Rejected: reading the right from the execution path (the holder just before the deployment)** - a path is not a
right: every pass below the deployment would pass too.

### D7. The limits of a granted deployment follow the alias the holder was called through, or else all the caller's roles
The roles that count for the limits are the ones that admitted the caller. When the holder was called through an
alias with `userRoles`, those are the alias's: the granted deployment stands where the alias's target stands on a
plain alias call. For a decision router the decision already holds that alias's name for the answer; it is taken
from the decision and not from the incoming key. For a call back it is the alias name of the holder's key, which
that key carries next to the grant of the holder itself. The name goes into the keys of D6 and into the key a
granted alias mints for its target. So through a chain of holders it goes on with the grant: a holder reached
through another holder's link passes on the alias that holder was called through. When no such alias admitted the caller (the holder was called directly, or
through an alias without `userRoles`), the pass has no calling alias and those keys carry no alias name, and a
deployment that is granted with no alias named takes the limits of all the caller's roles, as a deployment without
`userRoles` does. An alias the key names that is gone since keeps today's rule, the deployment's own roles. The
`userRoles` of the granted deployment itself are not read (D3), an alias's included.

**Rejected: all the caller's roles in every case** - a role outside the alias's audience would widen or narrow what
the alias's callers get, which alias-grant-as-shared-resource removed.
**Rejected: the granted deployment's own `userRoles`** - a hidden deployment admits no role, so only the `default`
role's limits would apply: hiding a model would switch its role limits off.
**Rejected: the holder's `userRoles` when it is called directly** - the key has no field for a holder's name as the
source of roles; left for a later change (see the proposal).

### D8. A stored response of a granted candidate is opened by the router's declaration as it is then
The response mapping already holds the name the router was called by. For a request for such a response Core finds
that alias or router, checks that the caller may call it, and checks that the router still has a link to the
deployment that created the response; the pass is then granted that deployment as in D4. The lookup only adds the
grant: when the alias or router is gone, does not admit the caller or has no link to the deployment, the request is
checked as today, by the caller's own rights on the deployment. Nothing about the grant is stored. A response
created behind the candidate's own interceptors is saved by another pass, which does not know the router, and stays
closed. A response an application created through a link needs none of this: the application asks for it with its
own key, and D5 grants the deployment again.

**Rejected: a `granted` flag in the mapping** - a stored right that outlives the declaration: dropping a link would
not close the responses created through it.
**Rejected: leaving these requests `403`** - hiding a model would break the read back of every response created
through the router, a background job's included.

### D9. A link targets a config model, application or alias, or a stored alias, by url, and Core does not check that the target exists
A config deployment is addressed as `<type>/platform/<name>`, the url alias-grant-as-shared-resource gave the grant
of a config deployment, whether it comes from the config file or the platform bucket; so a config alias is
`aliases/platform/<name>`. A stored alias is addressed by its own url, `aliases/public/<name>`. The url is the
encoded one, as in the key's entry: a name with a character that needs encoding is written encoded. A link may name
an alias, which an alias's own `target` may not: the chain of the proposal needs it. A router is not a target,
because a router, or an alias over a router, is refused as a candidate. The rule is kept for an application too,
and a link to an alias over a router grants nothing: the key of an alias's target carries one alias name, which a
router answers under and which the limits read, and for a linked alias the two would differ. A link to an alias of
type toolset grants nothing either, as a toolset is not a target. Both are found when the link is used, because an
alias can be retargeted after the holder is written. The entry keeps the shape rules of an application's other
entries (kind, link id, target, access). On top, a link must ask for `read` only, target one of these urls and not
set `required`: a link is not resolved when the holder is called, so the field would do nothing. A router's entries
are checked wherever a router is validated, at the config load and on every write; an application's on every write
and in the admin manifest API, as its other entries are. An entry with `delegate: true` is never a request, whether
or not it passes these rules, and it grants only when it does: a link of a config-file application that breaks them
is not refused and grants nothing. Core finds holders in the config only, so a link that reached an application of
another bucket grants nothing either. A target may be added later, so Core does not check that it exists, and a
link whose target is missing grants nothing.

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
| Key for the origin or the interceptors of a granted deployment | no grant of the deployment, no `aliasName` | `READ` on the url, and behind an alias with `userRoles` its `aliasName` | router-deployment "Grant of a candidate in the per-request key" |
| Limits of a granted deployment, holder behind an alias with `userRoles` | the deployment's own rule | the caller's roles that the alias admits | router-deployment "Limits of a granted candidate", resource-dependencies "Limits of a deployment called through a delegated link" |
| Limits of a granted deployment, holder called directly or behind an alias without `userRoles` | the deployment's own rule | all the caller's roles | the same two |
| Key of the target of a granted alias | `aliasName` is the granted alias | `aliasName` is the alias the holder was called through when that alias has `userRoles`, else none | deployment-aliases "Alias name in the per-request key" |
| Requests for a stored response of a granted candidate | `403` for a caller without rights on the candidate | served while the router has the link | router-deployment "Stored response of a granted candidate" |
| A deployment without a link, a holder without links | - | unchanged | - |

## Effect per request

None: no pass, body copy, Redis call or blob call is added, since all that is new is a lookup in the config, which
is in memory (the router's link urls per candidate, the holder and its link urls on a request with a per-request
key, the router and the alias in front of it on a request for a stored response); measured by the request counts
the `RouterDecisionApiTest` cases assert, which show no added pass or call to an origin, while the absence of Redis
and blob calls rests on the code.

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
  it.
- Closing a deployment to callers rests on its `userRoles`. A `READ` entry in a key passes them whoever wrote it, and
  the per-request permission API writes such entries for a resource the caller can read. That API refuses urls of
  the platform bucket, so a config deployment and a platform alias cannot be opened this way; a deployment that has
  to stay closed belongs there.
- A deployment closed to per-request keys that a holder has a link to is served to every application that calls the
  holder with a caller's key. To keep applications out, the holder itself has to be closed to them.
- A granted alias without `userRoles` is served whatever its target lets the caller do, a resource the caller cannot
  read included: the alias then grants `READ` on it for the call. Both the link and the alias's `target` are written
  by an admin.
- A router's links and the router service's own configuration name the same deployments in two places. A missing
  link shows only as a candidate skipped with `forbidden` in the decision record, and the next candidate serves.
- The section is long: one entry per deployment the holder may reach, until a folder can be a target.
- For a deployment the caller may call anyway, a link changes which of the caller's roles count for its limits (D3,
  D7).
- A link of a config-file application that breaks the entry rules is not reported: it grants nothing (D9).
- A deployment that asks for the user's consent cannot be served as a hidden deployment: the consent requests check
  the caller's own rights on it.
- Dropping a link closes the stored responses created through a router with it (D8), and a granted candidate with
  interceptors of its own never opens them. A background job that is still running through a dropped link to an
  alias ends early: Core's poll is refused, and the job's rows are written without the result and its usage. A job
  of a linked model keeps the grant in its key and ends as usual.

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
  it needs to know whether the application is of the platform bucket. `ApplicationService.java` compares a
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
  `ResponseItemController.java:loadMapping` (D8). For a holder's request (D5) the same field is set in
  `DeploymentService.java:findDeployment`, only while the pass has no decision, so that a router's candidates are
  not granted by it: the key's holder is `ApiKeyData.java:sourceDeployment`, looked up among the applications and
  the proxy routers of the config, and skipped when a route of the config has that name. A holder's links are its
  entries that pass the link rules (D9), without a link to an alias of type toolset
  (`Alias.java:getEffectivePresentation`) or over a router (`AliasTargets.java:isRouterPath`). The lookup only sets
  the field and never clears it, so the grant of a stored response request (D8) stays. `findDeployment` serves the
  calls, the feature requests (`DeploymentFeatureController.java`) and the requests under `/v1/deployments/`
  (`DeploymentController.java:getDeploymentInfo`, `LimitController.java`). `DeploymentController.java:getDeployment` and
  the routes of an application (`ApplicationRouteController.java`) check the caller's roles themselves and stay as
  they are. A deployment is matched by its url:
  `DeploymentGrants.java:urlOf` for a config deployment, the name itself for a stored alias, whose name holds only
  letters, digits, `.`, `_` and `-`. `DeploymentService.java:isGranted` is what `DeploymentService.java:findDeployment`,
  `findStoredAlias` and the `accessibleByPerRequestKey` checks already call
  (`ChatCompletionsController.java:setupDeployment`, `ResponsesController.java`, `MessagesBaseController.java`,
  `DeploymentPostController.java:handleDeployment`). One check does not call it yet: `AliasService.java:hasAccess`
  behind `AliasService.java:resolveUsableTarget`; a granted alias passes it whole, the read access to a resource
  target included (D4). `DeploymentPostController.java:handleDeployment` is the only path of embeddings and re-enters
  itself per candidate, so the grant is set there per candidate too.
- Key: `ApiKeyData.java:initFromContext` (the alias pass branch and the carry branch, which a decision stops today),
  `ApiKeyData.java:grant`, `DeploymentGrants.java:urlOf`: the new branch reads the pass's grant, not the decision, so
  it also serves a call back and a stored response request, whose interceptor hop starts in
  `ResponseItemController.java:dispatch`. The key of a candidate's interceptors is minted in
  `BaseInterceptorController.java:handle`, after `RouterDecisionFlow.java:handOffToInterceptors` or, on deployments
  POST, after `DeploymentPostController.java:handleDeployment` closed the decision itself.
  `RouterDecisionFlow.java:mintDecideKey` and `mintKeyLike` stay as they are: the pass's grant must not reach a decide
  request key, and D5 skips a holder that is a router in decision mode.
- Limits: the alias a decision router was called through is `RouterDecisionFlow.java:aliasCalled`, kept in the field
  `RouterDecision.java:answerName` (`getAnswerName` falls back to the router's name and cannot be used).
  `DeploymentService.java:findCallingAlias` reads the incoming key's `aliasName`, which is right for a key's grant and
  for a call back, when the key grants the holder itself, and wrong for a candidate: an application reached through
  one alias may call the router. Only an alias with `userRoles` becomes the calling alias of a granted deployment,
  and the `Alias` the pass found when it looked the router up (`ProxyContext.java:callingAlias`) is kept for the
  candidates. `findCallableDeployment`, `RateLimiter.java:getLimitByUser`: the cases of a granted deployment. A
  calling alias with `userRoles`: the caller's roles in them, as today. Granted through a link, by the pass or by a
  key that names no alias, with no such alias in front of the holder: all the caller's roles, where today the
  deployment's own `userRoles` are read. The target of a plain call of an alias without `userRoles`, and a named
  alias that is gone since: the deployment's own, as today.
- Stored responses: `ResponseItemController.java:loadMapping`, `ReplaceResponseIdFn.java:saveIdMapping` and
  `ResponsesController.java:rewriteResponseId` (`ResponseMapping.router`, written only where the pass has the
  decision), `AliasTargets.java:isRouterPath` and `AliasTargets.java:resolve` to find the router behind an alias,
  `BackgroundJobService.java:poll` sends the `GET` with the job's key, so D8 has to hold for that key too: a `403`
  there makes Core give up, and the job's rows are written without the result and its usage. A job through a chain
  of aliases is one job per pass, each polled with its own key. `BackgroundJobService.java:processResult` looks the
  deployment up in the config without an access check.
- Not touched: `AutoShareDeploymentFn.java:apply` and `DeploymentService.java:toResourceDescriptor`, which check the
  read access to a resource (D9); `ConsentService.java:buildConsent`.
- Tests: `RouterDecisionApiTest` with `dial-config/router-decision.json` and `router-decision-interceptors.json`
  (`forbiddenFirstCandidateSkipped`, `decisionThroughAnAlias`, `aliasOverRouterAfterGlobalInterceptor`,
  `storedResponseThroughAnAliasReadBackNamesTheAlias`), `AliasInProcessApiTest.routerInDecisionModeBehindAnAlias`,
  `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheLending` (how a test calls Core with the key an application
  received), `ApiKeyDataTest`, `DeploymentServiceGrantTest`, `ConfigPostProcessorTest`,
  `ResourceDependencyValidatorTest`, `ResourceDependencyApiTest`, `ResourceDependencyConsentApiTest`,
  `ResolveResourceDependenciesFnTest`.
