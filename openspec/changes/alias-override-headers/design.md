# Design

## Context

An alias pass forwards a call to the alias's target, which runs as a second pass. Before it forwards, the pass
applies the alias's `defaultHeaders` the way every deployment's are applied: each header is added to the incoming
request under a name the request does not carry yet. The headers land on the incoming request, so the target pass
reads them as if the client had sent them, and a decide request of a router behind the alias carries them. A value
the client sent is never replaced. A stored alias keeps `defaultHeaders` among its few fields, and an alias of type
`toolset` has none, because its calls do not go through that step.

## Decisions

### D1. A second map, `overrideHeaders`, and `defaultHeaders` keeps its meaning
`defaultHeaders` means the same on every deployment: a default the client may replace. An alias that must fix a
header says so with another field, so no existing alias changes, and the name tells which of the two wins.

**Rejected: an alias's `defaultHeaders` always replace the client's value** - a behaviour change for every alias that
declares them, and a "default" that is not one on this entity only.
**Rejected: Core drops the client's value of some headers (a reserved prefix)** - Core would have to know which
headers a router reads; a router called directly, and a client that steers it on purpose, would stop working.
**Rejected: a flag that turns all `defaultHeaders` of an alias into overrides** - one alias may need both kinds.
**Rejected: Core puts the name of the called alias on a router's decide request** - no config field, and nothing a
client or an interceptor can change; but it serves a router target only, and the router would have to know the
names of the aliases in front of it.

### D2. The override is applied where the default is, after it
The same step sets both on the incoming request: first `defaultHeaders` under the names the request lacks, then
`overrideHeaders` under every name they declare. So an override wins over the client's value and over a default of
the same name, and everything downstream (the target pass, the decide request, the forward to an origin) works as
for a default.

**Rejected: refusing a name declared in both maps** - a validation and a message for a case with an obvious reading.

### D3. Core checks no header name
As for `defaultHeaders`. The alias is written by an admin, and the headers are applied after the request is
authenticated: the target pass takes the caller from the per-request key, not from a header. A header Core does not
forward from a client (the key, the trace and hop-by-hop headers) is not forwarded as an override either.

**Rejected: a list of names an alias may not set** - no name is known to need it, and `defaultHeaders` has none.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| An alias declares `overrideHeaders` | the config file load fails, a `PUT` answers `400` (unknown field) | the alias pass sets them over the client's value | deployment-aliases "Override headers of an alias" |
| A stored alias with `overrideHeaders` | `400` | kept and returned; `400` when non-empty on a toolset alias | deployment-aliases "Alias in public storage", "Stored alias validated on write" |
| A default and an override of the same name | - | the override is set, the default is not | deployment-aliases "Default headers of an alias" |
| Listing entry of an alias with `overrideHeaders` | - | shows none of them | deployment-aliases "Content of an alias entry" |

## Effect per request

None: an alias without `overrideHeaders` runs the same code. One with them sets a few headers on the request it
already holds.

## Risks / Trade-offs

- The override holds only for calls through the alias. A caller who may call the target directly still sends any
  value, so the target has to be closed to those callers for the header to be trusted, and every alias over that
  target has to declare the header: Core does not check either.
- An interceptor in front of the target receives the request after the override and can change or drop the header:
  a router behind global interceptors decides in the pass that comes back from them.
- A target that reads the header on a request that takes no override (a feature request, an MCP call) gets the
  client's value.
- The headers are set on the incoming request and stay there. When a router chooses an alias with `overrideHeaders`
  and that candidate fails, the next candidate, the next decide request and the notice of a broken stream carry that
  alias's value in place of what the request held: the client's value, or the override of the alias the router was
  called through. A failed candidate's `defaultHeaders` stay too, today and after, but only under a name the request
  lacked. So an alias that a router may choose must not override a header the router reads: Core does not check
  this, and putting the headers back between candidates is out of scope.
- What Core records from the alias pass's request after this step shows the alias's value, not the client's: the
  request headers and the conversation id of the pass's analytics row. The alias pass's trace span keeps the
  conversation id the client sent, because it is read when the request arrives.
- An override of `X-CONVERSATION-ID` or `X-JOB-TITLE` does not reach the per-request key. Core copies these two
  headers into the key before this step, and every key further down inherits the copy. The target pass sees the
  override on its request; a pass further down whose request lacks the header, such as a model an application
  calls, reads the client's value from the key.
- An override, like a default, travels to every origin downstream: an interceptor, the decide request, the chosen
  deployment. It is no place for a credential.
- An admin can replace a header a client relies on, such as a conversation id. That is what the field is for; the
  documentation says so.

## Migration Plan

none for existing aliases. `overrideHeaders` is a new field of an alias: a node of an earlier version rejects a config
file that declares it and cannot read a stored alias that has it. Set it after every node runs this version, and
remove it before rolling back.

## Code map

- Entity: `Alias.java` (the field, next to `presentAs`); `Deployment.java:defaultHeaders` for the null handling to copy.
- Alias pass: `AliasPasses.java:build` (where `defaultHeaders` go on the pass), `AliasPass.java:getAlias`,
  `AliasApplicationPass.java`.
- Applying: `ApplyDefaultDeploymentSettingsFn.java:applyDefaultHeaders`, `ApplyDefaultDeploymentSettingsFn.java:applyDefaults`.
  Every interface's chain builds this step itself (`BaseChatCompletionController.java`, which also serves legacy
  completions and embeddings, `ResponsesController.java`, `MessagesBaseController.java`, `MessagesController.java`),
  so the override belongs in the step, not in a chain. `ChatCompletionInterceptorController.java` and
  `ResponsesInterceptorController.java` build it too, and an alias pass never reaches them.
- The key's copy of two headers: `ApiKeyData.java:collectHttpHeaders`, read back by `ProxyContext.java:getRequestHeader`
  (unchanged).
- On to the target: `BaseDeploymentPostController.java:sendProxyRequest` copies the request's headers and
  `ProxyClient.java:aliasTarget` hands them to the target pass (unchanged).
- Stored alias: `StoredAliases.java` (`FIELDS`, `SPELLINGS`, `fromRequest` with its `400` message, `toJson`); the field
  lists in the OpenAPI annotations of `ConfigResourceController.java`. `MergedConfigStore.java:addBlobEntity` rebuilds a
  platform alias through `StoredAliases.java:toJson` on reload, so a field `toJson` misses is lost only then.
- Listing: `AliasPasses.java:view` copies no headers (unchanged).
- Decide request: `RouterDecisionClient.java:routerHeaders` (copies the request's headers; unchanged).
- Routes without default headers, unchanged: `DeploymentFeatureController.java`, `McpProxyController.java`,
  `ResponseItemController.java` (the requests for a stored response).
- Tests: `AliasApiTest` and `RouterDecisionApiTest` (the default headers cases: "Header reaches the decide request",
  "Client value kept"), `AliasPublicApiTest`, `AliasPlatformApiTest`, `StoredAliasesTest`; fixtures
  `dial-config/aliases.json`, `dial-config/router-decision.json`.
- Docs: `docs/dynamic-settings/aliases.md`. `docs/open_api_core.yaml` is generated from the annotations by the
  `generate_openai_spec` job of the PR.
