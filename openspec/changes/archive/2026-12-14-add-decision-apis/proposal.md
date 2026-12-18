# Proposal

## Why

OpenAI (and Azure OpenAI), Gemini and TypeSafe (also served by Microsoft Foundry and Databricks) each serve a decision
API: for a shared input and a set of typed questions it returns typed answers (a probability, a choice, a score) instead
of text, and bills input tokens. The adapters can forward them, but Core has no interface or route for them, so a client
cannot reach them through DIAL with limits, pricing, upstream caching and prompt logs.

The three APIs have the same shape: a JSON request naming the model in its body, one JSON answer with a `usage` object.
What differs between them (route, upstream path, where the usage counters are) is data, so Core declares each as an interface
definition and serves every definition with the same code.

## What Changes

- Three pass-through interface types, each declared as an interface definition:

  | Interface | Route | Upstream path | Usage counters | Cached prefix |
  |---|---|---|---|---|
  | `openaiDecisions` | `POST /openai/v1/decisions` | `/v1/decisions` | `usage.input_tokens`, `output_tokens`, `total_tokens`, `input_tokens_details.cached_tokens`, `cache_write_tokens` | items of `input` |
  | `geminiDecisions` | `POST /gemini/v1beta/decisions` | `/v1beta/decisions` | `usage.total_input_tokens`, `total_output_tokens`, `total_tokens`, `total_cached_tokens` | items of `input` |
  | `typesafeSystemOne` | `POST /typesafe/v1/systemone` | `/v1/systemone` | `usage.input_tokens`, `output_tokens`, `total_tokens` | none |

  A deployment declares one under `interfaces` as it declares `openaiResponses`; the origin receives `<base_url>` plus
  the route. An upstream's URL for it is its `baseUrl` plus the upstream path, or its entry's own `endpoint`; no legacy
  field serves it. A provider serving the API under a path prefix is reached with a `baseUrl` ending in it: Azure OpenAI
  `/openai`, Microsoft Foundry `/providers/microsoft`, Databricks `/ai-gateway/typesafe`. Override-path keys are
  `postOpenaiDecisions`, `postGeminiDecisions` and `postTypesafeSystemOne`, with no `{id}`.
- Every decision API is handled as any other generation call: deployment lookup, role access, consent, the interface's
  `defaults` and `defaultHeaders`, the override name, a per-request key, retries over the model's upstreams. A model, an
  application, a router (both modes) and an alias serve it; the listings advertise it in `interfaces` and
  `interface_configs`.
- Limits: token, request and cost limits and budgets are checked before the call and charged after it from the answer's
  usage counters, priced by the model's `pricing`. A counter the answer lacks counts as 0, also in a pricing decision
  tree; a total it lacks is the prompt and the completion tokens together, so token limits are charged for an API that
  reports no total.
- Upstream cache: with `autoCachingSupported`, Core hashes the items of `input` as `prefix.body.input[i]`, pins the
  upstream that cached the longest prefix and honors `X-DIAL-CACHE-POLICY`. A prefix of one API never shares a pin with
  a prefix of another.
- Every call writes an analytics row with the bodies, the token usage and the price.
- Operator docs: the decision APIs in `docs/dynamic-settings/models.md` and the other pages that list interface types,
  and the OpenAPI document.

**Out of scope**

- Streaming (none of the APIs has it), interceptors (none run on these routes), DIAL attachments (a DIAL URL in the body
  is forwarded unchanged and the per-request key gets no grant), an unversioned `/openai/decisions` route.
- Definitions in the dynamic config, and the built-in interfaces as definitions (epic #2190).
- Pricing by cache-write TTL, and pricing by a quantity other than tokens.

**Known limitation.** A model has one `pricing`, so a decision API on a model that also serves Responses is charged at
that model's rates; token and request limits are per deployment too. To price or limit it alone, declare an independent
model with the same upstreams.

## Capabilities

### New Capabilities
- `decision-apis`: the decision API routes as Core serves them: checks, limits, usage, the upstream cache pin, the
  analytics row and what the routes do not do.

### Modified Capabilities
- `deployment-interfaces-config`: the three keys join the interface keys, the override-path keys and their validation,
  and the defaults rule; no legacy field serves them.
- `deployment-origin`: the upstream URL and credentials Core sends for each decision API.
- `app-to-model-accounting`: the decision API routes refuse a per-request key for a deployment closed to it.
- `request-routing`: the three routes join the routed paths.
- `upstream-cache-affinity`: the prefix of a decision API request, and that prefixes of two APIs never share a pin.

## Impact

- Code: `config` (the interface definition, its list, a sealed supertype of the built-in interface types and the
  definitions) and `server` (one controller and one request object serving every definition; the services that resolve
  something per interface take the supertype).
- Motivation: OpenAI's Decisions guide, the Gemini Decisions API reference, TypeSafe's System One reference and
  ai-dial-adapter-openai#613. Toward epic #2190 ("Custom interfaces") this covers, in code rather than in config, the part
  of its issues 01 (serve a new API surface) and 03 (usage quantities) that token-billed JSON APIs need; the rest of the
  epic is left out.
- Dependencies: an adapter serving each route; none on another change.
