# Proposal

## Why

OpenAI and Azure OpenAI serve a Decisions API (`POST /v1/decisions`): for a shared `input` and a list of `questions` it
returns typed answers (predicate, choice, score) instead of text, and bills input tokens only. The OpenAI adapter
already forwards it, but Core has no interface or route for it, so a client cannot reach it through DIAL with limits,
upstream caching and prompt logs.

## What Changes

- A new interface type `openaiDecisions`, served at `POST /openai/v1/decisions` and pass-through only. A model
  declares it under `interfaces` as it declares `openaiResponses`, and one model may serve both. The origin receives
  `<base_url>/openai/v1/decisions`. An upstream's URL for it is its `baseUrl` plus `/v1/decisions` (the path of the
  API's own spec, with no `/openai` ingress segment, as for `openaiResponses`), or its own `endpoint`; no legacy field
  (`endpoint`, `responsesEndpoint`) serves it.
- The call is handled as any other generation call to a model: deployment lookup, role access, consent, the interface's
  `defaults` and `defaultHeaders`, the override name, a per-request key, and retries over the model's upstreams.
- Limits: token, request and cost limits and budgets are checked before the call and charged after it, from the
  answer's `usage` (`input_tokens`, cached and cache-write counts; output tokens are 0). The cost is the model's
  `pricing` applied to that usage, by the logic Responses uses: the `usage` field has the same schema. A counter the
  `usage` lacks counts as 0, also in a pricing decision tree.
- Upstream cache: with `autoCachingSupported` in the interface's features, Core hashes the items of `input` (a string
  counts as one item) as `prefix.body.input[i]`, looks up the upstream that cached the longest prefix, and sends
  `X-DIAL-CACHE-BREAKPOINT-PATH` to the origin. It stores the pin when the origin answers with
  `X-DIAL-CACHE-BREAKPOINT-PATH` and `X-DIAL-CACHE-EXPIRE-AT`, and honors `X-DIAL-CACHE-POLICY`. `questions` are not
  part of the prefix. A Decisions prefix and a Responses prefix of one model never share a pin.
- No streaming: the API has none. Core always reads the answer whole and forwards `stream` unchanged, so the origin's
  `400` for `stream: true` reaches the client.
- Prompt logs: every call writes an analytics row with `request.body`, `response.body`, token usage and price, under
  the same rules as other rows (secured callers, the 4 MiB cut, the writer-behind limit, error rows).
- `openaiDecisions` is declared and served as `openaiResponses` is, with no restriction by deployment kind and no extra
  config validation: a model, an application, and an alias or a router that reaches one, serve it, and a
  `translator`-mode entry for it is validated as for any interface. The listings advertise it through `interfaces`
  and `interface_configs` for every kind that lists them, with no `decisions_api` features flag.
- Operator docs: the interface key, the upstream path table and the override-path table in
  `docs/dynamic-settings/models.md`, the OpenAPI document, and the sample config.

**Out of scope**

- DIAL attachments and auto-sharing of DIAL URLs. Core neither collects nor grants access to files in a Decisions
  request, and the adapter does not resolve DIAL storage URLs either; a DIAL URL in `input_image.image_url` is forwarded
  unchanged.
- Interceptors. None run on this route, not even one that declares `openaiDecisions`.
- An unversioned `/openai/decisions` route.
- Client cache markers (`prompt_cache_breakpoint`) on a model with `cacheSupported` only. Explicit cache mode works
  with `autoCachingSupported`, where the adapter reports the marked item, which is one of Core's prefix paths.
- Pricing by cache-write TTL (`input_tokens_details.cache_write_tokens_details`). Both Responses and Decisions answers
  carry it and neither is priced by it today, so it is one separate change for both; Decisions inherits what Responses
  does.

**Known limitation.** A model has one `pricing`, so Decisions on a model that also serves Responses is charged at that
model's rates, in cost limits, budgets and the row's `price`. Token and request limits are per deployment too. To
price or limit Decisions on its own, declare an independent model for it, with its own name and the same upstreams.

## Capabilities

### New Capabilities
- `decisions-api`: `POST /openai/v1/decisions` as Core serves it: the call's checks and limits, the usage it is charged
  for, the upstream cache pin, the analytics row, and what the route does not do.

### Modified Capabilities
- `deployment-interfaces-config`: `openaiDecisions` joins the interface keys, the override-path keys
  (`postOpenaiDecisions`, no `{id}`) and the defaults rule (the entry's own `defaults` only); no legacy field serves it;
  it is advertised like the other types.
- `deployment-origin`: the upstream URL (`X-UPSTREAM-ENDPOINT`) Core sends for `openaiDecisions`.
- `app-to-model-accounting`: `POST /openai/v1/decisions` joins the routes that refuse a per-request key for a deployment
  closed to it, as `/openai/v1/responses` does.
- `request-routing`: `POST /openai/v1/decisions` joins the routed paths.
- `upstream-cache-affinity`: which request shape counts as the same prefix for `input` of a Decisions request.

## Impact

- Code: `config` (`InterfaceType`, `InterfacePathMapping`) and `server` (route, controller, request object, usage
  field table, override-path validation); every `switch` and list that enumerates the
  interface types is swept.
- Motivation: OpenAI's Decisions guide, Azure's Decisions how-to, and ai-dial-adapter-openai#613 (merged), which this
  change needs on the adapter side. Of the three asks behind it, this change covers limits (at the model's single
  pricing), upstream caching and prompt logs; it leaves per-interface pricing out.
- Dependencies: none on another change.
