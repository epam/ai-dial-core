# Design

## Context

When Core issues the per-request key for a call of an application, it resolves the application's list: the star and
the explicit entries are covered by an administrator's approval or the user's consent. A `required` entry that is not
covered fails the call with a plain-text `403` before the application is called, on every pass, so a dependency's
`required` star fails only when the root application calls it. The deployment consent (`features.consentRequired`)
walks the chain the application declares in `dependencies` for `GET /v1/consent/{id}`, and that walk fails the whole
document on a dependency the caller cannot see. The resource consent status in the document covers only the called
application. After this change the user's own call also checks the `required` stars of the declared chain and answers
with a code and the ids a client posts consents to:

```mermaid
sequenceDiagram
    participant U as User (Chat)
    participant C as Core
    participant A as Application
    U->>C: chat completion (user token)
    C-->>U: 403 resource_consent_required, applications [A, B]
    U->>C: GET /v1/consent/A, GET /v1/consent/B (what to show)
    U->>C: POST /v1/consent/A, POST /v1/consent/B (the star)
    U->>C: the same chat completion
    C->>A: call with a key carrying the star
```

## Decisions

### D1. The user's own call asks about the required stars of the whole declared chain
A `required` star is known before the start, so the user is asked before the start, for every application the chain
declares, in one dialog. The deployment consent asks for the declared chain before the call in the same way, and Power
Apps asks for every connection of an application at its first launch. A component the chain does not declare is not
known before the start. The walk visits each application once, so a
cycle in `dependencies` ends; an alias counts as its target. A dependency's `required` star blocks the call even when
this request would not reach that dependency, as a deployment consent of the chain does.

**Rejected: the called application's star only** - a dependency's `required` star would fail only at its own pass,
where nobody can be asked: the dependency never starts, so it never makes the access that asks during the call.

### D2. The code is answered only where a consent would fix the call
The initiator is a user's JWT with a user id (only such a token can post a consent), and for each application: the
user may call it with their own rights ("When a user's consent covers"), no other `required` entry of it is uncovered
by approval or consent, and its call carries a per-request key (not an MCP application with `forwardPerRequestKey:
false`), and it declares one star (a second star in a config file is a required failure no consent fixes). Coverage of
the other entries is read from the records already read for the star; the reach of an explicit
entry's target is checked only at its pass. A dependency that fails these conditions is not named and fails at its own
pass, as today. A `required` failure of the serving application that a consent would not fix is answered first, with
today's plain `403`, so the user is never asked about a dependency of a call that fails anyway.

**Rejected: the code on every `required` refusal** - Chat would ask in vain for an explicit entry, an API key, a hidden
application or an application without a key, and the retry would fail the same way.

### D3. Only the star is asked about
Explicit entries are consented to through the API, as in `resource-dependency-consents`: a question per URL in the chat
asks the user to judge targets they rarely recognise, while the star is one question with a plain meaning.

**Rejected: ask about every required entry** - a long list of URLs and rights in one dialog, and a second consent model
next to the star.

### D4. The refusal uses the route's own error shape, one code, and lists the ids
`403` with `Content-Type: application/json`; the OpenAI shape (`error.type` `permission_error`, `error.code`
`resource_consent_required`) on the OpenAI routes (chat completions on both paths, `/openai/deployments/{id}/…` included,
and Responses) and MCP, and the Anthropic shape (`type: error`, `error.type` `permission_error`) on Messages, both with
`applications`. Core writes its own `no_budget` refusal the same way on chat completions (`ErrorData`) and on Messages
(`AnthropicLimitResponses`), and a client SDK reads only its own shape; Responses uses the OpenAI shape, as the
OpenAI Responses API does. The code follows the OpenID Connect `consent_required` convention. `applications` holds,
for each application, the id the call reached it by (the alias the user called, the id declared in `dependencies`),
so each is one `POST /v1/consent/{id}` accepts; the document of a router or an alias the client called does not show
the application that serves the call. The message is for people and logs; clients read `applications`. The
deployments path and MCP write a refusal without its headers today, so they keep the refusal's `Content-Type`.

**Rejected: the DIAL shape on every route** - the Anthropic SDK and Claude Code would get a body they do not parse.
**Rejected: the ids only in the message** - clients would parse text.

### D5. The user's own call is told from the request and the key's own fields
The application the user calls, the target pass of the alias they call, the application pass after the interceptors
of that call, and the candidate a router in decision mode serves on the same pass all count; the initiator is a user's
JWT with a user id. A pass counts when it has no per-request key (a direct call, a router's candidate), or when the
incoming key's `executionPath` holds nothing but the forwarders of that call, in order: optionally a config router in
decision mode, optionally the alias the key names in `aliasName`, optionally exactly `interceptors[0..interceptorIndex]`
of the key while the pass serves its `initialDeployment` on its `initialDeploymentApi`; and the path does not end with a
router. Global interceptors run in front of a router (a router declares none of its own). A candidate served on the
router's pass counts when the call to the router counts: the rule is read against the router, and the alias step needs
the alias to grant the router. A candidate handed to its own interceptors or alias counts when the path before the
decision router is exactly the router's interceptor chain for the interface. A decide request's key (`[router]`), a router in proxy mode, an interceptor calling another deployment, and a key
an application minted (the application is in the path) do not count. A decide request's key that calls an alias gives the
same path as a candidate that is an alias, and counts (Risks). Every field is stored with the key, so the rule holds on every
route and over HTTP.

**Rejected: only a pass without a per-request key** - an aliased or intercepted application would keep the plain `403`.
**Rejected: `madeByAliasPass`** - set only on Responses and Messages, and kept in memory only.
**Rejected: a new flag in the key** - a stored key with an unknown field is refused by an older Core, so a rolling
upgrade would fail calls through aliases and interceptors on old pods; the existing fields give the same answer.
**Rejected: classify every path entry by the config** - aliases and interceptors may be stored, not configured; only
the router is looked up, the rest is matched against the key's own fields.

### D6. A router candidate gets the code and no fallback
The candidate is served on the router's pass with the user's token, and a consent to it fixes the call: `403`, then
`200` through the router after `POST /v1/consent/<candidate>` ("Router candidate"). The router skips a candidate only on
a refusal before the call is resolved (`setResolving(false)` comes before the list is resolved on every route); this
refusal comes after that point, as every `required` refusal does today, with no fallback to a second candidate.

**Rejected: skip to the next candidate** - changes how routers treat `required` refusals, and the user would never be
asked while the router quietly serves a worse candidate.

### D7. The chain's status is a map keyed by the id to post to, only for applications the caller may call
`dependencyResourceConsentStatus` is keyed by the id as the chain declares it, an alias's included, with the
application's name in each status; the called application and its alias target are left out. `consent` is also the
stored deployment consent, compared by its `deployments`; a status inside it would make every stored consent look
changed. An application the caller may not call is left out: Chat could not ask about it.

**Rejected: keyed by the application's name** - a dependency the user reaches through an alias would get a key whose
`POST` answers `403`.
**Rejected: a status inside `consent.deployments`** - breaks the comparison of stored deployment consents.

### D8. The check before the start skips a dependency that is gone or that the caller cannot see
A dependency `findDeployment` answers forbidden or not found, or an alias whose target is gone or not usable, is left
out of the check: the call itself reaches that member only at its own pass. The consent document keeps today's answer,
`403` or `404` as a whole. Any other failure reading a dependency (a storage error, a record that does not parse) is
not skipped: the check fails the call with `500`, as any other failure of the resolver does. The walk puts an alias's
target into its seen set, as the deployment consent walk did; both callers name an application declared both directly
and through an alias once.

**Rejected: skip in the consent document too** - changes the answer of `GET /v1/consent/{id}` (`403`/`404` become
`200`) and drops a hidden member's `consentRequired` from `accepted`.
**Rejected: drop the check with a warning on other failures** - hides a storage error behind a plain `403` the user
cannot act on.

### D9. A status entry says whether it is `required`
Chat asks before the start only about `required` stars.

**Rejected: Chat reads each definition** - one more request per application.

### D10. The deployment consent of the called application is checked first, as today
`verifyUserConsent` runs while the deployment is resolved, before the list. When the called application has
`consentRequired`, its refusal comes first; a client that gets `accepted: false` from the document posts `consent`
together with `resourceConsent` ("Deployment consent and resource consent in one request"). A dependency's own
`consentRequired` is checked only at its pass, as today.

**Rejected: one combined refusal** - would change the answer of a `consentRequired` application without a star.

### D11. The star of an application without a list is decided when the key is used
Any application may get the user's star, so the user's record was read on every pass of a user's call, also for an
application that declares nothing. For such an application Core no longer reads the record when it issues the key; the
key holds `pendingStar`. When the key is used, the star is asked only for a resource it could add to: the initiator's
bucket, review copies, public resources while org units are on, and for an administrator the public and public
application sources; the other rules already grant shares and public resources with the initiator's rights. There it
reads the record first and stops without a `*` entry; otherwise the application's creation time, its current list and
the user's right to call it along the path of the call. The star is not asked when the rights the caller needs, or
all it could give, are already collected. A star in use is logged once per request (`resource_dependency_star_use`).
An application with a list is decided at issue, as before.

**Rejected: the star only for applications that declare it** - existing applications would need their stored data
changed. **Rejected: decide on first use without the filter** - an application downloading the user's files would read
the record once per file instead of once per pass. **Rejected: the call right on each request for every star** - it
adds reads to every request of an application with a consented star.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| User's own call, the serving application's `required` star uncovered, consent would fix it | `403` plain text | `403` `resource_consent_required`, route shape, `applications` | Consent asked before the start |
| The same through an alias, behind interceptors, or as a router's candidate | `403` plain text | as above | The user's own call |
| A declared dependency's `required` star uncovered, consent would fix it | the root starts; the dependency's pass fails with plain `403` | coded `403` before the root starts | Consent asked before the start |
| `GET /v1/consent/{id}` of an application with `dependencies` | status of the called application only | plus `dependencyResourceConsentStatus` | The chain's resource consent status |
| Status entries | `url`, `access`, `consented`, `covered` | plus `required: true` on a `required` entry | The resource consent status |
| API-key call, chained call, MCP without key forwarding, uncovered `required` explicit entry | `403` plain text | unchanged | Entries that are not granted |
| A token without a user id or project, an application with a list | `500 Failed to resolve resource dependencies` | the list resolves; a `{current-user}` target resolves to nothing, so a `required` one gives the plain `403` | Entries that are not granted |
| `/openai/deployments/{id}/…` and MCP answering this refusal | headers dropped | `Content-Type: application/json` kept; other refusals unchanged | The coded refusal |
| Audit of this refusal | — | event `resource_dependency_consent_required` with `applications=` | — |
| User's call of an application without a list | the user's record read at issue; a consented star in the key as `initiatorAccess` | no read at issue; `pendingStar` in the key, decided on its use (D11) | The star of an application without a list |
| Such a key, the user's consent given or the right to call lost during the call | not seen until the next call | seen on the key's next request | The star of an application without a list |
| Audit of such a star | `resource_dependency_grant` for `*` at issue | `resource_dependency_star_use` once per request that uses it | — |

The star is new in `resource-dependency-consents`, so no stored application reaches the first three rows today.

## Effect per request

Counted as resource-service calls by the code path.

| Call | Today | After |
|---|---|---|
| User's own call of an application without `dependencies` | the called application's admin approval and the user's consent (1 each, cached), and the call right when a consent is found | with a list: the same; the root's cover is computed once and reused by the resolver; on the refusal path, the call right once more for a stored root. Without a list: none at issue |
| A request made with the key of an application without a list (D11) | none for the star without a consent; with one, the record once per request | none unless the resource is one the star could add to and the needed rights are not yet held; then the record (1, cached), and with a `*` entry the application, and the call right (config: none; stored: a share lookup; a stored alias: its read), once per request |
| User's own call of an application with `dependencies` | as above | plus, per declared application: its definition (config: none; stored: an access check and a read, cached; an alias: its own read and its target's); for one with a `required` star, its admin approval and the user's consent (1 each), the call right (config: none; stored: a share lookup), and, for one that would be named, its MCP settings (from the type schema, cached, when it has one) |
| A chained call, an API-key call | as today | none |
| An MCP application's JSON-RPC request on the user's own call | as above, once per request | the same walk, once per request of the session |
| `GET /v1/consent/{id}` | the walk and one status | plus one status per chain application the caller may call (the same reads) |

## Risks / Trade-offs

The accepted risks of `resource-dependency-consents` ("Risks / Trade-offs") stand and are not repeated. New ones:

- **A client that does not know the code** (D4) sees a JSON body where it saw text, on a refusal that exists only since
  the star; the status stays `403`.
- **Nobody to ask** (D5). A caller with a user token that cannot ask, a background job or a scheduled task, gets the
  coded `403`; the effect is the plain one.
- **A consent that still does not suffice** (D2). An explicit entry covered but unreachable is checked only at its
  pass; a dependency in the user's bucket is reachable by the root's key only through the root's star. In both cases
  the user consents and the call still fails at that pass. Chat tells the user an administrator's approval is needed.
- **A dependency named but never called** (D1). Its `required` star blocks requests that would not reach it.
- **Interceptors** (D5). An interceptor that rewrites the answer hides the code from the client.
- **An alias in front of a router whose candidate has interceptors or is an alias** (D5) gets the plain `403`: after the
  router the key holds only the candidate's alias, so the first one cannot be told from the key.
- **A decide request's key through an alias** (D5) counts as the user's own call: the decide service gets the coded
  refusal, with the effect of the plain one.
- **No fallback** (D6). A router stops at the candidate that needs consent, as it does on any `required` refusal.
- **The chain walk** (D1) runs on every user's own call of an application with `dependencies`, and on every JSON-RPC
  request of an MCP session; the reads are cached.
- **A chain with a member the caller cannot see** (D8). `GET /v1/consent/{id}` answers `403` or `404` as before, so a
  client sent there by the refusal finds no document; it can still post the star to the ids the refusal names.

- **The star of an application without a list on a mixed cluster** (D11). A Core of `0.51.0-rc.4` ignores
  `pendingStar`: a key it serves has no star, and a key it rewrites (a per-request grant, response attachments) loses
  it. Only during an upgrade from that pre-release.
- **A consent given during a call** (D11) reaches the running key of an application without a list.

## Migration Plan

none

## Code map

- `ResolveResourceDependenciesFn.java:apply`, `resolve`, `resolveCovered`, `requiredUrlsOf`, `findCoveringConsent` -
  where a `required` failure is thrown and the cover is computed; the chain check runs before the early return.
- `DependencyChainWalker.java:walk` (strict, the consent document), `walkSkippingUnseen` (the check) - the one walk of
  the declared chain; `ResourceConsentRequiredException.java`;
  `ResourceDependencyAuditLog.java:consentRequired`; `ResourceDependencyValidator.java:resolveTarget`.
- `UserResourceConsentService.java:findCoveringConsent`, `findCurrentConsent`, `coversCall`; `ResourceCover.java:coverStar`,
  `coverEntry`; `AdminConsentService.java:isAdminConsented`.
- `ConsentService.java:buildConsent`, `addToConsent`, `resourceConsentStatus`, `coverOf` (one cover for the status and the
  check), `findDependenciesWithoutStarConsent`, `isStarConsentMissing` (one predicate for the called application and its
  chain), `isUndeliverable`, `verifyUserConsent`;
  `ApplicationSchemaService.java:resolveMcp`.
- `DeploymentService.java:findDeployment`, `findApplication`, `mayInitiatorCall`; `AliasService.java:findTarget`.
- `ApiKeyData.java:pathOf`, `initFromContext`, `executionPath`, `aliasName`, `interceptors`, `interceptorIndex`,
  `initialDeployment`, `initialDeploymentApi`, `isInterceptor`; `BaseInterceptorController.java` (the interceptor key);
  `RouterDecisionFlow.java:mintDecideKey`, `aliasCalled`; `DeploymentService.java:isUsersOwnCall`, `getInterceptors`,
  `isGrantedByKey`; `ProxyContext.java:isChainContinuation`, `isOriginalRequest`, `getDecision`.
- `ChatCompletionsController.java:serveCandidate`, `proceedToDeployment`, `handleRequestError`;
  `RouterDecisionFlow.java:grantCurrentCandidate`, `nextCandidateOrError`.
- `ErrorData.java`, `RateLimitResult.java:throwIfError` (the OpenAI shape); `AnthropicLimitResponses.java:errorBody`
  (the Anthropic shape); `MessagesBaseController.java:handleRequestError`, `ResponsesController.java:handleRequestError`,
  `ChatCompletionsController.java:handleRequestError`; `DeploymentPostController.java:handleRequestBody` and
  `McpProxyController.java:handleRequestBody` (they answer an `HttpException` without its headers today).
  `BaseDeploymentPostController.java:respondConsentRequired` (one hook, the route passing its renderer);
  `ResourceConsentRequiredException.java:logRefusal`; `OpenApiDescriptions.java:FORBIDDEN_OR_CONSENT_REQUIRED`.
- `ResourceDependencyValidator.java:requestsOf`, `isStar`, `readTargetUrl`.
- `ReviewConsentResponse.java`, `ResourceConsentStatus.java` - the document shapes.
