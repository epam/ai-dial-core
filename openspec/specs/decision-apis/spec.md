# decision-apis Specification

## Purpose
The decision APIs as Core serves them: `openaiDecisions`, `geminiDecisions` and `typesafeSystemOne`, each a JSON request
naming the deployment in its body, forwarded pass-through to the origin of that deployment and answered with one JSON
body of typed answers. This covers the checks and limits of a call, the usage it is charged for, the upstream cache pin,
the analytics row and what the routes do not do. How the origin request is built is deployment-origin, URL and
override-path resolution is deployment-interfaces-config, and which request shape is the same prefix is
upstream-cache-affinity.

## Requirements

### Requirement: Decision API routes
Core SHALL serve each decision API at its route: `openaiDecisions` at `POST /openai/v1/decisions`, `geminiDecisions` at
`POST /gemini/v1beta/decisions` and `typesafeSystemOne` at `POST /typesafe/v1/systemone`. It SHALL select the deployment
from the body's `model`, forward the body to the origin the deployment's entry for the interface resolves to, under the
route, with `model` replaced by `overrideName` when the deployment has one, and relay the origin's status, headers and body.

#### Scenario: Forwarded under a base url
- **WHEN** model `m` declares `baseUrl: http://adapter` and `interfaces.openaiDecisions: {}`, and a client sends
  `POST /openai/v1/decisions` with `{"model": "m", "input": "hi", "questions": [{"type": "predicate", "name": "q", "instructions": "ok?"}]}`
- **THEN** the origin receives `POST http://adapter/openai/v1/decisions` with the client's body, a per-request `API-KEY`,
  a JSON `X-DIAL-DEPLOYMENT-FEATURES` and `X-DIAL-DEPLOYMENT-ID: m`, and the client receives the origin's answer

#### Scenario: Gemini Decisions forwarded
- **WHEN** model `gemini` declares `baseUrl: http://adapter` and `interfaces.geminiDecisions: {}`, and a client sends
  `POST /gemini/v1beta/decisions` with `{"model": "gemini", "input": "Is it billing?", "questions": {"billing": {"type": "noul"}}}`
- **THEN** the origin receives `POST http://adapter/gemini/v1beta/decisions` with the client's body and
  `X-DIAL-DEPLOYMENT-ID: gemini`, and the client receives the origin's answer

#### Scenario: TypeSafe System One forwarded
- **WHEN** model `s1` declares `baseUrl: http://adapter` and `interfaces.typesafeSystemOne: {}`, and a client sends
  `POST /typesafe/v1/systemone` with `{"model": "s1", "state": {"message": "Charged twice"}, "questions": {"is_billing": {"type": "noul"}}}`
- **THEN** the origin receives `POST http://adapter/typesafe/v1/systemone` with the client's body, and the client receives
  the origin's answer

#### Scenario: Override name
- **WHEN** a model serving `openaiDecisions` has `overrideName: real-m`
- **THEN** the origin body has `"model": "real-m"` and the request carries `X-DIAL-OVERRIDE-NAME: real-m`

#### Scenario: Override path
- **WHEN** the model declares `interfaces.openaiDecisions: {"base_url": "http://adapter", "overridePaths":
  {"postOpenaiDecisions": "/decide/{overrideName}"}}` and has `overrideName: real-m`
- **THEN** the origin receives `POST http://adapter/decide/real-m`

#### Scenario: Origin error relayed
- **WHEN** the origin answers `400` with a JSON error body
- **THEN** the client receives `400` with that body, and no limit is charged

### Requirement: Request body checks
On a decision API route Core SHALL answer `415` with body `Only application/json is supported` when `Content-Type` does
not contain `application/json`, `422` with body `Failed to receive body` when the body is not a JSON object, and `400`
with body `model is required` when `model` is missing or blank, each without contacting an origin.

#### Scenario: Wrong content type
- **WHEN** a client sends `POST /openai/v1/decisions` with `Content-Type: text/plain`
- **THEN** Core answers `415` with body `Only application/json is supported`

#### Scenario: Body not JSON
- **WHEN** a client sends the body `not-json`
- **THEN** Core answers `422` with body `Failed to receive body`

#### Scenario: No model
- **WHEN** a client sends `{"input": "hi", "questions": []}`
- **THEN** Core answers `400` with body `model is required`

### Requirement: Deployment must serve the decision API
When nothing serves the interface for the selected deployment (which url serves it, and the `503`, are
deployment-interfaces-config), Core SHALL answer that `503` with body `<title> not supported for this deployment type`,
the title being `OpenAI decisions`, `Gemini decisions` or `TypeSafe System One`. It SHALL answer `503` with body
`Upstream is missing required id` when the upstream chosen for the request has a missing or blank `id`.

#### Scenario: Only Responses declared
- **WHEN** model `m` declares only `interfaces.openaiResponses` and a client sends `POST /openai/v1/decisions` with `{"model": "m"}`
- **THEN** Core answers `503` with body `OpenAI decisions not supported for this deployment type` and sends nothing to an origin

#### Scenario: Gemini Decisions not served
- **WHEN** model `m` declares only `interfaces.openaiResponses` and a client sends `POST /gemini/v1beta/decisions` with `{"model": "m"}`
- **THEN** Core answers `503` with body `Gemini decisions not supported for this deployment type`

#### Scenario: Legacy fields do not serve a decision API
- **WHEN** model `m` declares only `endpoint` and `responsesEndpoint`
- **THEN** a request to `POST /openai/v1/decisions` for it is answered `503` with `OpenAI decisions not supported for this deployment type`

#### Scenario: Upstream without id
- **WHEN** the chosen upstream of the model declares no `id`
- **THEN** Core answers `503` with body `Upstream is missing required id` and sends nothing to the origin

### Requirement: Deployment kinds
Core SHALL serve a decision API for any deployment that declares its interface, whatever its kind, as it serves
`openaiResponses`: a model, an application, a router in proxy mode, a router in decision mode through the deployment it
chooses, and an alias through its target. The listings of a model, an application and a router SHALL advertise the
interface in `interfaces` when they serve it (deployment-interfaces-config, "Advertised interface types").

#### Scenario: Application
- **WHEN** application `app` declares `baseUrl: http://app` and `interfaces.openaiDecisions: {}`, and a client sends
  `POST /openai/v1/decisions` with `{"model": "app", ...}`
- **THEN** the application receives `POST http://app/openai/v1/decisions` with a per-request `API-KEY` and
  `X-DIAL-DEPLOYMENT-ID: app`

#### Scenario: Router in proxy mode
- **WHEN** `routers.r1` declares `baseUrl: http://router` and `interfaces.openaiDecisions: {}`, and a client sends
  `POST /openai/v1/decisions` with `{"model": "r1", ...}`
- **THEN** the router receives `POST http://router/openai/v1/decisions` and the client receives its answer

#### Scenario: Router in decision mode
- **WHEN** a router in decision mode declares `openaiDecisions` and answers a decide request with `{"candidates": ["m"]}`
- **THEN** the origin of `m` receives a body whose `model` is `m` (or its `overrideName`) and `X-DIAL-DEPLOYMENT-ID: m`

#### Scenario: Alias
- **WHEN** alias `quick` targets `models/m`, `m` serves `openaiDecisions`, and a caller allowed to use `quick` sends
  `POST /openai/v1/decisions` with `{"model": "quick", ...}`
- **THEN** the origin of `m` receives the request with `model` set to `m`, and the client receives its answer

#### Scenario: Listed for every kind
- **WHEN** a model, an application and a router each declare `baseUrl: http://x` and `interfaces.openaiDecisions: {}`,
  and a client sends `GET /v1/deployments`
- **THEN** the `interfaces` of each of the three lists `openaiDecisions`

#### Scenario: Listed for every decision API
- **WHEN** a model of `type: chat` declares `baseUrl: http://adapter` and `interfaces.typesafeSystemOne: {}`, and a client
  sends `GET /v1/deployments/<model>`
- **THEN** its `interfaces` is `["chat", "typesafeSystemOne"]`

### Requirement: No interceptors
Core SHALL run no interceptor on a decision API route, including an interceptor that declares the interface.

#### Scenario: Interceptor skipped
- **WHEN** model `m` declares `interfaces.openaiDecisions: {"base_url": "http://adapter"}` and `interceptors: ["i1"]`,
  `i1` declares `interfaces.openaiDecisions.base_url: http://guard`, and a client sends `POST /openai/v1/decisions` with `{"model": "m", ...}`
- **THEN** the origin of `m` receives the request and `http://guard` receives nothing

### Requirement: Limits checked before the call
Core SHALL check the caller's limits and budgets for the deployment before contacting the origin, as it does for chat
completions: a reached token, request or cost limit gives `429` with the DIAL error body and `retry-after`, and an
enforced budget that cannot pay gives the refusal spending-refusals states for routes other than Messages and Responses.

#### Scenario: Request limit reached
- **WHEN** the caller's role declares `limits.m.requestHour: 1` and the caller has already sent one Decisions request to
  `m` this hour
- **THEN** Core answers `429` with the DIAL error body and sends nothing to the origin

#### Scenario: Token limit reached
- **WHEN** the caller's role declares `limits.m.day: 100` and an earlier Decisions answer reported `usage.total_tokens: 1000`
- **THEN** the next request to `m` is answered `429` and sends nothing to the origin

### Requirement: Usage charged after the call
After a `200` answer Core SHALL read the token counters of the answer's `usage` object ("Usage counters"), charge the
caller's token and cost limits with them, and price them by the model's `pricing`. A decision-tree rate SHALL read the
same counters as `promptTokens`, `cachedReadTokens` and `cachedWriteTokens`.

#### Scenario: Cost with cached tokens
- **WHEN** model `m` has `pricing: {"unit": "token", "prompt": "0.000001", "completion": "0.000002", "cacheRead": "0.0000001"}`
  and an `openaiDecisions` answer reports `usage: {"input_tokens": 1000, "input_tokens_details": {"cached_tokens": 400,
  "cache_write_tokens": 0}, "output_tokens": 0, "total_tokens": 1000}`
- **THEN** the analytics row has `token_usage.prompt_tokens: 1000`, `token_usage.prompt_tokens_details.cached_tokens: 400`
  and `token_usage.deployment_price` `0.00064`

#### Scenario: Gemini cost with cached tokens
- **WHEN** model `gemini` has `pricing: {"unit": "token", "prompt": "0.000001", "cacheRead": "0.0000001"}` and a
  `geminiDecisions` answer reports `usage: {"total_input_tokens": 1000, "total_cached_tokens": 400, "total_output_tokens": 0,
  "total_tokens": 1000}`
- **THEN** the analytics row has `token_usage.prompt_tokens: 1000`, `token_usage.total_tokens: 1000` and
  `token_usage.deployment_price` `0.00064`, and 1000 tokens are charged to the caller's token limits

#### Scenario: Decision tree on cached tokens
- **WHEN** `pricing.prompt` is a tree testing `cachedReadTokens` greater than `0` and the `openaiDecisions` answer above arrives
- **THEN** the tree takes its `ifTrue` branch

#### Scenario: One pricing for every interface
- **WHEN** model `m` serves both `openaiResponses` and `openaiDecisions` with one `pricing`
- **THEN** a Decisions answer is priced by that `pricing`, as a Responses answer is

#### Scenario: Error answer charges nothing
- **WHEN** the origin answers `400`
- **THEN** no token or cost limit of the caller changes

### Requirement: Usage counters
Core SHALL read the tokens from the answer's `usage`: for `openaiDecisions` `input_tokens` (prompt), `output_tokens`,
`total_tokens`, `input_tokens_details.cached_tokens` and `cache_write_tokens`; for `geminiDecisions` `total_input_tokens`
(prompt), `total_output_tokens`, `total_tokens` and `total_cached_tokens`; for `typesafeSystemOne` `input_tokens`
(prompt), `output_tokens` and `total_tokens`.

#### Scenario: Gemini counters
- **WHEN** a `geminiDecisions` answer reports `usage: {"total_input_tokens": 1000, "total_cached_tokens": 400,
  "total_output_tokens": 0, "total_tokens": 1000}`
- **THEN** the analytics row has `token_usage.prompt_tokens: 1000`, `token_usage.prompt_tokens_details.cached_tokens: 400`
  and `token_usage.total_tokens: 1000`

### Requirement: Missing counters
A counter the `usage` object lacks SHALL count as `0` for the limits, the price and the decision-tree fields, so a
`pricing` tree testing it takes the branch a present zero would take. A total the `usage` object lacks SHALL count as
the prompt and the completion tokens together.

#### Scenario: Missing counters count as zero
- **WHEN** `pricing.prompt` is a tree testing `cachedReadTokens` less than `1` with `ifTrue` `0.000001` and `ifFalse`
  `0.000002`, and an `openaiDecisions` answer reports `usage: {"input_tokens": 100}`
- **THEN** the tree takes its `ifTrue` branch, and the analytics row has `token_usage.prompt_tokens: 100`,
  `token_usage.completion_tokens: 0`, `token_usage.total_tokens: 100` and `token_usage.deployment_price` `0.0001`

#### Scenario: System One answer without a total
- **WHEN** model `s1` has `pricing: {"unit": "token", "prompt": "0.000001"}` and a `typesafeSystemOne` answer reports
  `usage: {"input_tokens": 120, "output_tokens": 12}`
- **THEN** the analytics row has `token_usage.total_tokens: 132` and `token_usage.deployment_price` `0.00012`, and 132
  tokens are charged to the caller's token limits

### Requirement: Upstream cache header
With `autoCachingSupported` true in the features resolved for `openaiDecisions` or `geminiDecisions`, Core SHALL send the
origin `X-DIAL-CACHE-BREAKPOINT-PATH` with the path of the longest prefix of the request's `input`
(upstream-cache-affinity), and SHALL send the request to the upstream pinned for the longest prefix it knows. Without the
feature, and for `typesafeSystemOne` whatever its features, Core SHALL send no such header and use no pin.

#### Scenario: Header sent with the last item
- **WHEN** model `m` declares `interfaces.openaiDecisions.features.autoCachingSupported: true` and a client sends `input`
  with two items
- **THEN** the origin request carries `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[1]`

#### Scenario: Gemini header sent with the last item
- **WHEN** model `m` declares `interfaces.geminiDecisions.features.autoCachingSupported: true` and an upstream, and a client
  sends `POST /gemini/v1beta/decisions` with `input: ["a", "b"]`
- **THEN** the origin request carries `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[1]`

#### Scenario: Feature off
- **WHEN** `m` declares `interfaces.openaiDecisions: {}` without `autoCachingSupported`
- **THEN** the origin request carries no `X-DIAL-CACHE-BREAKPOINT-PATH`

#### Scenario: System One never cached
- **WHEN** model `m` declares `interfaces.typesafeSystemOne.features.autoCachingSupported: true` and an upstream, and a
  client sends `POST /typesafe/v1/systemone` with `state: ["a", "b"]`
- **THEN** the origin request carries no `X-DIAL-CACHE-BREAKPOINT-PATH`

### Requirement: Upstream cache pin
When the upstream answers `200` with `X-DIAL-CACHE-BREAKPOINT-PATH` naming a path of the request's prefixes, and the
feature of the previous requirement is on, Core SHALL pin that upstream for that prefix until the time
`X-DIAL-CACHE-EXPIRE-AT` gives. Without the feature the header SHALL pin nothing.

#### Scenario: Pin stored and used
- **WHEN** `m` has upstreams `up-a` (tier 0) and `up-b` (tier 1), a client sends `input` with `X-UPSTREAM-ID: up-b`, and
  `up-b` answers `200` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]` and a future `X-DIAL-CACHE-EXPIRE-AT`; the
  same caller then sends the same `input` with other `questions` and no `X-UPSTREAM-ID`
- **THEN** the second request goes to `up-b`, not to the balancer's pick `up-a`

#### Scenario: Header ignored without the feature
- **WHEN** `m` declares `interfaces.openaiDecisions: {}` without `autoCachingSupported` and an upstream answers with
  `X-DIAL-CACHE-BREAKPOINT-PATH`
- **THEN** Core stores no pin, so the next request with the same `input` is balanced as without one, which does not
  necessarily send it to that upstream

### Requirement: Analytics row
Core SHALL write one analytics row for every decision API request that reaches a deployment, with `request.body` the body
Core sent to the origin, `response.body`, `token_usage` and the price, under the rules of analytics-log for secured
callers, secured deployments, alias passes, the body size cut, the writer-behind limit and error rows.

#### Scenario: Row with bodies
- **WHEN** a caller with a key that is not `secured` gets a `200` answer from `m`
- **THEN** the row has `request.body` with `model` set to the override name, `response.body` with the answer, `deployment: "m"`
  and `token_usage`

#### Scenario: Secured caller
- **WHEN** the caller's key is `secured`
- **THEN** the row has no `request.body` or `response.body` and has every other field

#### Scenario: Origin error
- **WHEN** the origin answers `400`
- **THEN** one row is written with `response.status: "400"`

### Requirement: What the route leaves as sent
Core SHALL forward a request's `stream`, `prompt_cache_key`, `prompt_cache_options` and every URL in the body unchanged,
SHALL NOT grant the per-request key access to a file named in the body, and SHALL NOT serve `POST /openai/decisions`.

#### Scenario: Stream flag
- **WHEN** a client sends `"stream": true` and the origin answers `400`
- **THEN** the client receives that `400`

#### Scenario: Image URL
- **WHEN** a body carries an `input_image` with `image_url` naming a file in DIAL storage
- **THEN** the origin body carries the same URL, and the per-request key holds no read grant for that file

#### Scenario: Unversioned path
- **WHEN** a client sends `POST /openai/decisions`
- **THEN** Core answers `404` with body `Route is not found`
