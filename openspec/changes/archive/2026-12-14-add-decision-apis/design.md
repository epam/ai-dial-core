# Design

## Context

Core serves four built-in generation APIs, each with its own controller that resolves the deployment, checks limits, runs
an enhancement chain on the body, picks an upstream, forwards the request and, when the answer is complete, charges the
usage and writes the analytics row. A built-in interface is an `InterfaceType` constant, switched on wherever Core
resolves something per interface: the url and override path, the upstream endpoint, the defaults, the usage fields a
pricing tree reads, the trace attributes, the alias pass, a decision router's request object. The decision APIs are the
simplest to forward: one JSON body in, one JSON answer out, no streaming, no stored state, no response ids, and they
differ from one another only in route, upstream path and the names of their usage counters. See proposal.md for scope.

## Decisions

### D1. An interface is a record of data, served by one generic controller
`InterfaceDefinition.Definition` holds what differs between such APIs: the interface key, a display name for messages, the span's
`gen_ai` operation name, the operations (method, path, override-path key), the upstream path, the JSON pointer of the model in the body, the
JSON pointers of the token counters in the answer (`UsagePaths`), and the cached-prefix nodes. Model and usage are required: a default
for either would route or bill wrongly without a word. `InterfaceDefinitionController` and `InterfaceDefinitionRequest` serve any
definition; the controller takes its dispatch from the chat completions controller (the body's model, deployment
lookup, router decision, limit check) and its non-streaming relay from the Messages one, sets no interceptors and has no
SSE path. A record and not a controller subclass per API, because epic #2190 will read the same declaration from the
dynamic config: data parses, subclasses do not.
**Rejected: a controller per API** - each repeats the same flow, and nothing could be declared in config later.
**Rejected: serving them from `ResponsesController`** - it carries response ids, `store`, background jobs and encrypted-content affinity, none of which apply.

### D2. Built-in types and definitions share a sealed supertype
`KnownInterface` is a sealed interface permitting the enums `InterfaceType` and `InterfaceDefinition`. The services that
need only the key, the upstream path and the prefix nodes take `KnownInterface`; the switches over the type are pattern
switches with a case for `InterfaceDefinition`, still checked for exhaustiveness. `KnownInterface.values()` (built-ins, then the
definitions) is what the listings, aliases and consent iterate.
**Rejected: a string key everywhere** - loses the exhaustive switches.
**Rejected: one enum constant per API** - every API would touch every switch.

### D3. One list registers a definition
`InterfaceDefinition.values()` is read by `ControllerSelector` (one route per operation), the in-process call routing (an alias hop
or a plugin call takes the body as a tree), the override-path validation and the OpenAPI generator, which expands the
generic controller's operation per interface operation. A provider that serves an existing API under a path prefix is not a new
definition: an upstream `baseUrl` ending in the prefix reaches it, as Azure OpenAI is reached for `openaiDecisions`.

### D4. Limit refusals use the plain DIAL answers
The limit check is `checkLimits` followed by `throwIfError`, as on chat completions: `429` with the DIAL error body and
`retry-after`, `403 no_budget` for an enforced budget. No spend-cap headers are written.
**Rejected: `SpendCapCheck` with route-specific answers** - those answers exist for Codex CLI and Claude Code, which read them; no client of these routes does.

### D5. The prefix hash is seeded with the interface key
`InterfaceDefinitionRequest.buildCacheKeys` feeds the definition's key into the rolling digest before the first item, then one
digest per item, so a prefix of one API never equals a prefix of another (Responses included) over the same items. Entries
stay under `upstream_cache:<model>/<hash>`.
**Rejected: the same hash as Responses** - a Responses request without `tools` or `instructions` and a Decisions request with the same `input` would share an entry: a pin of one routes the other, and each write resets the other's expiry.
**Rejected: the interface in the Redis key** - changes the key of every interface and strands the entries already stored.

### D6. No attachment handling
`collectAttachments()` is empty and the chain leaves out the attachment functions. A DIAL URL in the body reaches the
origin unchanged, and the per-request key holds no grant for it.
**Rejected: JSONPaths for image inputs** - the adapters do not resolve DIAL URLs for these APIs, so a grant would serve nobody, and a grant to a file is a security surface to add only for a real use.

### D7. Usage is read by JSON pointer; a missing counter is 0, a missing total the sum
`TokenUsageParser.parse(InterfaceDefinition.UsagePaths, Buffer)` and `StandardFieldResolver` read the counters at the definition's pointers in the
parsed answer. A counter the answer lacks is `0`, so a tree test on it (`cachedReadTokens < 1`) matches as a present zero
would; a total it lacks is prompt plus completion, because token limits charge the total and System One reports none.
`serviceTier` and `ttl` resolve to nothing.
**Rejected: the byte scan for the last `usage` with `TokenUsage`'s aliases** - it knows only the OpenAI names, and Gemini's are different.
**Rejected: a missing total as 0** - token limits would never be charged for System One.

### D8. The answer is always read as a whole
`InterfaceDefinitionRequest.isStreaming()` is `false` whatever `stream` says, and `stream` is forwarded. The origin rejects
`stream: true`, and Core relays its answer.

### D9. The listing advertises a decision API through `interfaces`, with no features flag
The loops over `KnownInterface.values()` list the interface and its entry for a model, an application and a router.
`FeaturesData.chatCompletion` and `responsesApi` are left as they are.
**Rejected: a features flag per API** - it would add a field to every listing and to the `X-DIAL-DEPLOYMENT-FEATURES` header of every origin request, when `interfaces` already tells a client what a deployment serves.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `POST /openai/v1/decisions`, `/gemini/v1beta/decisions`, `/typesafe/v1/systemone` | `404 Route is not found` | served | decision-apis, request-routing |
| `interfaces.openaiDecisions`, `geminiDecisions`, `typesafeSystemOne` | unknown keys: kept, never routed or listed | routed and listed | deployment-interfaces-config |
| Override keys `postOpenaiDecisions`, `postGeminiDecisions`, `postTypesafeSystemOne` | unknown keys, ignored | known keys; `{id}` and a wrong interface are rejected | deployment-interfaces-config |
| `X-UPSTREAM-ENDPOINT` for a decision API | not sent | the entry's `endpoint` or `baseUrl` + the API's path | deployment-origin |
| `input` prefix of `openaiDecisions` and `geminiDecisions` | none | `prefix.body.input[i]`, apart from every other API | upstream-cache-affinity |

## Effect per request

| Request | Today | After | Measured by |
|---|---|---|---|
| Existing routes | unchanged | unchanged: a pattern switch in place of an enum switch at the same sites | none needed |
| A decision API call | not served | as a Messages non-streaming call: one body parse, one serialize, the limit reads, one per-request key write and delete, one stats span; one parse of the answer for its usage | the sibling routes' cost |
| Its cache lookup, with `autoCachingSupported` only | none | one `EXISTS` batch per 64 items of `input`, one map read on a hit, one pin write on a `200` that names a breakpoint | `UpstreamCacheServiceTest` |

## Risks / Trade-offs

- **Interceptors do not run on these routes**, so a global interceptor (a content filter) is skipped → stated in decision-apis and models.md.
- **One `pricing` per model** → a combined model charges a decision API at its Responses rates; declare an independent model to price or limit it alone.
- **The model-level balancer is shared** by the interfaces of one model, so an upstream failing on one API is penalised for the others → as for chat completions and Messages today.
- **A provider under a path prefix needs it in `baseUrl`** → documented with the Azure OpenAI, Foundry and Databricks examples; an explicit `endpoint` also works.
- **The adapter tells providers apart by the upstream endpoint** (Foundry `api-key` or Entra, TypeSafe `Bearer`) → its job, as it is for Azure OpenAI.
- **A definition cannot express streaming, a model id in the path or a multipart body** → such an API still needs a controller.

## Migration Plan

None for stored data. A config that already carries one of the three keys (kept and ignored today) starts to be served
and listed after the upgrade.

## Code map

- Definitions: `config/KnownInterface.java` (`values`, `find`), `config/InterfaceDefinition.java` (an enum of the definitions: `values`, `findByPath`; its `Definition`, `Operation` and `UsagePaths`).
- Route: `ControllerSelector.api`; `VertxHostDelegate.takesBodyTree`.
- Controller: `InterfaceDefinitionController.dispatch/setupDeployment/serveCandidate/handleRequestBody/handleResponse/parseTokenUsage`, on `BaseDeploymentPostController.collectTokenUsage/checkLimits/createProxyRequest/sendProxyRequest/setProcessedRequestBody`.
- Request object: `InterfaceDefinitionRequest.getModel/setModel/buildCacheKeys`, `CacheKeyBuilder`, `CachePrefixPath`.
- Chain: `ApplyDefaultDeploymentSettingsFn`, `EnhanceDeploymentRequestFn`, `BuildUpstreamCacheFn`, `CollectDeploymentsFn`, `ResolveResourceDependenciesFn`.
- URL resolution: `DeploymentEndpointUtil.resolveRequestUri/overridePathKey/resolveLegacyEndpoint/isInterfaceDeclared`, `UpstreamInterfaceUtil.resolveEndpoint/resolveLegacyEndpoint`, `Deployment.resolveDefaults`.
- Usage and cost: `TokenUsageParser.parse(InterfaceDefinition.UsagePaths, Buffer)`, `StandardFieldResolver.resolve`, `UsageEvalContext`, `ModelCostCalculator`, `RateLimiter.increase`.
- Validation: `ConfigPostProcessor.validateOverridePaths`, `OverridePathKey`.
- Per-type sites: `AliasPasses.overridePaths`, `RouterDecisionFlow.requestObject`, `GenAiTraceAttributes` (operation, `dial.api` as the key in snake case).
- OpenAPI: `AnnotationEndpointCollector.collectInterfaceDefinitions`.
