# Proposal

## Why

An interceptor (a filter in front of a deployment: a guardrail, a PII mask, an audit log) can only be an HTTP service
today. Core rejects a plugin url on an interceptor, and fails the hop of one whose named translator has a plugin url. So
every interceptor hop costs an HTTP request out of Core and an HTTP call back into Core, with a key lookup in Redis,
even when the filter is a few lines of platform code that an origin plugin could run in process.

## What Changes

- Config: an interceptor accepts a plugin url (`dial-plugin://<name>[/<path>]`) wherever a model or an application
  does: its `baseUrl`, an `interfaces.<type>.base_url`, and a translator's `baseUrl`, inline or named. The rejection
  `A plugin is not supported for an interceptor` goes, so a blank plugin name is rejected as on a model
  (`A plugin name cannot be blank`); a name no `plugins` entry has is accepted and fails the hop at request time.
- Request: on every route that runs interceptors (deployments-POST `chat/completions`, `completions` and `embeddings`,
  `/openai/v1/chat/completions`, the Responses create on `/openai/v1/responses` and `/openai/responses` and its item
  operations, Anthropic Messages), Core hands the interceptor hop to the plugin in process with what an HTTP
  interceptor gets, and relays the plugin's answer as it relays an HTTP interceptor's, failure answers and client-gone
  handling included (design D6).
- Chain: the plugin goes on along the chain by calling Core through its host (`HostDelegate.call`) on the paths an
  HTTP interceptor calls back on. Its calls carry the interceptor's per-request key, so they reach the next interceptor,
  and after the last one the deployment the client called. A plugin may answer without calling, as a guard that
  blocks does. Chains that mix HTTP and plugin interceptors work in either order, and a loop of in-process calls stops
  at the existing depth limit of 32. The calls are an origin plugin's calls: a background Responses create a plugin
  passes on fails, and the headers Core sets for an origin are dropped from them (design D5).
- Unchanged: which interceptors a route runs or skips, the `503` of an interceptor with nothing serving its interface,
  limits, analytics rows (none for an interceptor's pass), token-stats spans, the per-request key of the hop, and the
  plugin lifecycle.
- `aidial-core-plugin-api` gains the `PluginTarget` value `INTERCEPTOR`, additive (design D3), so a provider that
  keeps the default lists `interceptor` in `GET /v1/admin/plugin-providers`. Its Javadoc names interceptors.

Out of scope:
- The smaller filter contract the issue also asks about: a plugin that rewrites the request or the answer inside one
  pass, with no child pass. It is a follow-up change, after this one; this change does not design it.
- A platform-only rule for interceptors: interceptors are config entities, bound to the `platform` bucket only, so no
  user can write one.
- The `forward` sample plugin: unchanged.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-interfaces-config`: removes "No embedded interceptors"; adds "Plugin url on an interceptor" and "Route
  rules for a plugin interceptor".
- `deployment-origin`: adds "Interceptor plugin request", "Interceptor plugin on every intercepted route",
  "Interceptor plugin answer", "Interceptor plugin failure",
  "Client gone from an interceptor plugin", "Interceptor plugin failing after its client left", "Chain continued from
  an interceptor plugin", "Interceptor plugin's call on deployments-POST" and "Calls of an interceptor plugin".
- `plugin-registry`: modifies "Plugin targets are a hint" to name interceptors, and "Plugin providers listing" to
  list `interceptor` among the default targets.

## Impact

- Issue [#2262](https://github.com/epam/ai-dial-core/issues/2262) "Plugins: interceptors served by a plugin". Covers
  its first point: an interceptor served by a plugin with the contract an HTTP interceptor has, the chain, limits and
  analytics rows unchanged, except for the calls' differences of design D5. Leaves out its second point, whether filters that only rewrite the request or the answer
  get a smaller contract: the follow-up change. Context: the non-goal "Embedded interceptors" of the archived change
  `2026-11-02-embedded-origin`.
- Supersedes: 2026-11-02-embedded-origin D2 (interceptor hops stay HTTP)
- Supersedes: 2026-11-02-embedded-origin D8 (an interceptor cannot be embedded)
- Supersedes: 2026-11-11-plugin-not-a-mode D3 (a plugin on an interceptor is rejected; its hop is always HTTP)
- Supersedes: 2026-11-13-plugin-base-url D3 (a plugin url on an interceptor is rejected)
- Code: `server` module only: `ConfigPostProcessor` (validation), `BaseInterceptorController` (the hop) and
  `EmbeddedProxyRequest` (the pass's end when the client left). The `aidial-core-plugin-api` module gets Javadoc only.
- Config: no new field. Configs that load today load unchanged; ones rejected today for a plugin url on an
  interceptor load.
- Records: none new.
- Docs: `docs/dynamic-settings/interceptors.md`, `docs/dynamic-settings/plugins.md`, the plugin API Javadoc
  (`Plugin`, `HostDelegate`, `PluginTarget`).
