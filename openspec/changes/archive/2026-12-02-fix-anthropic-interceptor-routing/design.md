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

### D3. The client's `Authorization` stays with Core on the Anthropic interceptor hop, unless `forwardAuthToken`

Core accepts a DIAL API key as a bearer token, and Claude Code sends one from `ANTHROPIC_AUTH_TOKEN`. The interceptor
calls Core back with the per-request key, so it needs no client credential. The deployment pass already drops
`Authorization` unless the deployment sets `forwardAuthToken`; the Anthropic interceptor hop now does the same.

**Rejected: the same on every interceptor hop** - chat completions and Responses interceptors receive the header
today, and some may rely on it; changing that needs its own change and release note.
**Rejected: keep forwarding it** - a long-lived user key would reach every Anthropic interceptor service.

### D4. The other routes keep skipping an Anthropic interceptor that has no URL for them

An interceptor declaring `anthropicMessages` is skipped on chat completions, embeddings and the Responses API when it
has no URL for their interface, also when it serves chat completions and only lacks a Responses endpoint. The
maintainers chose not to fail those requests (2026-12-02); the spec scenario and the docs state that such Responses
requests run without the interceptor.

**Rejected: skip only interceptors serving no OpenAI API** (review finding #1) - keeps a misconfigured guardrail
failing the request, at the price of failing requests the maintainers want served.

## Differences from today

| Request or configuration | Today | After | Requirement |
|---|---|---|---|
| Same target, different key and Anthropic lists | Uses the key's next position | Starts the Anthropic list | Interceptor call back on the Anthropic Messages route |
| Direct call to an application with escaped characters | Can fail or restart the chain | Continues once through each interceptor | Interceptor call back on the Anthropic Messages route |
| Translator-mode Anthropic interceptor | Calls its translator, or fails with no URL | Skipped on Anthropic | Anthropic interface of an interceptor |
| Client's `Authorization` on the Anthropic interceptor hop | Forwarded | Forwarded only with `forwardAuthToken` | Interceptors on the Anthropic Messages route |

## Effect per request

Matching chains keep the same passes, body handling and Redis/blob round trips; comparison adds only an in-memory list
check. Cross-API mismatches run the route's eligible chain, and unusable entries make no interceptor pass. Integration
tests count interceptor and origin calls; no throughput or latency improvement is claimed.

## Risks / Trade-offs

A translator-mode guard is skipped, not validated as a configuration error. The docs state this explicitly. Matching
lists permit cross-API continuation when every interceptor is compatible. Chat callbacks retain their existing rules.
An interceptor serving chat completions and Anthropic Messages but not the Responses API does not guard Responses
requests (D4); the docs say so. The chat completions and Responses interceptor hops still forward `Authorization`.

## Migration Plan

None: no new configuration fields or stored-key fields.

## Code map

- `MessagesBaseController.java:dispatch`, `isChainContinuation`, `serveCandidate`: route-local continuation and target storage.
- `DeploymentService.java:getInterceptors`, `isRunOn`: ordered chain and route eligibility.
- `DeploymentEndpointUtil.java:resolveMode`, `resolveServingEndpoint`, `isInterfaceDeclared`: reuse mode and URL resolution.
- `MessagesInterceptorController.java:enrichProxyRequestHeaders`: drops `Authorization` on the hop, as
  `BaseDeploymentPostController.java:sendProxyRequest` does for a deployment without `forwardAuthToken`.
- `MessagesController.java:handle` (OpenAPI annotation) and `docs/open_api_core.yaml`: the 402 text.
- `MessagesInterceptorApiTest.java`, `DeploymentServiceTest.java`: HTTP regression and eligibility checks.
