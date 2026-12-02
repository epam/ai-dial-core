# Design

## Context

On chat completions, embeddings and the Responses API, a call to a deployment with interceptors goes to the first
interceptor instead of the deployment. Core mints that interceptor a per-request key holding the chain (the
interceptor list, the interceptor's position and the deployment the client called), and the interceptor calls Core
back with it. Core then forwards to the next interceptor, or after the last one to the deployment the client called.
`POST /anthropic/v1/messages` resolves the deployment from the body, asks the router when the deployment is one, and
forwards to the deployment's origin: it never looks at interceptors. An interceptor finds its URL per interface:
`endpoint` serves chat completions and embeddings, `responsesEndpoint` the Responses API, and an `interfaces.<type>`
entry its type. An interceptor declaring no Anthropic interface has no URL for an Anthropic request.

After the change:

```mermaid
sequenceDiagram
    participant C as Client
    participant Core
    participant I as Interceptor i1
    participant O as Origin of m
    C->>Core: POST /anthropic/v1/messages (model m)
    Core->>I: POST i1 url + /anthropic/v1/messages, key with chain [i1]
    I->>Core: POST /anthropic/v1/messages with that key
    Core->>O: POST m url + /anthropic/v1/messages
    O-->>Core: answer
    Core-->>I: answer
    I-->>Core: answer, possibly changed
    Core-->>C: answer
```

## Decisions

### D1. Only interceptors that declare `interfaces.anthropicMessages` run on the route; the others are skipped
Interceptors written for chat completions expect a chat completions body, and have no URL for this route. Opting in
per interceptor keeps every existing deployment working as today, global interceptors included, and the chain an
operator sees in the config stays the one that runs, minus the interceptors that cannot serve the route.

**Rejected: run every interceptor of the deployment** - every Anthropic request of a deployment with a chat-only
interceptor, and of every deployment when a global interceptor is chat-only, would fail at once: Core has no URL to
send it to.
**Rejected: refuse the request when the chain holds a chat-only interceptor** - the same outage, to close a gap that
is open today for all interceptors.

### D2. The interceptor receives the client's Anthropic body unchanged, at its base URL plus the ingress path
It is how a passthrough Anthropic deployment is called, and how an `interfaces` entry routes on the other routes. The
interceptor sees exactly what the deployment would.

**Rejected: convert the request to chat completions for existing interceptors** - that is a translator's job, loses
Anthropic-only content, and an interceptor answering in chat completions shape would break the client.

### D3. The callback is `POST /anthropic/v1/messages`, and its body `model` picks the deployment as a path does
The route has no deployment segment, so the body's `model` plays the part the path plays on
`/openai/deployments/{id}/...`: naming the deployment the chain leads to goes on along the chain, and naming another
deployment calls that one. An interceptor that sends on what it received continues the chain without knowing it, and
one that asks a model of its own, as a safety classifier does, reaches that model with the key Core sent it, so the
call is charged to the caller.

**Rejected: the key, not the body, decides, as on `/openai/v1/chat/completions` and the Responses API** - an
interceptor on this route could then call no other deployment with its key, since the route has no path to name one;
its classifier call would reach the deployment it guards.
**Rejected: a reserved `model: interceptor`, like the reserved path segment** - every interceptor would have to
rewrite the body to go on, and one forwarding the body unchanged would restart the chain.

### D4. The other routes skip an interceptor that declares `anthropicMessages` but has no URL for theirs
An interceptor written for the Anthropic route only would otherwise break every chat completion, embedding and
Responses request of the deployments it is attached to: those routes run every interceptor, and one with no URL for
the route fails the request (a chat completion gets `500`). A translated model serves chat completions to other clients, so the guard for its
Anthropic traffic must not take that down. The rule only touches interceptors that declare the Anthropic entry,
which no config routes through today, so every existing interceptor runs exactly as before.

**Rejected: leave the other routes as they are** - an Anthropic guard would have to declare a chat interface, and a
Responses endpoint, just to pass that traffic through.
**Rejected: skip any interceptor without a URL for the route** - a simpler rule, but a misconfigured guardrail on chat
completions or the Responses API would then be skipped silently instead of failing.

### D5. `count_tokens` is not intercepted
It generates nothing, and Claude Code calls it often. The deployment feature calls on chat completions (tokenize,
truncate) bypass interceptors the same way.

**Rejected: intercept it too** - one more round trip per count, for an answer no guardrail changes.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| `POST /anthropic/v1/messages` to a deployment with an interceptor that declares `interfaces.anthropicMessages` | sent to the deployment | sent to the interceptor first | Interceptors on the Anthropic Messages route |
| The same with an interceptor that declares no Anthropic interface | sent to the deployment | unchanged | Interceptors on the Anthropic Messages route |
| Chat completion, embedding or Responses request through an interceptor that declares `anthropicMessages` and no URL for the route | the request fails (`500` for a chat completion) | the interceptor is skipped | Anthropic interceptors on the other routes |
| `POST /anthropic/v1/messages` with an interceptor's per-request key and body `model` naming the chain's deployment | that deployment, its interceptors ignored | the next interceptor of the chain, or the deployment after the last | Interceptor call back on the Anthropic Messages route |

## Effect per request

| | Today | After |
|---|---|---|
| Any route, a deployment with interceptors | its passes | the same passes, plus a lookup of each interceptor name in the in-memory config |
| Anthropic Messages, a deployment with `n` Anthropic interceptors | one pass | `n + 1` passes, each with its Redis key write, as on chat completions; each callback resolves its body's `model` before it goes on, which the chat route skips for the next interceptor |

Measured by the integration tests counting the requests the mock origin and interceptor receive.

## Risks / Trade-offs

- [A guardrail an operator expects on all traffic still skips Anthropic requests] → the interceptor docs say an
  interceptor runs on this route only with an `anthropicMessages` entry.
- [An interceptor that declares the entry but cannot handle Anthropic bodies] → it fails the requests it receives; the
  operator removes the entry.

## Migration Plan

None: no interceptor declares `interfaces.anthropicMessages` today in a way that routes requests.

## Code map

- `MessagesBaseController.java:handle`, `serveCandidate`, `setupDeployment`: the route's dispatch; gets the interceptor
  dispatch of `ChatCompletionsController.java:dispatch` and `ResponsesController.java:dispatch`, for the messages
  route only (`MessagesController`), not for `MessagesCountTokensController`.
- `DeploymentService.java:getInterceptors`: the deployment's chain, now for the interface Core calls an interceptor on
  (D1, D4), from `DeploymentEndpointUtil.java:isInterfaceDeclared` and `resolveServingEndpoint`. Its callers pass that
  interface: `BaseDeploymentPostController.java:resolveInterceptors` (from `ChatCompletionsController`,
  `DeploymentPostController`, `ResponsesController` and the Anthropic route) and `ResponseItemController.java:dispatch`.
- `RouterDecisionFlow.java:handOffToInterceptors`: a chosen candidate with interceptors, as in
  `ResponsesController.java:serveCandidate`; public now, for the Anthropic controllers' package.
- `BaseInterceptorController.java`: the interceptor pass; the new `MessagesInterceptorController` mirrors
  `ResponsesInterceptorController.java` (URL from `DeploymentEndpointUtil.java:resolveRequestUri`, the refusal mark
  removed, `MessagesSseListener` for a streamed answer).
- `ProxyContext.java:hasNextInterceptor`, `ApiKeyData.java:isInterceptor`: the chain state read on the callback.
- Tests: `AliasApiTest.java:interceptorOfTheTargetKeepsTheLending` (an interceptor calling Core back in `TestWebServer`),
  `MessagesApiTest.java` (Anthropic request helpers).
