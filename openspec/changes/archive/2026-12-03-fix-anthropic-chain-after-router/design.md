# Design

## Context

An Anthropic interceptor calls Core back on `POST /anthropic/v1/messages` with its key. Core goes on along the key's
chain when the body names the chain's deployment and the key's ordered list equals the deployment's Anthropic list.
Behind a router, the candidate's chain leaves out the interceptors that already ran in front of the router, the global
ones, so its key carries a shorter list than the one Core resolves for the candidate on the call back, which has no
router decision. The lists differ, Core starts the candidate's whole chain again, and each interceptor runs twice.

After the change, with global interceptor `g`, router `r` choosing `m`, and `m`'s own interceptor `i2`:

```mermaid
sequenceDiagram
    participant C as Client
    participant Core
    participant G as g
    participant I as i2
    participant M as m
    C->>Core: Anthropic request for r
    Core->>G: r's chain
    G->>Core: Call back for r
    Core->>I: m's chain without g
    I->>Core: Call back for m
    Core->>M: Anthropic request
```

## Decisions

### D1. The key's interface, not its list, identifies an Anthropic chain

Every interceptor hop sets the key's `initialDeploymentApi` to the interface Core calls the interceptor on. The
Anthropic route goes on along the key's own list when that value is `anthropicMessages` and the body names the key's
`initialDeployment`. The field has been in the stored key, unset, on every Core version, so the record keeps its shape.

**Rejected: compare against the router's filtered list** - the call back carries no router decision, so Core cannot
rebuild the list the router's pass filtered.
**Rejected: a new key field** - the unused field already means this.
**Rejected: set it on the Anthropic hop only** - one line in the shared hop keeps the value true for every key, and
nothing else reads it.

## Differences from today

| Request | Today | After | Requirement |
|---|---|---|---|
| Router candidate with its own interceptors, behind a global Anthropic interceptor | Each interceptor runs twice | Each runs once | Interceptor call back on the Anthropic Messages route |
| Chat or Responses key whose list equals the deployment's Anthropic list | Continues at the key's position | Starts the Anthropic chain | Key of another chain on the Anthropic Messages route |
| A config reload changes the deployment's list between two passes of one request | Restarts with the new list | Finishes the key's list, as chat completions does | Interceptor call back on the Anthropic Messages route |

## Effect per request

| Request | Interceptor passes today | After | Measured by |
|---|---|---|---|
| Router `r` choosing `m`, global `g`, `m`'s own `i2` | 4 (`g`, `i2`, `g`, `i2`) | 2 (`g`, `i2`) | `routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun` |
| Any other Anthropic chain | Unchanged | Unchanged | `MessagesInterceptorApiTest` |

## Risks / Trade-offs

An interceptor that serves chat completions and Anthropic Messages and calls the Anthropic route with its chat key
now runs the Anthropic chain, itself included, once more; before, equal lists let the call continue.

## Migration Plan

None: no Core release runs Anthropic interceptors yet, so no stored Anthropic chain key lacks the field.

## Code map

- `BaseInterceptorController.java:handle`: sets `initialDeploymentApi` from `interfaceType()`.
- `MessagesBaseController.java:isChainContinuation`, `dispatch`, `serveCandidate`: the Anthropic continuation.
- `BaseDeploymentPostController.java:resolveInterceptors`: the router filter that shortens the candidate's list.
- `ApiKeyData.java`: `initialDeploymentApi`.
- `MessagesInterceptorApiTest.java`, `dial-config/messages-global-interceptors.json`: the regression.
