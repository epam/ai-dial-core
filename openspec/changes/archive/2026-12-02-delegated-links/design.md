# Design

## Context

A router in decision mode answers a list of candidates, and Core serves the first usable one in the router's own
pass, as if the client had called it. An application and a router in proxy mode receive a per-request key and call
Core back with it; the key names the deployment Core issued it to. In both cases Core checks the deployment that is
reached against the caller's own roles and, for a per-request key, against its `accessibleByPerRequestKey`. An alias
is different: it grants its target, and the key it mints for the target pass holds `READ` on the target's url, which
is the right to call it. Over a router this grant stops at the router's decision, and an alias named as a candidate
is checked by its `userRoles` twice: when Core finds it and when Core resolves its target. The key of an alias's
target also names the alias: the limits of the target use the caller's roles that the alias admits, and a router behind the alias
answers under the alias's name; every key also names the deployment the client called first. A stored response
remembers the deployment that created it and the name the router was called by, and each later request for it looks
that deployment up again with the caller's key. Core has one shape for a declared link, the resource dependency: an
application's entry is a request, granted within the caller's own reach after an admin's consent, and an alias's
target is a one-entry list of it, granted by the alias's own authority.

## Decisions

Each decision has the same shape: the rule, why, the details, and the alternatives that were rejected.

### D1. Every rule is stated for one hop, so Core serves a chain of any shape hop by hop

**Rule.** No rule reads the shape of the chain. Everything a hop needs is in its pass or in the incoming key.

**Why.** The chain that motivates this change is an alias, a router in decision mode, a second alias and a model.
Other chains are as likely: an application in front of a routed name, an application that calls another
application, a router that an application calls.

**Terms used in this document**

| Term | Meaning |
|---|---|
| Holder | A router, or an application of the config file or the platform bucket, that declares delegated links. |
| Link | A delegated link: an entry of `resourceDependencies` with `delegate: true`. It names one deployment the holder may reach. |
| Admits | A deployment admits a caller when the caller may call it by their own rights: one of the caller's roles is in its `userRoles`, or it has no `userRoles`. An empty list admits nobody. An alias without `userRoles` admits whoever may use its target. |
| Hidden deployment | A deployment that does not admit the caller. The caller gets `403` when calling it directly. A deployment that admits the caller is open. |
| Grant | The right to call one deployment, for one request. An alias grants its target. A holder grants a deployment it has a link to. |
| Granted deployment | A deployment Core serves by a grant in this request. |
| Pass | One run of a request through Core. A chain of deployments is a chain of passes, but a router in decision mode serves its candidate in its own pass. |
| Candidate | A deployment that a router in decision mode names for a request. |
| Key | The per-request key Core mints in a pass and sends on with the request. |
| The key's holder | The deployment a key was issued to. The key names it in `sourceDeployment`. It can be any deployment, not only a holder of links. The key of a config route names the route there, so a name that a config route also has is never taken as a deployment (D6, D9, D12). |
| Call back | A request that a deployment sends to Core with the key it received. |
| Decide request key | The key Core mints for the decide request it sends to a router in decision mode. |
| Alias in front | The alias whose pass called this deployment. The key names it in `aliasName`, next to the grant of the deployment. |
| Entry deployment | The deployment the client called in the request that started the chain. Every key names it in `rootDeployment`. |

**The rules in short**

1. Entry. Core checks the first deployment of a request by the caller's own rights, as today.
2. Hop. Deployment X may call or choose deployment Y when the caller could call Y themself, or X has a link to Y. An
   alias is such an X: its target works as its one link. Only X uses the links of X. A router in decision mode uses
   its links to choose candidates only. An application and a proxy router use theirs to call (D4, D5, D6).
3. Key. The key Core mints while it serves a granted Y holds one grant and no more: of Y, or of the target of Y
   when Y is an alias (D7).
4. Limits. Core finds the roles for the limits of Y as today. When that finds none of the caller's roles and Y is
   granted, as for a hidden deployment, the roles are the caller's roles in the `userRoles` of the entry
   deployment (D8).
5. Name. A router answers under the name it was called by: its own name, or the name of the alias in front, as
   today (D8, D9).
6. Stored responses. A stored response of a granted candidate opens when a call of the name it was created through
   would pass now (D9). Core's own poll of a background response is the exception: it reaches an alias, and a
   router behind it, with the key of that alias's pass, whatever the caller may call by then (D12).

**Example**

```
alias front  -> application app    userRoles: ["basic"]
application app                     link to aliases/platform/strong
alias strong -> router r            userRoles: []
router r (decision mode)            userRoles: [], link to aliases/platform/opus
alias opus   -> model m             userRoles: []
model m                             userRoles: []
```

A caller with the role `basic` calls `front`. While `app` serves the call, it sends a chat completion to `strong`
with the key it received. The router answers `{"candidates": ["opus"]}`.

| Hop | Why Core allows it | What the pass of the called deployment gets |
|---|---|---|
| caller to `front` | the caller's role `basic` (rule 1) | the caller's own credentials |
| `front` to `app` | the alias `front` grants its target | a key with `READ` on `app`, `aliasName` `front`, `rootDeployment` `front` |
| `app` to `strong` | the link of `app` to `strong` (D6) | the key of `app`; the pass holds the grant of `strong` |
| `strong` to `r` | the alias `strong` grants its target | a key with `READ` on `r`, `aliasName` `strong`, `rootDeployment` `front` |
| `r` to `opus` | the link of `r` to `opus` (D5) | the same key; the pass holds the grant of `opus` |
| `opus` to `m` | the alias `opus` grants its target | a key with `READ` on `m`, `aliasName` `opus`, `rootDeployment` `front` |

The results:

- The answer `app` receives has `"model": "strong"`: `r` answers under the name of the alias in front of it.
- The limits of `m`: the alias in front, `opus`, admits none of the caller's roles. So Core takes the roles the entry
  deployment `front` admits: `basic` (D8).
- The same caller gets `403` from `strong`, `r`, `opus` and `m` directly.

**Rejected: rules for the chain of an alias, a router, a second alias and a model** - an application in front of a
routed alias, and a router that an application calls through a link, would each need a case of their own or stay
without a grant.

### D2. A holder declares what it may reach as delegated links in `resourceDependencies`

**Rule.** A router gets the `resourceDependencies` section an application has, with entries of the same shape. Each
entry says what it is with `delegate: true`: a router holds links only, and an application holds links next to its
other entries.

**Why.**

- The design of the delegated link makes the alias the first deployment with a delegated link and names the router as the next. The
  link of an alias names one target. The links of another holder name the deployments it chooses among or calls.
- A link is a right the holder gives its callers by its own authority. It is not a request bounded by the caller's
  reach, as the other entries of an application are.
- One section and one entry shape serve the validator and the documentation. A folder can join later as one more
  form of the target.

**Rejected: a plain list of names in the router's `decision` object** - shorter to write, but a second way to
declare reach next to the one Core has. An application would need a third, and a folder target would need each
translated.
**Rejected: `access: ["execute"]`, as the design of the delegated link writes it** - Core has no such access type.
alias-grant-as-shared-resource decided that `READ` stands for the right to call, and the grant is baked as `READ`.
**Rejected: `delegate` implied by where the entry stands** - an application holds requests and links in one section,
so the entry has to say which it is.
**Rejected: the links on each alias in front of the router** - what a router chooses for the callers of one alias is
the router's own configuration. It changes without a change of Core's config, and a copy per alias in Core would
have to follow it. A router called directly would grant nothing.
**Rejected: a folder or a name pattern as the target** - config deployments have no folders, and a pattern grants
deployments that are added later and that nobody reviewed.
**Rejected: a flag that grants everything a holder reaches** - every deployment of the config would be reachable
through one router or application.

### D3. Who may hold a link is decided by who can write the holder, not by the kind of holder

**Rule.** A holder is a deployment that only an admin can write: a router, or an application of the config file or
of the platform bucket. An application of another bucket is refused with a link, an admin's write included.

**Why.**

- A link gives the holder's callers a right they do not have, so whoever writes it must have that right to give.
- The design of the delegated link gates the field by the authority of the creator and starts with admins only.
- The admin who writes the holder is the consent, as the `target` of an alias is.
- In another bucket the owner, or a later publication, can change what the application does while the link stays.

**Rejected: routers only** - a rule by the kind of object, where the design has a rule by authority. An application
that calls a model its users may not call needs the same link.
**Rejected: any application, the link taking effect with the admin consent** - the approval covers requests within
the caller's own reach, and a non-admin write keeps it when only display fields change. A link would need its own
approval, tied to everything the application does, and a way for the target's owner to revoke it.
**Rejected: interceptors and toolsets as holders** - no section on them today and no call that needs it.

### D4. A link adds a right and does not close what a holder may reach

**Rule.**

- A deployment without a link is checked as today: a candidate of a router, and a deployment an application calls.
- A deployment with a link is granted whether or not the caller may call it. Core does not read the caller's roles
  on it.
- A holder without links does not change. One holder can reach both open and linked deployments.

**Why.** A link is a statement about one deployment. A holder often reaches open deployments too, and its first
link must not break the calls that work today.

**Rejected: with links declared, refuse everything without one** - the design of the delegated link refuses a choice
outside the declared links, at the router's call back to Core, where every choice is lent. Here a holder may also
reach open deployments, and nothing is granted outside the links either way. Once everything behind a holder is
hidden from callers, the two rules give the same answers.
**Rejected: grant only when the caller's own rights fail** - one more case to state and test for the same answers.
The key of the same deployment would also hold the grant for one caller and not for another.

### D5. For a decision router the grant is a fact of the pass that serves the candidate; an alias's grant of the router still stops at the decision

**Rule.** A router in decision mode grants a candidate when it has a link to it. The grant belongs to the pass that
serves the candidate: the pass holds the name of the deployment it was granted.

**Why.** The candidate is served in the pass that decided. Nothing is taken from the incoming key: each hop grants
by its own declaration.

**Details.**

- `DeploymentService.isGranted` answers true for the pass's grant, next to the key's `READ` entry. So a granted
  candidate passes the two checks that read it: the roles when the candidate is found, and
  `accessibleByPerRequestKey`.
- An alias candidate has one more check, made when its target is resolved. It does not read a grant today, and
  this change makes it read the pass's grant (Code map).
- That check reads the alias's `userRoles`. For an alias without them it reads what the alias takes from its
  target: the target's roles, or the caller's read access to a resource target. A granted alias passes all of it, as
  an alias whose `userRoles` admit the caller does.
- A granted alias passes that check by the pass's grant only. A `READ` entry on an alias's url in the key does not
  open it, as today, because the per-request permission API can write such an entry for a stored alias.
- The grant moves with the candidate walk: the next candidate is granted only if the router has a link to it too.

**Rejected: adding the candidate's `READ` entry to the incoming key** - that key is the caller's, or the alias pass's
own record shared in process, and a root request has no per-request key.
**Rejected: carrying the alias's grant past the decision** - the alias grants one target, the router. What the router
may choose is the router's to declare.

### D6. For an application and a proxy router Core reads the holder's links when the holder's request arrives, for the deployment that request names

**Rule.** When a request arrives with a per-request key, Core looks at the key's holder. If it is a holder with a
link to the deployment the request is for, the pass is granted that deployment, as in D5 and through the same
field of the pass.

**Why.** An application and a router in proxy mode choose by calling, so Core learns the target only when the
request arrives. The key already names the deployment it was issued to. The design of the delegated link has Core check the choice
against the declared links when the holder calls back; this is that check.

**Details.**

- Which requests. A call of the deployment, a feature request for it, a request for a stored response it created
  (read, cancel, delete), and a request for one of its views. Core reads the links for these requests only.
- The views. Its description, limits and usage under `/v1/deployments/<name>`, and its single-item endpoint:
  `/openai/models/<name>`, `/openai/deployments/<name>`, `/openai/applications/<name>`, `/v1/routers/<name>` or
  `/anthropic/v1/models/<name>`. A single-item endpoint describes the same deployment in another shape, so one
  rule covers both. A name of another type is answered as today (`404`). A listing never shows a deployment
  because of a link.
- Every other request that looks a deployment up keeps checking the caller's own rights. This holds also where
  the key of an alias's target is honoured today.
  - The MCP endpoint and the MCP resources of an application. A link could cover them later, together with
    toolsets as targets of a link (D10).
  - The routes of an application. A link could cover them later. They need rules of their own first: for a
    route that has its own `userRoles`, and for the limits of a route.
  - A sign-in. A toolset sign-in has no linked target: a link grants no toolset and no alias of type toolset
    (D10). The requests for an external service of an application check the caller's rights on the application.
  - The consent requests (Risks).
- Which deployment. The one the request names, or for a stored response the one that created it, and no other.
  When the request names a router in decision mode, the router's candidates are granted by the router's own links
  (D5). The holder's links are not read for them.
- Which holders. Core looks the key's holder up among the applications and the proxy routers of the config. A router in
  decision mode is not a holder here, whatever key Core issued to it: a decide request key, or the key of a feature
  request forwarded to it. Its links grant candidates.
- Nothing is added to the holder's key. Core reads the links as they are at that moment, so a link that is removed
  stops granting on the next request.
- Only an entry that passes the link rules counts (D10).
- Routes. The key of a config route names the route as its holder. Routes do not share the
  namespace of deployments, and nothing in a key tells a route's key from a deployment's. So a holder whose name a
  config route also has grants nothing, to the route's upstream and to itself. Core logs a warning for such a pair
  when the config is loaded or rebuilt. The key of an application's own
  route names the application, so the upstream of that route acts for the application.

**Rejected: the link as a right to call only** - the holder's origin asks for the deployment's description, limits
and feature endpoints with the same key, and the grant of an alias's target covers those too.
**Rejected: the single-item endpoints left on the caller's roles** - the same key would get `200` from
`/v1/deployments/<name>` and `403` from `/openai/models/<name>` for one deployment.
**Rejected: reading the holder's links for every deployment a pass looks up** - a router that the application calls
would then serve a candidate by the application's links, which the router does not grant.
**Rejected: baking `READ` on every linked deployment into the holder's key when the holder is called, as an
application's requests are** - the key would carry the holder's whole reach for a call that uses one deployment,
which the design of the delegated link warns against. A removed link would also grant until the key ends.
**Rejected: the same rule for a decide request key** - a decision router does not serve the request, and a key that
reaches every candidate before the choice is made is what D5 avoids.
**Rejected: a mark in the key of a config route, so that a holder with the route's name keeps its links** - it
needs a new key field, which a Core of an earlier version cannot read in a stored key. The clash is a mistake in
the config, and the warning names it.

### D7. The key of what serves a granted deployment holds the grant, as the key of an alias's target does

**Rule.** A key that a pass mints for the origin or the interceptors of the deployment it was granted (D5, D6) gets
`READ` on that deployment's url. This is the record alias-grant-as-shared-resource gave this right. Only the one
deployment is in the key, never the holder's whole reach.

**Why.** The interceptors in front of a granted deployment, and its call backs such as a translator's, call Core for
it with a key Core minted. Without the grant in that key they get `403`.

**Details.**

- It holds for the deciding pass, for the pass of a holder's call back, and for the pass of a stored response
  request (D9), which goes through the deployment's interceptors too.
- From there the existing rule applies unchanged: the grant goes on for the deployment a pass acts for, and for no
  other.
- A key that holds a link's grant names no alias: a link has no alias in front (D8).
- A granted alias mints the grant of its target and names itself in that key, as any alias pass does.
- A decide request key, the first or a later one, never gets a candidate's grant. It may hold the grant of the
  router itself. Behind an alias it keeps that grant and the alias's name, as today. For a router that a holder's
  link granted, it holds the grant of that router in the same way.

**Rejected: reading the right from the execution path (the holder just before the deployment)** - a path is not a
right: every pass below the deployment would pass too.

### D8. The limits of a granted deployment that admits none of the caller's roles follow the entry deployment

**Rule.**

1. Core finds the roles of a deployment's limits as today: by the alias in front of it, or else by its own
   `userRoles`.
2. When that finds none of the caller's roles and the deployment is granted, by a key or by a link, Core takes the
   roles the caller entered the request with: the caller's roles in the `userRoles` of the entry deployment.
3. An entry deployment that is an alias without `userRoles` counts as its target, as it does when Core decides who
   may call it.
4. All the caller's roles count when there are no `userRoles` to read, or the entry deployment is not found.

**Why.** Behind a link, step 1 can find none of the caller's roles: a hidden deployment admits none, and neither
does a hidden alias in front of its target. The key carries the name of the entry deployment since
analytics-root-deployment, and a root request knows it itself.

**Details.**

- A deployment that is not granted is reached by the caller's own roles, and its own rule applies as today.
- When the entry deployment admits none of the caller's roles either, the `default` role's limits apply, as today.
- A failed read of the entry deployment (a stored alias, or its target) fails the call. All the caller's roles would
  loosen the limits on a storage error.
  That happens only when its `userRoles` change while the request runs, or when a route shares its name.
- The alias in front of a deployment is the alias the key names when that key itself holds the deployment's grant:
  an alias pass wrote both. A link names no alias.
- So the alias in front of a holder is not read for what the holder reaches. A key that holds a link's grant names
  no alias (D7). Every alias pass writes its own name, behind a link as anywhere else.
- So a router behind a linked alias answers under that alias's name, and its stored response is read back by it, as
  router-deployment states for any alias.

**Rejected: the alias the holder was called through, named in the key of a granted alias's target in place of that
alias** - the key has one alias name, which a router answers under and a stored response is read back by. A router
behind a linked alias would answer under the wrong name, so a link to an alias over a router would have to grant
nothing. The same would hold for anything else that answers under the alias's name.
**Rejected: a second alias name in the key, one for the answer and one for the limits** - the key already carries
the name of the entry deployment, and a Core of an earlier version refuses a stored key with a field it does not
know.
**Rejected: the nearest name on the execution path that admits the caller** - exact where an open application calls
an alias on the way to a hidden deployment (see Risks), at the price of a lookup per name of the path.
alias-grant-as-shared-resource rejected reading an alias from the path.
**Rejected: all the caller's roles in every case** - a role outside the audience of the name the caller came
through would widen or narrow the limits, which alias-grant-as-shared-resource removed for an alias's target.
**Rejected: all the caller's roles when the entry deployment is an alias without `userRoles`** - such an alias is
open to the audience of its target only. A caller would get the limits of a role outside that audience by choosing
the alias as the entry.
**Rejected: the `default` role's limits, which today's rule gives** - hiding a model would switch its role limits
off.

### D9. A stored response of a granted candidate is opened when a call of the name it was created through would pass now

**Rule.** For a request for such a response Core finds the router behind the stored name and checks two things.

1. The request reaches the router as a call would. One of these holds: the caller's own roles admit the stored
   name; a link of the key's holder grants it (D6); or the stored name is an alias and the key was issued to a
   pass of that alias. Core reached that pass by a call the alias allowed, by a delegated link (D6), or with its
   own poll (D12). A name that a config route also has does not count as the key's holder.
2. The router still has a link to the deployment that created the response.

The pass is then granted that deployment, as in D5.

**Why.** The response mapping already holds the name the router was called by: the alias in front of it, or the
router itself. So Core can repeat the check of the call, with the router's declaration as it is then.

**Details.**

- The lookup only adds the grant. The request is checked as today, by the caller's own rights on the deployment,
  when the stored name is gone or has no router behind it, when the router is not reached this way, or when it has
  no link to the deployment.
- Nothing about the grant is stored.
- A key that only holds the router's grant does not count. A decide request key and the key of an interceptor in
  front of the router hold that grant too. Such a key gets nothing beyond what the caller's own right on the
  stored name gives: it carries the caller's roles, as every per-request key does. So the check of the stored
  name reads the caller's roles only. It does not read the key's `READ` entry, which a call of the router passes
  by.
- A response created behind the candidate's own interceptors is saved by another pass, which does not know the
  router. It stays closed.
- A response an application created through a link to a model, or to an alias over a model, needs none of this: the
  application asks for it with its own key, and D6 grants the deployment again.

**Rejected: only the caller's own right to call the name** - a router that is linked, or behind a linked alias,
would serve a call and refuse the read back of the response it created.
**Rejected: any key that holds the router's grant** - a decide request key and the key of an interceptor in front
of the router hold it, and would read the stored responses of the router's hidden candidates also when the caller
may not call the stored name.
**Rejected: a `granted` flag in the mapping** - a stored right that outlives the declaration: dropping a link would
not close the responses created through it.
**Rejected: leaving these requests `403`** - hiding a model would break the read back of every response created
through the router, a background job's included.

### D10. A link targets a config model, application, router or alias, or a stored alias, by url, and Core does not check that the target exists

**Rule.**

- A config deployment is addressed as `<type>/platform/<name>`, whether it comes from the config file or the
  platform bucket. So a config alias is `aliases/platform/<name>` and a router is `routers/platform/<name>`.
- A stored alias is addressed by its own url, `aliases/public/<name>`.
- The url is the encoded one, as in the key's entry: a name with a character that needs encoding is written
  encoded.
- A link must target one of these urls, ask for `read` only and not set `required`.
- Core does not check that the target exists. A link whose target is missing grants nothing.

**Why.**

- `<type>/platform/<name>` is the url alias-grant-as-shared-resource gave the grant of a config deployment.
- A link is not resolved when the holder is called, so `required` would do nothing.
- A target may be added later.

**Details: what a link may name.**

- An alias, which an alias's own `target` may not name. A holder chooses among names, and a name it is given is
  often an alias.
- A router, or an alias over a router. An application and a proxy router call a router as they call a model, and
  the router then grants its candidates by its own links (D6).
- For a router in decision mode a link to a router, or to an alias over one, does nothing: such a candidate is
  refused, and that rule stays.
- A link to an alias of type toolset grants nothing, as a toolset is not a target. Core finds that when the link is
  used, because an alias can be retargeted after the holder is written.

**Details: how a link is checked.**

- The entry keeps the shape rules of an application's other entries (kind, link id, a target url, access), except
  the one on declarable target types: a link has the targets named above.
- A router's entries are checked wherever a router is validated: at the config load and on every write. An
  application's entries are checked on every write and in the admin manifest API, as its other entries are.
- An entry with `delegate: true` is never a request, whether or not it passes these rules, and it grants only when
  it does. A link of a config-file application that breaks them is not refused and grants nothing.
- Core finds holders in the config only, so a link that reached an application of another bucket grants nothing
  either.

**Rejected: no router, and no alias over a router, as the target** - an application in front of a routed name is as
usual a chain as a router in front of models, and D8 leaves no reason to refuse it.
**Rejected: rejecting unknown targets when the holder is loaded or written** - the validation of a holder sees that
holder only, and an alias whose target is missing is accepted the same way.
**Rejected: an application or toolset resource of a bucket as the target** - the read check of a resource runs in
more places than the lookup (the auto-share step of an interceptor chain), and a resource is named in two forms,
encoded and decoded.
**Rejected: a file, a prompt or another resource as the target** - it would let an application reach data its
callers cannot, which is a different right from calling a deployment and has its own open questions.

### D11. Delegated links stay out of the admin consent and of the user consent document

**Rule.** The approval's list, the consent status and the user consent document count the entries without
`delegate: true` only. An admin's write that leaves an application with links only withdraws its approval, as a
write that removes the list does.

**Why.**

- An approval is of an application's requests: its list has to equal the declared entries. A link is not a request
  and needs no approval (D3).
- If a write that leaves links only kept the approval, the approval would come back unreviewed when the requests
  do.

**Rejected: counting the links in the approval** - adding a link would void the approval of the application's
requests, and an application with links only would need an approval that approves nothing.

### D12. Core's own request for a stored response reaches an alias by the key Core issued to that alias's pass

**Rule.** A request for a stored response is granted the alias that created the response, when the request's key
was issued to a pass of that alias.

**Why.**

- Core follows a background response with the key of the pass that started it.
- The pass of an alias mints that key for its target pass. The key names the alias as its holder and grants the
  target only.
- When the alias was reached by a link, neither the caller's roles nor that key open the alias again. Core's poll
  would be refused, and the job's rows would be written without the result and its usage.

**Details.**

- Core sends that key to itself only: to the target pass, and with its polls. So the rule opens nothing to a holder
  or to an origin.
- A name a config route also has does not count, as in D6.
- The rule holds for every alias, linked or not. So Core's poll also goes on when an alias stops admitting the
  caller while the job runs. Today that poll is refused.
- The pass that the poll opens mints a key issued to a pass of the alias. So the poll also passes a router behind
  the alias, by the third case of D9.
- Core compares the two names first and reads nothing for it. The alias is then looked up once, as on a call.
- The grant is the pass's grant of D5. The request goes on as a call of the alias does, and the alias grants its
  target for the next pass.
- The rule does not read the link the alias was reached by. So dropping that link does not stop a job that is
  running. A router's link further down is still read (D9).

**Rejected: the alias's own grant in the key its pass mints** - the check made when an alias's target is resolved
would have to honour an entry of the key, which the per-request permission API can write for a stored alias (D5).
**Rejected: the same rule for every deployment** - a model or an application that was granted already has its
grant in the key Core mints for its origin (D7), and that key leaves Core.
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
| A feature request for a linked deployment, or a request for a stored response it created, with the holder's key | `403` | answered | resource-dependencies "Call through a delegated link" |
| A view of a linked deployment with the holder's key: its description, limits or usage under `/v1/deployments/<name>`, or its single-item endpoint (`/openai/models/<name>`, `/openai/deployments/<name>`, `/openai/applications/<name>`, `/v1/routers/<name>`, `/anthropic/v1/models/<name>`) | `403` | answered | resource-dependencies "Views of a linked deployment" |
| A listing asked for with the holder's key | without the linked deployments the caller may not call | unchanged | the same |
| A linked deployment closed to per-request keys, reached through the holder | skipped as `forbidden`, or `403` | served | router-deployment "Granted candidates", resource-dependencies "Call through a delegated link" |
| A linked alias whose `userRoles` do not admit the caller | skipped as `forbidden`, or `403` | served; it grants its target | the same two |
| A linked alias without `userRoles` whose target the caller may not use | skipped (`forbidden` for a config target, `unavailable` for a resource target the caller cannot read), or `403` | served; it grants its target | the same two |
| A linked router, or a linked alias over a router, that an application or a proxy router calls | `403` | the router decides, answers under its own name or the alias's, and grants its candidates by its own links | resource-dependencies "Links to routers and aliases" |
| Key for the origin or the interceptors of a granted deployment | no grant of the deployment, no `aliasName` | `READ` on the url, no `aliasName` | router-deployment "Grant of a candidate in the per-request key" |
| Limits of a granted deployment that admits none of the caller's roles, itself or by the alias in front of it | not reached: `403` | the caller's roles in the `userRoles` of the deployment the client called, an alias without `userRoles` counting as its target; all the caller's roles when there are none | resource-dependencies "Limits of a granted deployment", router-deployment "Limits of a granted candidate" |
| Core's poll of a background response that a pass of a linked alias started | not reached | answered: a key Core issued to a pass of that alias reaches the alias | resource-dependencies "Background response behind a delegated link" |
| Core's poll of a background response behind an alias that stops admitting the caller while the job runs | refused: the job's rows are written without the result and its usage | answered, by the same rule | the same |
| Limits of an alias's target that admits none of the caller's roles, after the alias is deleted while the call runs | the `default` role's | the fallback above: the roles the entry deployment admits, or all the caller's roles when the deleted alias was the entry | resource-dependencies "Limits of a granted deployment" |
| Limits of a linked deployment that admits one of the caller's roles | its own rule | unchanged | resource-dependencies "Limits of a granted deployment" |
| Requests for a stored response of a granted candidate | `403` for a caller without rights on the candidate | served while the router is reached as a call reaches it and has the link | router-deployment "Stored response of a granted candidate" |
| A request for a stored response whose deployment the caller may not call and no link grants | `500` `Failed to process response operation`; Core's poll of a background response retried it up to 10 times | `403`; Core's poll gives up at once, as on any `403` | router-deployment "Stored response of a granted candidate" |
| A request to a route of an application the caller may not call | `500` `Error occurred on processing route request` | `403` | resource-dependencies "Call through a delegated link" ("Requests a link does not cover") |
| A deployment without a link, a holder without links | - | unchanged | - |

## Effect per request

| What | Today | After | How it is measured |
|---|---|---|---|
| Core passes, body copies and parses | as many as the chain has hops | unchanged | the request counts the `RouterDecisionApiTest` cases assert |
| Redis and blob calls of a request that uses no link | - | unchanged: the new lookups are in the config, which is in memory (the router's link urls per candidate, the holder and its link urls on a request with a per-request key, the router and the alias in front of it on a request for a stored response) | rests on the code |
| Redis and blob calls of a pass that serves a granted deployment which admits none of the caller's roles | not reached | none when the deployment the client called is of the config; one read of the alias when it is a stored alias, as the alias a key names is read today, and one of its target when that alias has no `userRoles` and targets a resource | `DeploymentServiceTest`: the lookup runs in this case only |

## Risks / Trade-offs

- **The holder's choice is trusted.** Any caller of a router or an application, or of an alias over it, can be
  served by any linked deployment when the holder chooses or calls it. A caller can steer a router that reads
  request headers, because a client's value wins over the `defaultHeaders` of the router and of an alias. A caller
  can also steer an application that follows what the request says. Where the choice must depend on who calls, the
  holder must take that from something the caller cannot set, or each audience needs a holder of its own with its
  own links.
- **A key acts for its holder.** A per-request key acts for the holder it was issued to. Core sends that key to the
  holder's origin, to its feature endpoints, to the upstreams of its routes, to its translator and to its MCP
  endpoint. Each of them, and whoever they hand the key to, reaches the holder's links for as long as the key
  lives: the request, or a background job the holder started.
- **A route with the name of a deployment.** A route with the name of a holder switches the holder's links off at
  a call back (D6). Core logs a warning for it when the config is loaded or rebuilt; the `403` itself does not
  name the cause. A route with the name of an alias switches D12 and the third case of
  D9 off for that alias, and no warning reports it: Core's poll of its background response is then refused when
  the caller's own roles do not admit the alias. A request that started at a route takes, for the limits of D8,
  the `userRoles` of a deployment that has the route's name, when there is one.
- **Limits follow the entry deployment, not the last name the caller could call on the way (D8).** A caller calls
  an application that is open to more roles than an alias, and reaches a hidden model through that alias. The
  caller gets the limits of the roles the application admits. A direct call of the alias gives those of the
  alias's audience.
- **A link that is never used.** A link of a router in decision mode to a router, or to an alias over one, is
  accepted and never used: such a candidate is refused with `502`, as today (D10).
- **Closing a deployment to callers rests on its `userRoles`.** A `READ` entry on a config deployment's url in a
  key passes them, whoever wrote it. The per-request permission API writes such entries for a resource the caller
  can read, and it refuses urls of the platform bucket. So only Core writes one for a config deployment or a
  platform alias. For a stored alias the API can write one, and the check made when the alias's target is resolved
  keeps the alias closed. That check must go on ignoring the key's entry (D5).
- **The key of an alias's pass must stay inside Core.** That key reaches the alias again for a stored response
  request (D12). This is safe only while the key stays inside Core: a change that hands the key of an alias's pass
  to an origin or an interceptor would open the alias to it.
- **A deployment closed to per-request keys.** When a holder has a link to it, it is served to every application
  that calls the holder with a caller's key. To keep applications out, the holder itself has to be closed to them.
- **A granted alias without `userRoles`.** It is served whatever its target lets the caller do, a resource the
  caller cannot read included: the alias then grants `READ` on it for the call. Both the link and the alias's
  `target` are written by an admin.
- **Two places name the same deployments.** A router's links and the router service's own configuration name the
  same deployments. A missing link shows only as a candidate skipped with `forbidden` in the decision record, and
  the next candidate serves.
- **The section is long.** It has one entry per deployment the holder may reach, until a folder can be a target.
  An application's section keeps its cap of 100 entries, links included, and a router's section has the same cap.
- **A broken link is not reported.** A link of a config-file application that breaks the entry rules grants nothing
  (D10).
- **Consent.** A deployment that asks for the user's consent cannot be served as a hidden deployment: the consent
  requests check the caller's own rights on it. For the same reason a holder must not list a hidden deployment in
  its `dependencies`: the holder's own consent document then answers `403`.
- **Dropping a link.** It closes the stored responses created through a router with it (D9), and a granted
  candidate with interceptors of its own never opens them. A background job that is running when a router's link
  is dropped may end early: the polls of the passes in front of the router are refused there, and their rows are
  written without the result and its usage. The pass that served the candidate keeps its key and ends as usual.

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
  must not hold a link to the declarable types: a link's targets are those of D10. `ApplicationService.java` compares a
  non-admin's section with the stored one, as before. Docs `docs/dynamic-settings/routers.md` and
  `docs/dynamic-settings/applications.md`; `docs/open_api_core.yaml` is generated from the entities by the
  `generate_openai_spec` job of the PR.
- Consent (D11): one view of an application's entries without the links, for `AdminConsentService.java`,
  `ConsentService.java:resourceEntriesOf` and `ResolveResourceDependenciesFn.java:apply`, which must not resolve a
  link as a request, and for `ApplicationService.java:declaresDependencies` and its copy in
  `ExternalServiceService.java`, which decide whether a write withdraws the approval.
- The pass's grant: a field of `ProxyContext.java`. For a decision router it is set for the current candidate where
  the four deciding controllers serve it (`ChatCompletionsController.java:serveCandidate`,
  `ResponsesController.java:serveCandidate`, `MessagesBaseController.java:serveCandidate`,
  `DeploymentPostController.java:handleDeployment`) from `RouterDecision.java:current` and the router's links, and by
  `ResponseItemController.java:loadMapping` (D9). For a holder's request (D6) the same field is set before the
  lookup, only while the pass has no decision, so that a router's candidates are not granted by it: by
  `DeploymentService.java:findCallableDeployment`, which the calls, the feature requests
  (`DeploymentFeatureController.java`) and the stored response requests go through, and by the views of D6:
  `DeploymentController.java:getDeploymentInfo`, `LimitController.java` and the single-item endpoints
  `ModelController.java:getModel`, `DeploymentController.java:getDeployment`,
  `AnthropicModelController.java:getModel`, `RouterController.java:getRouter` and
  `ApplicationController.java:getApplication`. The first four do not go through `findDeployment`: they check the
  caller's roles themselves, and each has to accept the pass's grant next to that check, for a deployment and
  for an alias (`DeploymentService.java:findAliasView`, `RouterController.java:getRouterAlias`). The lookup of
  the holder's links reads the config only, so it adds no storage read to them. The listings of the same
  controllers are not changed. `McpProxyController.java` also goes through
  `findCallableDeployment` and must not get the grant: the MCP endpoint keeps checking the caller (D6). It is not
  set inside
  `DeploymentService.java:findDeployment`: that method also serves
  `ApplicationRouteController.java:getRoutes`, `McpResourceController.java`, `ResourceCredentialsController.java`,
  `ConsentService.java`, `AdminConsentService.java`, `ToolSetController.java`, `ToolSetToolsController.java` and
  `ResourceController.java:validateCustomApplication`, which must not get the grant. One other caller of it runs
  inside a pass that already holds the grant and relies on `isGranted` reading the pass's grant:
  `ApplyDefaultDeploymentSettingsFn.java`, at the first interceptor hop of a granted deployment. The key's holder is `ApiKeyData.java:sourceDeployment`, looked up among the applications
  and the proxy routers of the config, and skipped when a route of the config has that name. The warning for a
  config route with the name of a holder is logged at the end of `ConfigPostProcessor.java:processSemantic`, which
  runs on the file load and on each rebuild of the merged config; a single write through the API is reported at
  the next rebuild. A holder's links are
  its entries that pass the link rules (D10), without a link to an alias of type toolset
  (`Alias.java:getEffectivePresentation`). The lookup only sets the field and never clears it, so the grant of a
  stored response request (D9) stays. A deployment is matched by its url:
  `DeploymentGrants.java:urlOf` for a config deployment, the name itself for a stored alias, whose name holds only
  letters, digits, `.`, `_` and `-`. `DeploymentService.java:isGranted` is what `DeploymentService.java:findDeployment`,
  `findStoredAlias` and the `accessibleByPerRequestKey` checks already call
  (`ChatCompletionsController.java:setupDeployment`, `ResponsesController.java`, `MessagesBaseController.java`,
  `DeploymentPostController.java:handleDeployment`). One check does not read a grant today:
  `AliasService.java:hasAccess` behind `AliasService.java:resolveUsableTarget`. A granted alias passes it whole, the
  read access to a resource target included, by the pass's grant only and never by the key's entry (D5):
  `DeploymentService.java:findStoredAlias` already lets a key with `READ` on a stored alias's url through, and this
  check is what keeps that alias closed. `AliasService.java:toView` checks the caller's access to a resource
  target of an alias without `userRoles`, for a view of the alias. A granted alias passes that check in the same
  way. `DeploymentPostController.java:handleDeployment` is the only path of embeddings and re-enters
  itself per candidate, so the grant is set there per candidate too. Two callers of `isGranted` ask a narrower
  question, whether the alias the key names stands in front of the deployment, and have to read the key's entry
  alone (`DeploymentGrants.java:isGranted`), not the pass's grant: `RouterDecisionFlow.java:aliasCalled` and
  `DeploymentService.java:findCallingAlias`. Otherwise a router that an application reaches through a link would
  answer under the alias in front of the application (D8).
- Key: `ApiKeyData.java:initFromContext` (the alias pass branch and the carry branch, which a decision stops today),
  `ApiKeyData.java:grant`, `DeploymentGrants.java:urlOf`: the new branch reads the pass's grant, not the decision, so
  it also serves a call back and a stored response request, whose interceptor hop starts in
  `ResponseItemController.java:dispatch`. It does not run in an alias pass, so an alias pass, granted or not, mints
  the grant of its target only and never one of the alias itself (D7, D12). It is not an `else if` after the carry
  branch either: the outer condition of that branch also holds for a holder's call back and for a stored response
  request, whose key does not hold the grant. The new branch runs whenever the pass's grant names the deployment
  the key is minted for. It sets no `aliasName`; the alias pass branch and the carry branch keep writing it as
  they do. `ApiKeyData.java:resolveRootDeployment` already puts the name the client called into every
  key. The key of a candidate's interceptors is minted in
  `BaseInterceptorController.java:handle`, after `RouterDecisionFlow.java:handOffToInterceptors` or, on deployments
  POST, after `DeploymentPostController.java:handleDeployment` closed the decision itself.
  `RouterDecisionFlow.java:mintDecideKey` and `mintKeyLike` stay as they are. The new branch grants only the
  deployment the key is minted for, when the pass's grant names it. A decide request key is minted for the router,
  so it never takes a candidate's grant; it takes the router's own when a holder's link granted the router (D6 sets
  it before the decision), as it keeps an alias's grant of the router today (D7). D6 skips a holder that is a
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
  alias, today too; for a granted deployment the same lookup of the entry deployment is made there. So the two views
  report the limits a call is checked against for a deployment a link grants, which has no alias in front. For the
  key of an alias's target they still leave the alias out, as today. A calling alias that is gone since gives the deployment's own roles, as today, and
  when they leave the caller none, the same fallback. `RouterDecision.java:answerName` and
  `RouterDecisionFlow.java:aliasCalled` keep their one use, the name in the answer.
- Stored responses: `ResponseItemController.java:loadMapping`, `ReplaceResponseIdFn.java:saveIdMapping` and
  `ResponsesController.java:rewriteResponseId` (`ResponseMapping.router`, written only where the pass has the
  decision), `AliasTargets.java:isRouterPath` and `AliasTargets.java:resolve` to find the router behind an alias.
  The router is reached when the caller's roles admit the stored name (`DeploymentService.java:hasAccess`), or a
  link of the key's holder names it (D6), or the stored name is an alias, equals
  `ApiKeyData.java:sourceDeployment` of the request's key and is not the name of a config route (D9). The check
  must not go through `DeploymentService.java:findDeployment` or `isGranted`: both accept the key's `READ` entry
  on the router, which a decide request key holds, and a key that only holds the router's grant does not count.
  `BackgroundJobService.java:poll` sends the `GET` with the job's key, the one its pass minted
  (`BackgroundJobRecord.java:from`), so D9 has to hold for that key too: a `403` there makes Core give up, and the
  job's rows are written without the result and its usage. A job through a chain of aliases is one job per pass,
  each polled with its own key. The key of an alias's pass names the alias as its holder and grants the target
  only, so today its poll passes when the caller's roles admit the alias. D12 adds the case where they do not:
  in `loadMapping`, before the lookup, the pass is granted `ResponseMapping.deploymentName` when that name equals
  `ApiKeyData.java:sourceDeployment` of the request's key, is not the name of a config route and is an alias: a
  name of `Config.java:aliases`, or a url under `aliases/`. The comparison reads nothing; `findCallableDeployment`
  then reads a stored alias once, as on a call. The mapping and the key take the name from the same place, the deployment of the
  pass (`ReplaceResponseIdFn.java:saveIdMapping`, `ApiKeyData.java:initFromContext`).
  `BackgroundJobService.java:processResult` looks the deployment up in the config without an access check.
  `ResponseItemController.java:handleError` answers a refused lookup `403`: it answered `500`, because the
  permission error was not mapped, and Core's poll then kept polling instead of giving up.
- Not touched: `AutoShareDeploymentFn.java:apply` and `DeploymentService.java:toResourceDescriptor`, which check the
  read access to a resource (D10); `ConsentService.java:buildConsent`.
- Tests: `RouterDecisionApiTest` with `dial-config/router-decision.json` and `router-decision-interceptors.json`
  (`forbiddenFirstCandidateSkipped`, `decisionThroughAnAlias`, `aliasOverRouterAfterGlobalInterceptor`,
  `storedResponseThroughAnAliasReadBackNamesTheAlias`), `AliasInProcessApiTest.routerInDecisionModeBehindAnAlias`,
  `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheLending` (how a test calls Core with the key an application
  received), `ApiKeyDataTest`, `DeploymentServiceGrantTest`, `ConfigPostProcessorTest`,
  `ResourceDependencyValidatorTest`, `ResourceDependencyApiTest`, `ResourceDependencyConsentApiTest`,
  `ResolveResourceDependenciesFnTest`.
