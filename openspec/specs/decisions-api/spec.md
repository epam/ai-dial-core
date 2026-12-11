# decisions-api Specification

## Purpose
The OpenAI Decisions interface as Core serves it: `POST /openai/v1/decisions` forwarded to the origin of the deployment
the body names, the checks and limits of the call, the usage it is charged for, the upstream cache pin and the analytics
row. How the origin request is built is deployment-origin, URL and override-path resolution is
deployment-interfaces-config, and which request shape is the same prefix is upstream-cache-affinity.

## Requirements

### Requirement: Create route
Core SHALL answer `POST /openai/v1/decisions` by selecting the deployment from the body's `model` and forwarding the body
to the origin the `openaiDecisions` interface resolves to, with `model` replaced by `overrideName` when the deployment
has one. The origin answer SHALL be relayed with its status, headers and body.

#### Scenario: Forwarded under a base url
- **WHEN** model `m` declares `baseUrl: http://adapter` and `interfaces.openaiDecisions: {}`, and a client sends
  `POST /openai/v1/decisions` with `{"model": "m", "input": "hi", "questions": [{"type": "predicate", "name": "q", "instructions": "ok?"}]}`
- **THEN** the origin receives `POST http://adapter/openai/v1/decisions` with the client's body, a per-request `API-KEY`,
  a JSON `X-DIAL-DEPLOYMENT-FEATURES` and `X-DIAL-DEPLOYMENT-ID: m`, and the client receives the origin's answer

#### Scenario: Override name
- **WHEN** the same model has `overrideName: real-m`
- **THEN** the origin body has `"model": "real-m"` and the request carries `X-DIAL-OVERRIDE-NAME: real-m`

#### Scenario: Override path
- **WHEN** the model declares `interfaces.openaiDecisions: {"base_url": "http://adapter", "overridePaths":
  {"postOpenaiDecisions": "/decide/{overrideName}"}}` and has `overrideName: real-m`
- **THEN** the origin receives `POST http://adapter/decide/real-m`

#### Scenario: Origin error relayed
- **WHEN** the origin answers `400` with a JSON error body
- **THEN** the client receives `400` with that body, and no limit is charged

### Requirement: Request body checks
Core SHALL answer `415` with body `Only application/json is supported` when `Content-Type` does not contain
`application/json`, `422` with body `Failed to receive body` when the body is not a JSON object, and `400` with body
`model is required` when `model` is missing or blank, each without contacting an origin.

#### Scenario: Wrong content type
- **WHEN** a client sends `POST /openai/v1/decisions` with `Content-Type: text/plain`
- **THEN** Core answers `415` with body `Only application/json is supported`

#### Scenario: Body not JSON
- **WHEN** a client sends the body `not-json`
- **THEN** Core answers `422` with body `Failed to receive body`

#### Scenario: No model
- **WHEN** a client sends `{"input": "hi", "questions": []}`
- **THEN** Core answers `400` with body `model is required`

### Requirement: Deployment must serve Decisions
When nothing serves `openaiDecisions` for the selected deployment (which url serves it, and the `503`, are
deployment-interfaces-config), Core SHALL answer that `503` with body `OpenAI decisions not supported for this
deployment type`, as it does for Responses with `OpenAI responses not supported for this deployment type`. It SHALL
answer `503` with body `Upstream is missing required id` when the upstream chosen for the request has a missing or
blank `id`, as it does for Responses.

#### Scenario: Only Responses declared
- **WHEN** model `m` declares only `interfaces.openaiResponses` and a client sends `POST /openai/v1/decisions` with `{"model": "m"}`
- **THEN** Core answers `503` with body `OpenAI decisions not supported for this deployment type` and sends nothing to an origin

#### Scenario: Legacy fields do not serve Decisions
- **WHEN** model `m` declares only `endpoint` and `responsesEndpoint`
- **THEN** the same request is answered `503` with the same body

#### Scenario: Upstream without id
- **WHEN** the chosen upstream of the model declares no `id`
- **THEN** Core answers `503` with body `Upstream is missing required id` and sends nothing to the origin

### Requirement: Deployment kinds
Core SHALL serve `openaiDecisions` for any deployment that declares it, whatever its kind, as it serves
`openaiResponses`: a model, an application, a router in proxy mode, a router in decision mode through the deployment it
chooses, and an alias through its target. The listings of a model, an application and a router SHALL advertise
`openaiDecisions` in `interfaces` when they serve it (deployment-interfaces-config, "Advertised interface types").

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
- **WHEN** a router in decision mode declares `openaiDecisions` and answers a decide request with
  `{"candidates": ["m"]}`
- **THEN** the origin of `m` receives a body whose `model` is `m` (or its `overrideName`) and `X-DIAL-DEPLOYMENT-ID: m`

#### Scenario: Alias
- **WHEN** alias `quick` targets `models/m`, `m` serves `openaiDecisions`, and a caller allowed to use `quick` sends
  `POST /openai/v1/decisions` with `{"model": "quick", ...}`
- **THEN** the origin of `m` receives the request with `model` set to `m`, and the client receives its answer

#### Scenario: Listed for every kind
- **WHEN** a model, an application and a router each declare `baseUrl: http://x` and `interfaces.openaiDecisions: {}`,
  and a client sends `GET /v1/deployments`
- **THEN** the `interfaces` of each of the three lists `openaiDecisions`

### Requirement: No interceptors
Core SHALL run no interceptor on `POST /openai/v1/decisions`, including an interceptor that declares `openaiDecisions`.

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
- **WHEN** the caller's role declares `limits.m.day: 100` and an earlier Decisions answer reported `usage.total_tokens: 120`
- **THEN** the next request to `m` is answered `429` and sends nothing to the origin

#### Scenario: No budget
- **WHEN** `spendingLimits.mode` is `enforce` and no budget can pay for a JWT caller's call to `m`
- **THEN** Core answers `403` with `error.code` `no_budget` and sends nothing to the origin

### Requirement: Usage charged after the call
After a `200` answer Core SHALL read the last `usage` object of the body (`input_tokens` as prompt tokens,
`output_tokens` as completion tokens, `total_tokens`, and `input_tokens_details.cached_tokens` and `cache_write_tokens`
as cache-read and cache-write tokens), charge the caller's token and cost limits with it, and price it by the model's
`pricing`. A decision-tree rate SHALL read the same counters as `cachedReadTokens`, `cachedWriteTokens` and `promptTokens`.

#### Scenario: Cost with cached tokens
- **WHEN** model `m` has `pricing: {"unit": "token", "prompt": "0.000001", "completion": "0.000002", "cacheRead": "0.0000001"}`
  and the answer reports `usage: {"input_tokens": 1000, "input_tokens_details": {"cached_tokens": 400, "cache_write_tokens": 0},
  "output_tokens": 0, "total_tokens": 1000}`
- **THEN** the analytics row has `token_usage.prompt_tokens: 1000`, `token_usage.prompt_tokens_details.cached_tokens: 400`
  and `token_usage.deployment_price` `0.00064`

#### Scenario: Decision tree on cached tokens
- **WHEN** `pricing.prompt` is a tree testing `cachedReadTokens` greater than `0` and the same answer arrives
- **THEN** the tree takes its `ifTrue` branch

#### Scenario: One pricing for every interface
- **WHEN** model `m` serves both `openaiResponses` and `openaiDecisions` with one `pricing`
- **THEN** a Decisions answer is priced by that `pricing`, as a Responses answer is

#### Scenario: Error answer charges nothing
- **WHEN** the origin answers `400`
- **THEN** no token or cost limit of the caller changes

### Requirement: Missing counters count as zero
A counter the `usage` object lacks SHALL count as `0` for the limits, the price and the decision-tree fields, so a
`pricing` tree testing it takes the branch a present zero would take.

#### Scenario: Missing counters count as zero
- **WHEN** `pricing.prompt` is a tree testing `cachedReadTokens` less than `1` with `ifTrue` `0.000001` and `ifFalse`
  `0.000002`, and the answer reports `usage: {"input_tokens": 100}`
- **THEN** the tree takes its `ifTrue` branch, and the analytics row has `token_usage.prompt_tokens: 100`,
  `token_usage.completion_tokens: 0`, `token_usage.total_tokens: 0` and `token_usage.deployment_price` `0.0001`

### Requirement: Upstream cache header
With `autoCachingSupported` true in the features resolved for `openaiDecisions`, Core SHALL send the origin
`X-DIAL-CACHE-BREAKPOINT-PATH` with the path of the longest prefix of the request's `input` (upstream-cache-affinity), and
SHALL send the request to the upstream pinned for the longest prefix it knows. Without the feature Core SHALL send no
such header and use no pin.

#### Scenario: Header sent with the last item
- **WHEN** model `m` declares `interfaces.openaiDecisions.features.autoCachingSupported: true` and a client sends `input`
  with two items
- **THEN** the origin request carries `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[1]`

#### Scenario: Feature off
- **WHEN** `m` declares `interfaces.openaiDecisions: {}` without `autoCachingSupported`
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
Core SHALL write one analytics row for every `POST /openai/v1/decisions` that reaches a deployment, with
`request.body` the body Core sent to the origin, `response.body`, `token_usage` and the price, under the rules of
analytics-log for secured callers, secured deployments, alias passes, the body size cut, the writer-behind limit and error rows.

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
