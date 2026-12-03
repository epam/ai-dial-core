# Design

## Context

Core resolves a request's interceptors for the interface it calls them on: chat completions for a chat or embeddings
request, the Responses API, or Anthropic Messages. On Anthropic Messages it keeps only the interceptors with a
pass-through URL for that interface. On the other routes it keeps every interceptor except one that declares
`anthropicMessages` and has no URL for the route. A kept interceptor with no URL fails the request with `500`, so an
interceptor with only `endpoint` fails every Responses request of its deployments, while the same interceptor with an
`anthropicMessages` entry is skipped there.

## Decisions

### D1. Every route runs only the interceptors that have a URL for it, and skips the others

Whether an interceptor runs on a route then depends only on its configuration for that route, never on an entry for
another API. It is the rule the Anthropic route already has: an interceptor guards each API it has a URL for, and an
interceptor written for one API can be attached to a deployment that serves several.

**Rejected: fail the request when an interceptor has no URL for the route** - an interceptor written for one API could
not sit on a deployment that serves several, and the Anthropic route would have to fail requests it skips by design.
**Rejected: keep the declaration-based rule** - a missing Responses URL would still fail or be skipped depending on an
unrelated Anthropic entry.

### D2. Core logs each skipped interceptor at INFO

The line names the interceptor, the deployment and the interface, for example `Skipping interceptor chat-only of
deployment m: it does not serve openaiResponses`, so an operator can see which traffic an interceptor does not see. It
is written each time Core resolves a deployment's chain, at the level of Core's other per-request lines, because a skip
is a valid configuration, not an error.

**Rejected: WARN** - a deployment serving several APIs with an interceptor for one of them would warn on every request
to the others. **Rejected: once per interceptor and deployment** - it needs state that a configuration reload must
reset, and a pod restart loses the line.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Responses request through an interceptor with `endpoint` and no `responsesEndpoint` | `500` | reaches the deployment without the interceptor | Interceptors on the other routes |
| Chat completion or embedding through an interceptor with no chat completions URL, for example only `responsesEndpoint` | the request fails | reaches the deployment without the interceptor | Interceptors on the other routes |
| An interceptor a route skips | no log line | an INFO line each time Core resolves the chain | Skipped interceptors are logged |

## Effect per request

One INFO line for each skipped interceptor when Core resolves the chain. Otherwise none: the check reads the same
configuration over the same list, and a skipped interceptor makes no pass.

## Risks / Trade-offs

An interceptor meant to guard every API but configured with only `endpoint` no longer stops Responses traffic by
failing it: Responses requests reach the deployment unguarded, with no error, only the INFO line. It needs
`responsesEndpoint` to guard them. The docs state the rule, and the release note names this case.

## Migration Plan

None: no configuration or stored-key change. An interceptor that should guard the Responses API sets `responsesEndpoint`.

## Code map

- `DeploymentService.java:getInterceptors`, `isRunOn`: the per-route rule and the skip line.
- `DeploymentEndpointUtil.java:resolveServingEndpoint`, `resolveMode`: URL and mode resolution, reused.
- `ChatCompletionInterceptorController.java:buildUri`, `ResponsesInterceptorController.java:buildUri`: the URL each hop
  sends to.
- `MessagesInterceptorApiTest.java`, `dial-config/messages-interceptors.json`, `DeploymentServiceTest.java`: the checks.
