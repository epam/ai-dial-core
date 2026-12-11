# Design

## Context

Core serves four generation APIs, each with its own controller that resolves the deployment, checks limits, runs an enhancement chain on the body, picks an upstream, forwards the request
and, when the answer is complete, charges the usage and writes the analytics row. An interface is an `InterfaceType` constant, and the places that enumerate its values
(listings, aliases, consent, defaults, URL resolution) pick up a new one on their own, while the `switch`es and lists that
name constants one by one do not. The Decisions API is the simplest of the four to forward: one JSON body in, one JSON
answer out, no streaming, no stored state and no response ids. Its answer carries a `usage` object of the Responses shape,
and its cacheable prefix is `input` alone. The adapter already forwards `POST /openai/v1/decisions` and reports the last
`input` item as the cache breakpoint. See proposal.md for scope.

## Decisions

### D1. A controller of its own, copied from the siblings' steps
`DecisionsController` extends `BaseDeploymentPostController`. It takes its dispatch from the chat completions controller
(the body's `model`, deployment lookup, router decision, limit check) and its non-streaming relay from the Messages
controller. It sets no interceptors and has no SSE path.

**Rejected: serving Decisions from `ResponsesController`** - it carries response ids, `store`, background jobs and encrypted-content affinity, none of which apply.
**Rejected: merging the three controllers into one base first** - a refactor of two shipped routes inside a feature change; CODE_STYLE keeps scope narrow.

### D2. Limit refusals use the plain DIAL answers
The limit check is `checkLimits` followed by `throwIfError`, as on chat completions: `429` with the DIAL error body and
`retry-after`, `403 no_budget` for an enforced budget. No spend-cap headers are written.

**Rejected: `SpendCapCheck` with route-specific answers** - those answers exist for Codex CLI and Claude Code, which read them; no client of this route does.

### D3. The Decisions prefix hash is seeded, so it never equals a Responses one
`DecisionsApiRequest.buildCacheKeys` feeds a constant marker into the rolling digest before the first `input` item, then
one digest per item. Entries stay under `upstream_cache:<model>/<hash>`, so no existing key changes.

**Rejected: the same hash as Responses** - a Responses request without `tools` or `instructions` and a Decisions request with the same `input` would share an entry: a pin of one routes the other, and each write resets the other's expiry (5 minutes against 30).
**Rejected: the interface in the Redis key** - changes the key of every interface and strands the entries already stored.

### D4. Decisions has no attachment handling
`collectAttachments()` returns an empty set and the chain leaves out the attachment functions. A DIAL URL in `input_image`
reaches the origin unchanged, and the per-request key holds no grant for it.

**Rejected: JSONPaths for `input_image` in input, tool outputs and `questions`** - the adapter does not resolve DIAL URLs for this API either, so a grant would serve nobody, and a grant to a file is a security surface to add only for a real use.

### D5. Aliases, applications and routers come from the shared code
No kind is excluded. `AliasPasses.overridePaths` returns no override for the type (the alias pass calls Core's own
`/openai/v1/decisions`), `VertxHostDelegate.CREATE_ROUTES` lists the route so the alias hop is served in process with the
body as a tree, and `RouterDecisionFlow.requestObject` builds a `DecisionsApiRequest` for a decision-mode router.

**Rejected: models only** - the controller is kind-agnostic already, as the Responses and Messages ones are, and a restriction would be a new rule no other interface has.

### D6. Usage fields are the Responses ones
`StandardFieldResolver.TABLE` gets an `OPENAI_DECISIONS` row that reads cached-read, cached-write and prompt tokens
from the paths of the Responses lambdas, and resolves a counter the `usage` lacks to `0` instead of nothing, so a tree
test on it (`cachedReadTokens < 1`) matches as it does on a present zero. `TokenUsage` already holds `0` for a missing
count. Decisions has no `service_tier`, so that field resolves to nothing and a test on it does not match. Token
usage is read by the default `TokenUsageParser`, whose aliases already take `input_tokens` and `input_tokens_details`.
The cache-write split by TTL (`cache_write_tokens_details`) is left to a later change for both interfaces, so
`ttl` resolves to nothing for Decisions as it does for Responses.

**Rejected: the Responses lambdas as they are** - a Decisions answer may omit a counter, and an unresolved field makes the tree take `ifFalse`, which is not what a zero gives.
**Rejected: no row** - the cost would still come out right through the `TokenUsage` fallback, but a decision tree on `cachedReadTokens` would never match.
**Rejected: TTL buckets for Decisions only** - the Responses answer carries the same split, so Decisions would price by a rule its sibling lacks; one change gives both.

### D7. The answer is always read as a whole
`DecisionsApiRequest.isStreaming()` is `false` whatever `stream` says, and `stream` is forwarded. The origin rejects
`stream: true` with `400`, which Core relays.

**Rejected: honouring `stream`** - it would open an SSE path that no origin can feed.

### D8. The listing advertises Decisions through `interfaces`, with no features flag
The loops over `InterfaceType` in `DeploymentController.supportedInterfaces`, `RouterData.interfaces` and
`InterfaceConfigData.createInterfaceConfigs` list `openaiDecisions` and its entry for a model, an application and a
router as soon as the constant exists. `FeaturesData.chatCompletion` and `responsesApi` are left as they are.

**Rejected: a `decisions_api` features flag** - it would add a field to every listing and to the `X-DIAL-DEPLOYMENT-FEATURES` header of every origin request, when `interfaces` already tells a client what a deployment serves, as it does for `anthropicMessages`, which has no flag.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `POST /openai/v1/decisions` | `404 Route is not found` | served | decisions-api, request-routing |
| `interfaces.openaiDecisions` | an unknown key: kept, never routed or listed | routed and listed | deployment-interfaces-config |
| Override key `postOpenaiDecisions` | an unknown key, ignored | a known key; `{id}` and a wrong interface are rejected | deployment-interfaces-config |
| `X-UPSTREAM-ENDPOINT` for Decisions | not sent | the entry's `endpoint` or `baseUrl` + `/v1/decisions` | deployment-origin |
| Decisions `input` prefix | none | `prefix.body.input[i]`, apart from Responses | upstream-cache-affinity |

## Effect per request

| Request | Today | After | Measured by |
|---|---|---|---|
| Existing routes | unchanged | unchanged: one more row in a constant `Map`, one more value in two `switch`es | none needed |
| A Decisions call | not served | as a Messages non-streaming call: one body parse, one serialize, the limit reads, one per-request key write and delete, one stats span | the sibling routes' cost, no new measurement |
| Its cache lookup, with `autoCachingSupported` only | none | one `EXISTS` batch per 64 items of `input`, one map read on a hit, one pin write on a `200` that names a breakpoint | a test counting Redis calls |

## Risks / Trade-offs

- **Interceptors do not run on this route**, so a global interceptor (a content filter) is skipped for content that does reach a model → stated in decisions-api and models.md; a Decisions interceptor controller is a later change.
- **One `pricing` per model** → a combined model charges Decisions at its Responses rates; declare an independent model to price or limit it alone (proposal, models.md).
- **The model-level balancer is shared** by the interfaces of one model, so an upstream that fails on Decisions is penalised for Responses too → same as chat completions and Messages today; accepted.
- **Azure upstreams need `/openai` in `baseUrl`** (the spec path has no ingress segment) → documented with the Azure example; an explicit `endpoint` also works.
- **Large image bodies are cut at 4 MiB in the row** → existing rule of analytics-log.
- **Needs the adapter of ai-dial-adapter-openai#613** → named in models.md.

## Migration Plan

None for stored data. A config that already carries an `openaiDecisions` entry (kept and ignored today) starts to be served and listed after the upgrade.

## Code map

- Interface and route: `InterfaceType` (constants, `getApiPath`, `getFieldsHashingOrder`), `InterfacePathMapping` (a key with `idApplicable` false), `RouteTemplate`, `ControllerSelector` (`post(...)` registration).
- Controller to copy: `ChatCompletionsController.dispatch/setupDeployment/verifyLimit/serveCandidate/reenterWithCandidate/handleRequestError`; `MessagesController.handleNonStreamingResponse/completeProxyResponse`; `MessagesBaseController.sendRequest/handleProxyResponse/prepareUpstreamRoute`.
- Shared base: `BaseDeploymentPostController.collectTokenUsage/interfaceType/isSubjectToLimits/checkLimits/createProxyRequest/sendProxyRequest/setProcessedRequestBody/respond*`, `ProxyUtil.processChain`, `ProxyUtil.parseRequestBody`.
- Request object: `RequestObject`, `ResponsesApiRequest.buildCacheKeys` as the model, `CacheKeyBuilder.update/buildKey/elements`, `CachePrefixPath` (`input` is already a node).
- Chain functions to reuse: `ApplyDefaultDeploymentSettingsFn`, `EnhanceDeploymentRequestFn`, `BuildUpstreamCacheFn`, `CollectDeploymentsFn`, `ResolveResourceDependenciesFn`. The two attachment functions are left out (D4): check at apply that nothing else needs them.
- Cache: `UpstreamCacheService.buildCacheBreakpointContext/getCacheEntry/updateEntry`, `UpstreamRoute.succeed/updateUpstreamCache`, `UpstreamRouteProvider.get`.
- URL resolution: `DeploymentEndpointUtil.findRequestPathMapping/resolveLegacyEndpoint/isInterfaceDeclared/resolveServingEndpoint`, `UpstreamInterfaceUtil.resolveLegacyEndpoint/appendApiPath`, `Deployment.resolveDefaults`.
- Sweep sites for the new constant: `AliasPasses.overridePaths`, `VertxHostDelegate.CREATE_ROUTES`, `RouterDecisionFlow.requestObject`, `GenAiTraceAttributes` (request attributes, provider name and operation name), `StandardFieldResolver.TABLE`; loops that need no edit but need a test: `InterfaceConfigData.createInterfaceConfigs`, `DeploymentController.supportedInterfaces`, `ConsentService.isConsentRequired`, `AliasPasses.build`.
- Validation: `ConfigPostProcessor.validateOverridePaths/validateOverridePathTemplate` (reads `InterfacePathMapping`, so the new key needs no code beyond the constant).
- Usage and cost: `TokenUsageParser.parse`, `UsageEvalContext.build/resolveCounter`, `ModelCostCalculator.calculate`, `RateLimiter.increase`.
- Listing: `DeploymentController.supportedInterfaces`, `RouterData.interfaces`, `InterfaceConfigData.createInterfaceConfigs`, `FeaturesData.createDeploymentFeatures` (no edit).
- Log: `AnalyticsLogContext.from`, `GfLogStore.append` (no change).
- Tests to copy from: `MessagesApiTest`, `ResponsesApiTest`, `UpstreamCacheServiceTest`, `StandardFieldResolverTest`, `UpstreamInterfaceUtilTest`, `DeploymentEndpointUtilTest`, `AliasPassesTest`, `InterfaceFeaturesApiTest`, `OverridePathsApiTest`, `ModelCostCalculatorTest`.
