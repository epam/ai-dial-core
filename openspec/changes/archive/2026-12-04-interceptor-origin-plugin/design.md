# Design

## Context

An interceptor pass is a Core pass in front of the deployment the client called: it runs the interceptor's enhancement
chain on the request, mints a per-request key that holds the chain (the interceptor list, the interceptor's position,
the deployment the client called and the interface), and sends the request over HTTP to the interceptor's URL. The
interceptor service calls Core back over HTTP with that key; Core reads the key from Redis and, on the paths an
interceptor calls back on, goes on to the next interceptor, or after the last one to the deployment. Core relays the
interceptor's answer to the client as it arrives, writes no analytics row for the interceptor's pass, and deletes its
key when the pass ends. For a model or an application whose interface resolves to a plugin url, the step that creates
the proxy request already builds an in-process request to the plugin instead of an HTTP one, and the relay after that
step is unchanged. The plugin's calls through its host are child passes served by Core's own controllers, authenticated
by the key record of the plugin's pass with no key lookup, the body handed over as a parsed tree. The interceptor pass
cannot use this today: validation rejects a plugin url on an interceptor, and the pass fails a hop whose named
translator resolves to one. The flow after the change, then today's, for a model `m` behind one interceptor:

```mermaid
sequenceDiagram
    participant C as Client
    participant P as Core, interceptor pass
    participant G as Interceptor plugin
    participant D as Core, pass of m
    participant O as Origin of m
    C->>P: chat completion for m
    P->>G: the request with the pass's key, in process
    G->>D: call to the next hop through the host, in process
    D->>O: request over HTTP
    O-->>D: answer
    D-->>G: answer
    G-->>P: the plugin's answer
    P-->>C: the answer, relayed
```

```mermaid
sequenceDiagram
    participant C as Client
    participant P as Core, interceptor pass
    participant S as Interceptor service
    participant D as Core, pass of m
    participant O as Origin of m
    C->>P: chat completion for m
    P->>S: request over HTTP with a per-request key
    S->>D: call back over HTTP with that key
    D->>O: request over HTTP
    O-->>D: answer
    D-->>S: answer
    S-->>P: the service's answer
    P-->>C: the answer, relayed
```

## Decisions

### D1. The interceptor hop calls its plugin through the origin plugin's request, with no contract of its own

The interceptor pass resolves the plugin of the interface it calls the interceptor on, from the same entry its URI
comes from (the entry's `base_url`, the interceptor's `baseUrl` or the translator's), and passes it to the step that
creates the proxy request. That step then builds the in-process request, as for a deployment. Everything else is the
interceptor pass's own code, unchanged: the headers it sets, the relay, the failure answers (`502`
`Failed to connect to upstream server`, `502` `Failed to receive response header from interceptor`), the client-gone
reset. So the plugin gets what an HTTP interceptor gets, plus what an origin plugin gets (the parsed body, the
caller, the cancel signal), and the client cannot tell how an interceptor is served, except where the plugin's calls
differ from an HTTP call back (D5) or its client left before it answered (D6). The URI and the plugin come from
one resolution, so they cannot disagree; the branch that failed a URI starting with `dial-plugin://` goes.

**Rejected: an interceptor interface in the plugin API** - a second contract for the same request and answer, and a
plugin API change that serving an interceptor does not need.
**Rejected: the deployment pass's origin path for the hop** - it retries over upstreams and answers `No route`, which
an interceptor pass never did; the client would see different failures for an HTTP and a plugin interceptor.

### D2. The plugin goes on along the chain by calling Core, as an HTTP interceptor calls back

The plugin's host calls carry the interceptor pass's key record, which holds the chain, and the controllers that serve
an HTTP call back with that key serve the in-process call the same way. So Core adds no step that moves the chain on,
and each route keeps its own rule: on deployments-POST the plugin calls `/openai/deployments/interceptor/<action>`
(another deployment's name calls that deployment, the chain's own deployment's name starts the chain again while
interceptors remain); `/openai/v1/chat/completions`, `/openai/v1/responses` and `/openai/responses` go on by position
whatever `model` says; `/anthropic/v1/messages` goes on when `model` names the chain's deployment; a response by id
goes on by position. A chain that mixes HTTP and plugin interceptors works in either order, because each hop reads only
the key. A plugin that answers without calling ends the chain, which is what a blocking guard needs.

**Rejected: a `HostDelegate.next()` that calls the next hop** - a plugin API change for what a call already does, and a
second way to go on that an HTTP interceptor does not have.
**Rejected: Core calls the next hop itself when the plugin's future completes** - Core would have to know whether the
plugin wants to block, rewrite or pass the request, which is the filter contract of the follow-up change.

### D3. No `INTERCEPTOR` value in `PluginTarget`

`targets()` is a hint for the admin console that Core never checks (plugin-registry "Plugin targets are a hint"), and
nothing reads an interceptor hint yet. A new constant changes the published plugin API, and every provider that keeps
the default, all values, would list a fifth target in `GET /v1/admin/plugin-providers` without having said anything
about interceptors. Core accepts an interceptor naming any entry, as it accepts a model naming an entry whose provider
declares only `router`. Adding the value later is additive: a jar built against this API keeps loading.

**Rejected: add `INTERCEPTOR` now** - a contract change of the plugin API with no reader, and a different provider
listing for every provider that keeps the default.
**Rejected: count interceptors under `APPLICATION`** - the hint would no longer say where the console offers an entry.

### D4. The plugin gets the body as bytes and as a tree, also when the interceptor pass is a child pass

The plugin's request carries `body` and `bodyTree`, as an origin plugin's does. An interceptor pass reached by an
in-process call (the second plugin interceptor of a chain, or one after a plugin's call) has only the call's tree, so
it serializes the tree once for `body`, as an origin plugin reached by a call does today. That serialization keeps the
`Request` contract the same on every hop.

**Rejected: the tree only, with an empty `body`, on such a pass** - a plugin that reads `body` would get the request
on the first hop of a chain and nothing on the second: a change of the plugin API contract.

### D5. An interceptor plugin's calls are an origin plugin's calls, so a background create it passes on fails

The host serves an interceptor plugin's calls as it serves any plugin's: it drops the headers Core sets for an origin
(`X-DIAL-OVERRIDE-NAME`, `X-DIAL-DEPLOYMENT-ID`, the upstream, application and features headers), does not measure a
create call's tree against `resources.maxSize`, and fails a call that creates a background response. An HTTP
interceptor's call back passes those headers on, is answered `413` over the size limit, and creates the background job
(the call-back pass mints its key with the job's TTL). The host refuses a background create because the job outlives
the plugin's pass, and the pass's end cancels its calls ("Calls end with the plugin's pass"). So a plugin interceptor
that declares `openaiResponses` and passes a background create on fails it with `502`; one that must let them through
answers them itself, and one that declares no `openaiResponses` is skipped on that route.

**Rejected: serve a background create on a call that carries an interceptor key** - the job's pass would need a key
and a lifetime past the interceptor's pass, whose end closes its calls: a host change of its own, which serving the
other requests does not need.
**Rejected: pass the dropped headers on for an interceptor's calls** - a second header rule in the host for one kind of
caller, and the upstream headers would reach a deployment they were not set for.

### D6. When the client left and the plugin then fails, the interceptor pass ends through its failure answer

An origin plugin's pass whose client left before the plugin answered, and whose plugin then failed, ends without its
finalize step: its key and, on a root pass, the trace's token-stats record expire by their TTL. An HTTP interceptor's
pass always reaches finalize, through its failure answer, its relay or its relay error, which deletes its key, ends its
span and writes the router row of a decided request. So for an interceptor's pass the in-process request fails the
attempt as for any other plugin failure: the pass answers `502` `Failed to receive response header from interceptor`
to the gone client and finalizes, with no analytics row, as for an HTTP interceptor.

**Rejected: the origin plugin's ending, the key and the trace record left to their TTL** - the router row of a decided
request would be lost, and the key would outlive the pass, which an HTTP interceptor's never does.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Interceptor with a plugin url in `baseUrl`, an interface `base_url` or an inline translator's `baseUrl` | `422` on write, rejected on reload: `A plugin is not supported for an interceptor` | accepted, and the plugin serves the hop | deployment-interfaces-config "Plugin url on an interceptor" |
| Interceptor with a blank plugin name, `dial-plugin://` | `A plugin is not supported for an interceptor` | `A plugin name cannot be blank` | deployment-interfaces-config "Plugin url on an interceptor" |
| Request through an interceptor whose named translator has a plugin url | `502` `Failed to connect to upstream server`, no plugin called | the translator's plugin serves the hop | deployment-origin "Interceptor plugin request" |
| A loop of calls through an interceptor (a call naming the chain's own deployment while interceptors remain) | bounded by timeouts and key TTLs only, over HTTP | stopped after 32 passes with `400` `Call depth limit reached: 32`, in process | deployment-origin "Interceptor plugin's call on deployments-POST" |
| Background Responses create that the interceptor passes on | the call back creates the job | the call fails; a plugin that relays it gets the client `502` `Failed to receive response header from interceptor` (D5) | deployment-origin "Calls of an interceptor plugin" |
| Headers the interceptor sends back with its call | passed on: the `X-DIAL-OVERRIDE-NAME` it received reaches the deployment's origin unless the deployment has its own `overrideName` | dropped from the call: `X-DIAL-OVERRIDE-NAME`, `X-DIAL-DEPLOYMENT-ID`, the upstream, application and features headers (D5) | none: an origin plugin's call |
| A create call's body over `resources.maxSize` | `413` | not measured (D5) | none: an origin plugin's call |

## Effect per request

Per interceptor hop, an HTTP interceptor today against a plugin interceptor after, from the code:

| | HTTP interceptor (today) | Plugin interceptor (after) |
|---|---|---|
| Core passes | 2: the interceptor pass, the call-back pass | 2: the interceptor pass, the in-process child pass |
| HTTP requests | 2: Core to the interceptor, the interceptor to Core | 0 |
| Body in Core | the call-back pass parses the bytes it gets; a pass serializes when its chain changed the body | no parse in the child pass, which takes the plugin's tree; a child pass serializes once for the bytes its own hop sends (D4) |
| Redis, the interceptor's per-request key | write and delete; a read on the call back's authentication (again on the master when the replica misses it); a read on the master when the call-back pass mints its own key | write and delete |
| Token-stats spans | one per pass | one per pass |

Measured: the request counts by the ApiTests (no request reaches an HTTP interceptor, one analytics row); the CPU and
latency effect by the perf-environment A/B of tasks.md 5.1, with the `forward` sample, settings
`{"deployment": "interceptor"}`, as a pass-through interceptor against an HTTP one.

## Risks / Trade-offs

- [Plugin code on the event loop] An interceptor's plugin runs on Core's event loop for every request of every
  deployment it fronts, and a global interceptor for every request. A plugin that blocks stalls the loop. → The plugins
  doc states the rule, as for every plugin; nothing new guards it.
- [The chain's deployment called by name] On deployments-POST, a call that names the chain's own deployment while
  interceptors remain after the caller starts the chain again at the first interceptor, as an HTTP interceptor's call
  does today. In process the loop ends at the depth limit with `400` (deployment-origin "Chain's deployment called by
  name while interceptors remain"). → The docs tell plugin authors to go on with
  `/openai/deployments/interceptor/<action>`.
- [Background Responses] A plugin interceptor that declares `openaiResponses` and passes requests on fails every
  background create it fronts, a global one every background create (D5). → The interceptors doc says so; such a plugin
  answers background creates itself, or the interceptor declares no `openaiResponses`.
- [Rolling upgrade] An older Core rejects an interceptor with a plugin url. A pod of the older version keeps its
  previous config on a reload that holds one, or, under `config.onInvalidEntity: skip`, drops the interceptor and the
  deployments that list it. → The Migration Plan rolls Core out before the config is written.
- [No admin console hint] No `PluginTarget` names interceptors (D3), so the admin console cannot offer plugin entries
  on an interceptor by its hint. → Add the value when the console needs it; it is additive.

## Migration Plan

None for existing configs: what loads today loads unchanged. To use a plugin interceptor: roll this Core version out on
every pod, then write the `plugins` entry and the interceptor's plugin url. To roll back: write the interceptor's HTTP
url back, then roll Core back.

## Code map

- `ConfigPostProcessor.java:validatePluginReference`, `validateDeploymentPluginUrls`: remove the interceptor branches
  and `NO_PLUGIN_FOR_INTERCEPTOR`, so the blank-name rule runs for an interceptor; the `endpoint` /
  `responsesEndpoint` check and `validateOverridePaths` already do. Reached on every surface through `validateInterfaces`:
  `ConfigPostProcessor.java:processInterceptors`, `validateSingleInterceptor`, `ConfigResourceController.java:checkInterfaces`,
  `ConfigApplyService.java:applyManagedEntity`, `ConfigValidationService.java:validateOnly`.
- `BaseInterceptorController.java:sendRequest`: call `createProxyRequest(uri, plugin)` with
  `DeploymentEndpointUtil.resolvePlugin(context.getDeployment(), interfaceType(), translators)`, and drop the
  `PLUGIN_URL_PREFIX` failure. Unchanged and relied on: `handle` (the `503`), `handleRequestBody`,
  `handleProxyRequest` (headers, `API-KEY`, `X-DIAL-DEPLOYMENT-ID`, `Content-Length`), `handleProxyResponseError`,
  `handleProxyResponse`, `handleResponseError` (reset), `isErrorRowAllowed` (no row).
- `BaseDeploymentPostController.java:createProxyRequest(String, String)`, `setProcessedRequestBody` (keeps the tree for
  a plugin-served interface), `handleProxyConnectionError`, `finalizeRequest` (closes the hosts, invalidates the key),
  `interfaceType`.
- `ChatCompletionInterceptorController.java:buildUri`, `enrichProxyRequestHeaders`;
  `ResponsesInterceptorController.java:buildUri`, `interfaceType`; `anthropic/MessagesInterceptorController.java:buildUri`,
  `enrichProxyRequestHeaders`, `interfaceType`.
- `DeploymentEndpointUtil.java:resolvePlugin`, `resolveRequestUri`, `resolveResponseItemUri`, `resolveServingEndpoint`,
  `pluginName`.
- `ProxyClient.java:embedded`, `embeddedRequest` (its platform check reads applications only);
  `embedded/EmbeddedProxyRequest.java:send`, `watchClient`, `reset`;
  `embedded/EmbeddedProxyRequest.java:onAnswer`: take the client-gone branch (no finalize) only when the pass is not an
  interceptor's (`proxyContext.getDeployment() instanceof Interceptor`), so the failure reaches
  `BaseInterceptorController.handleProxyResponseError` (D6);
  `embedded/VertxHostDelegate.java:call` (the key is `parent.getProxyApiKeyData()`; `MAX_CALL_DEPTH`; the background
  refusal and the size check of D5); `embedded/EmbeddedServerRequest.java:DROPPED_HEADERS`.
- Over HTTP, for D5 and D6: `ResponsesController.java:proceedToDeployment`, `handleRequestBody` (a background job's
  key with the job TTL); `RouterDecisionFlow.java:writeRouterRow` (written by `finalizeRequest`).
- Chain continuation, relied on: `DeploymentPostController.java:handle`, `handleInterceptor`, `handleDeployment`;
  `ChatCompletionsController.java:dispatch`; `ResponsesController.java:dispatch`; `ResponseItemController.java:dispatch`;
  `anthropic/MessagesBaseController.java:dispatch`, `isChainContinuation`; `ProxyContext.java:hasNextInterceptor`,
  `isChildPass`; `ApiKeyData.java:isInterceptor`, `initFromContext`, `pathOf`; `DeploymentService.java:getInterceptors`,
  `isRunOn`.
- Plugin API Javadoc: `Plugin.java`, `HostDelegate.java:call`, `PluginTarget.java`. No signature changes.
- Tests: `config/TestOriginPluginProvider.java` (`X-Test-Call`, `X-Test-Call-Again`, `X-Test-Call-Method`,
  `X-Test-Call-Model`, `X-Test-Status`, `X-Test-Fail`, `X-Test-Hold`, `X-Test-Await-Cancel`, `failCreate`, `HOSTS`);
  `InterceptorPluginApiTest.java` (the request, answer, failure, client-gone and chain scenarios;
  `testNextInterceptorEachOnce` for D4);
  `EmbeddedOriginApiTest.java:testEmbeddedInterceptor`, `testInterceptorWithPluginBaseUrl`;
  `EmbeddedCallApiTest.java:testInterceptorNamingTranslatorWithPlugin`, `testCallAfterThePluginsPassEnded` (a kept
  host);
  `ResourceBaseTest.java:openRequest` (a client that leaves), `callThrough` (a call through a kept host), shared by
  `InterceptorPluginApiTest` and `EmbeddedCallApiTest`;
  `config/ConfigPostProcessorTest.java:testEmbeddedInterceptorAccepted`, `testInterceptorWithInlineTranslatorPluginAccepted`;
  `MessagesInterceptorApiTest.java:mapInterceptor` (an HTTP interceptor on `TestWebServer` that calls Core back).
