# Design

## Context

An interceptor's temporary key holds its target, ordered interceptor list and position. Anthropic callbacks currently
match only the target, so a chat key can select an interceptor with no Anthropic endpoint or skip this route's guards.
An application target is compared decoded but stored encoded on direct calls. The general interface declaration check
also accepts translator mode, although an interceptor hop needs the guardrail service's own HTTP endpoint.

After a cross-API call with different lists:

```mermaid
sequenceDiagram
    participant C as Chat interceptor
    participant Core
    participant A as Anthropic interceptor
    participant M as Model
    C->>Core: Anthropic request with chat key
    Core->>A: Start the Anthropic chain
    A->>Core: Continue with the new key
    Core->>M: Anthropic request
```

## Decisions

### D1. Continue only a matching target and ordered list

Compare the key's list with the deployment's resolved Anthropic list before using its position. A mismatch starts the
route's list at zero, or reaches the model when that list is empty. Identical lists are treated as compatible, not as
proof that a key originated on the Anthropic API. Store targets decoded to match the existing comparison.

**Rejected: add an API-origin field to the key** - unnecessary for preventing incompatible chains and changes the Redis
record read by older Core instances during a rolling upgrade.

### D2. Anthropic interceptor hops require pass-through mode and a configured URL

The default mode is pass-through. A translator reference, resolved or not, is not an Anthropic interceptor endpoint.
Skip it on this route; preserve the declaration-based skip policy on the other routes separately.

**Rejected: reject the configuration** - a broader change to configuration writes and reloads than this request needs.

## Differences from today

| Request or configuration | Today | After | Requirement |
|---|---|---|---|
| Same target, different key and Anthropic lists | Uses the key's next position | Starts the Anthropic list | Interceptor call back on the Anthropic Messages route |
| Direct call to an application with escaped characters | Can fail or restart the chain | Continues once through each interceptor | Interceptor call back on the Anthropic Messages route |
| Translator-mode Anthropic interceptor | Calls its translator, or fails with no URL | Skipped on Anthropic | Interceptors on the Anthropic Messages route |

## Effect per request

Matching chains keep the same passes, body handling and Redis/blob round trips; comparison adds only an in-memory list
check. Cross-API mismatches run the route's eligible chain, and unusable entries make no interceptor pass. Integration
tests count interceptor and origin calls; no throughput or latency improvement is claimed.

## Risks / Trade-offs

A translator-mode guard is skipped, not validated as a configuration error. The docs state this explicitly. Matching
lists permit cross-API continuation when every interceptor is compatible. Chat callbacks retain their existing rules.

## Migration Plan

None: no new configuration fields or stored-key fields.

## Code map

- `MessagesBaseController.java:dispatch`, `isChainContinuation`, `serveCandidate`: route-local continuation and target storage.
- `DeploymentService.java:getInterceptors`, `isRunOn`: ordered chain and route eligibility.
- `DeploymentEndpointUtil.java:resolveMode`, `resolveServingEndpoint`, `isInterfaceDeclared`: reuse mode and URL resolution.
- `MessagesInterceptorApiTest.java`, `DeploymentServiceTest.java`: HTTP regression and eligibility checks.
