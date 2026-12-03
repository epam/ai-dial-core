# Design

## Context

Core resolves a request's interceptors for the interface it calls them on: chat completions for a chat or embeddings
request, the Responses API, or Anthropic Messages. On Anthropic Messages it keeps only the interceptors with a
pass-through URL for that interface. On the other routes it keeps every interceptor except one that declares
`anthropicMessages` and has no URL for the route. A kept interceptor with no URL fails the request with `500`, so an
interceptor with only `endpoint` fails every Responses request of its deployments, while the same interceptor with an
`anthropicMessages` entry is skipped there.

## Decisions

### D1. Every route skips the interceptors that do not declare its interface

Whether an interceptor runs on a route then depends only on its configuration for that route, never on an entry for
another API. It is the rule the Anthropic route already has: an interceptor guards each API it declares, and an
interceptor written for one API can be attached to a deployment that serves several. On chat completions and the
Responses API an interceptor declares the interface with a URL for it or with a translator reference, resolved or not,
as `DeploymentEndpointUtil.isInterfaceDeclared` decides for a deployment's listing. A guard whose translator a reload
dropped therefore still runs, instead of letting traffic past: its pass answers `503`, as a deployment with nothing
serving the interface does, where today the missing URL ends in `500`. A pass-through entry with no URL declares
nothing and is skipped, as on the Anthropic route. The Anthropic route keeps its own rule, a pass-through entry with a
URL, because Core calls no translator there.

**Rejected: run only the interceptors with a resolvable URL** - a guard whose translator is not registered would be
bypassed, where today it fails the request.
**Rejected: count any entry for the interface as declaring it** - a pass-through entry with no URL would fail
requests here while the Anthropic route skips the same entry.

**Rejected: fail the request when an interceptor has no URL for the route** - an interceptor written for one API could
not sit on a deployment that serves several, and the Anthropic route would have to fail requests it skips by design.
**Rejected: keep the rule keyed on an Anthropic declaration** - a missing Responses URL would still fail or be skipped depending on an
unrelated Anthropic entry.

### D2. Core logs each skipped interceptor at INFO

The line names the interceptor, the deployment and the interface, for example `Skipping interceptor chat-only of
deployment m: it does not serve openaiResponses`, so an operator can see which traffic an interceptor does not see. It
is written each time Core resolves a deployment's chain, at the level of Core's other per-request lines, because a skip
is a valid configuration, not an error. Core resolves a chain more than once for some requests: on the client's hop and
again on the last interceptor's callback, for a router and its chosen deployment, and on each Responses item operation.

**Rejected: WARN** - a deployment serving several APIs with an interceptor for one of them would warn on every request
to the others. **Rejected: once per interceptor and deployment** - it needs state that a configuration reload must
reset, and a pod restart loses the line.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Responses request through an interceptor with `endpoint` and no Responses entry | `500` | reaches the deployment without the interceptor | Interceptors on the other routes |
| Chat completion or embedding through an interceptor that declares no chat completions interface, for example only `responsesEndpoint` | the request fails | reaches the deployment without the interceptor | Interceptors on the other routes |
| An interceptor a route skips | no log line | an INFO line each time Core resolves the chain | Skipped interceptors are logged |
| An interceptor pass with nothing serving its interface, for example a translator that is not registered | `500` | `503` | An interceptor whose translator is not registered still runs |

## Effect per request

One INFO line for each skipped interceptor each time Core resolves the chain. Otherwise none: the check reads the same
configuration over the same list, and a skipped interceptor makes no pass.

## Risks / Trade-offs

An interceptor meant to guard every API but configured with only `endpoint` no longer stops Responses traffic by
failing it: Responses requests reach the deployment unguarded, with no error, only the INFO line. It needs
`responsesEndpoint` or `interfaces.openaiResponses` to guard them. The docs state the rule, and the release note names
this case.

The chain stored in an interceptor's key is the route's chain. An interceptor that calls Core back on another API than
it received, for example one converting a Responses request to chat completions, continues that chain by position, so
an interceptor the client's route skipped does not run on the callback either; today it would. Converting between APIs
for an interceptor is out of scope, and the docs name this case.

A guard whose pass-through entry has no URL, because neither its `base_url` nor the interceptor's `baseUrl` is set and
it has no flat field for the API, is skipped, with only the INFO line, where today it fails the request. Unlike a
translator, which is a separate entry a reload can drop, the URL is part of the interceptor's own configuration, so this
needs an edit of the interceptor itself.

## Migration Plan

None: no configuration or stored-key change. An interceptor that should guard the Responses API sets `responsesEndpoint`
or `interfaces.openaiResponses`.

## Code map

- `DeploymentService.java:getInterceptors`, `isRunOn`: the per-route rule and the skip line.
- `DeploymentEndpointUtil.java:isInterfaceDeclared`, `resolveServingEndpoint`, `resolveMode`: declaration, URL and mode
  resolution, reused.
- `BaseInterceptorController.java:handle`: `503` for a pass with nothing serving its interface.
- `ChatCompletionInterceptorController.java:buildUri`, `ResponsesInterceptorController.java:buildUri`: the URL each hop
  sends to.
- `MessagesInterceptorApiTest.java`, `dial-config/messages-interceptors.json`, `DeploymentServiceTest.java`: the checks.
