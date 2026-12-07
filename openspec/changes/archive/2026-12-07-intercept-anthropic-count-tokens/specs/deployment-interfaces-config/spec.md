## REMOVED Requirements

### Requirement: Interceptors on the Anthropic Messages route
**Reason**: It kept `POST /anthropic/v1/messages/count_tokens` free of interceptors. Its rules move to "Interceptors
on Anthropic messages and token counting", which runs the chain on both paths.
**Migration**: An interceptor that serves `anthropicMessages` must also answer
`POST <base_url>/anthropic/v1/messages/count_tokens`; one with nothing to check on a count sends it on unchanged. No
released config is affected.

## ADDED Requirements

### Requirement: Interceptors on Anthropic messages and token counting
On `POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens`, Core SHALL run the called
deployment's interceptors that serve `anthropicMessages`, in chain order, and skip the others. Core SHALL send each one
the request body as `POST` to its Anthropic URL plus the ingress path or its override path, with `X-DIAL-DEPLOYMENT-ID`
naming the called deployment, a per-request key as `API-KEY`, and the client's `Authorization` only when the interceptor sets
`forwardAuthToken`.

#### Scenario: Interceptor with an Anthropic interface
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["i1"]`,
  `i1` declares `interfaces.anthropicMessages.base_url: http://guard`, and a client sends
  `POST /anthropic/v1/messages` with body `model: m`
- **THEN** `i1` receives `POST http://guard/anthropic/v1/messages` with the client's body,
  `X-DIAL-DEPLOYMENT-ID: m` and a per-request key, and `http://adapter` receives nothing until `i1` calls Core back

#### Scenario: Interceptor without an Anthropic interface
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["chat-only"]`,
  `chat-only` declares only `endpoint`, and a client sends `POST /anthropic/v1/messages` with body `model: m`
- **THEN** Core sends the request to `http://adapter/anthropic/v1/messages`, and `chat-only` receives nothing

#### Scenario: Skipped interceptor in the middle of a chain
- **WHEN** model `m` has `interceptors: ["i1", "chat-only", "i2"]`, `i1` and `i2` declare pass-through
  `interfaces.anthropicMessages` with a URL and `chat-only` declares only `endpoint`, and a client sends
  `POST /anthropic/v1/messages` with body `model: m`
- **THEN** the request reaches `i1`, then `i2` when `i1` calls Core back, then `m` when `i2` calls Core back

#### Scenario: Client's bearer token stays with Core
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` serves `anthropicMessages` and does not set `forwardAuthToken`,
  and a client sends `POST /anthropic/v1/messages` with body `model: m` and `Authorization: Bearer <DIAL API key>`
- **THEN** `i1` receives the request with a per-request key as `API-KEY` and no `Authorization` header

#### Scenario: Interceptor that asks for the bearer token
- **WHEN** the same request is sent for a model whose Anthropic interceptor sets `forwardAuthToken: true`
- **THEN** that interceptor receives the client's `Authorization` header

#### Scenario: Token counting is intercepted
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["i1"]`,
  `i1` declares `interfaces.anthropicMessages.base_url: http://guard`, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** `i1` receives `POST http://guard/anthropic/v1/messages/count_tokens` with the client's body,
  `X-DIAL-DEPLOYMENT-ID: m` and a per-request key, `http://adapter` receives nothing until `i1` calls Core back, and
  the client gets the answer `i1` relays

#### Scenario: Token counting skips an interceptor without an Anthropic interface
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["chat-only"]`,
  `chat-only` declares only `endpoint`, and a client sends `POST /anthropic/v1/messages/count_tokens` with body
  `model: m`
- **THEN** Core sends the request to `http://adapter/anthropic/v1/messages/count_tokens`, and `chat-only` receives
  nothing

#### Scenario: Interceptor's override path for token counting
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` declares `interfaces.anthropicMessages: {"base_url":
  "http://guard", "overridePaths": {"postAnthropicMessagesCountTokens": "/v1/count"}}`, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** `i1` receives `POST http://guard/v1/count`

#### Scenario: Interceptor's defaults on token counting
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` declares `interfaces.anthropicMessages: {"base_url":
  "http://guard", "defaults": {"system": "guarded"}}`, and a client sends `POST /anthropic/v1/messages/count_tokens`
  with body `model: m` and no `system`
- **THEN** `i1` receives the body with `system: "guarded"`

### Requirement: Defaults on a token count
On `POST /anthropic/v1/messages/count_tokens`, Core SHALL add from `anthropicMessages.defaults`, the interceptor's and
the deployment's, only the top-level fields Anthropic's token count takes: `model`, `messages`, `system`, `tools`,
`tool_choice`, `thinking`, `cache_control`, `output_config`, `output_format`, `speed`, `mcp_servers`,
`context_management`, `compaction` and `billing_policy`.

#### Scenario: A generation default stays out of a count
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` declares `interfaces.anthropicMessages: {"base_url":
  "http://guard", "defaults": {"system": "guarded", "temperature": 0.5}}`, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m` and neither `system` nor `temperature`
- **THEN** `i1` receives the body with `system: "guarded"` and no `temperature`

## MODIFIED Requirements

### Requirement: Route rules for a plugin interceptor
On every route, Core SHALL run or skip an interceptor whose interface resolves to a plugin url by the rules it applies
to one with an HTTP url ("Interceptors on Anthropic messages and token counting", "Interceptors on the other routes",
"Anthropic interface of an interceptor"). An interceptor whose plugin url names no `plugins` entry SHALL run, and its
pass SHALL fail as "Interceptor plugin failure" (deployment-origin) states.

#### Scenario: Chat-only plugin interceptor on the Responses API
- **WHEN** model `m` declares `interfaces.openaiChatCompletions.base_url: http://adapter`,
  `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["pi"]`, `pi` declares only
  `interfaces.openaiChatCompletions: {"base_url": "dial-plugin://p1"}`, `plugins.p1` is of id `test-origin`, and a
  client sends `POST /openai/v1/responses` with `"model": "m"`
- **THEN** Core sends the request to `http://adapter/openai/v1/responses`, and the plugin receives nothing

#### Scenario: Translated Anthropic entry with a plugin is skipped
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["pi"]`, `pi`
  declares `interfaces.anthropicMessages: {"mode": "translator", "translator": {"out": "openaiChatCompletions",
  "baseUrl": "dial-plugin://p1"}}`, and a client sends `POST /anthropic/v1/messages` with body `model: m`
- **THEN** Core sends the request to `http://adapter/anthropic/v1/messages`, and the plugin receives nothing
