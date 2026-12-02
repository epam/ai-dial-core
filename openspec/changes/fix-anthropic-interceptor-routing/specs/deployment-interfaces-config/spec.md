## MODIFIED Requirements

### Requirement: Interceptors on the Anthropic Messages route
On `POST /anthropic/v1/messages`, Core SHALL run the called deployment's interceptors that serve `anthropicMessages`,
in chain order, and skip the others. Core SHALL send each one the request body as `POST` to its Anthropic
URL plus the ingress path, with `X-DIAL-DEPLOYMENT-ID` naming the called deployment, a per-request key as `API-KEY`,
and the client's `Authorization` only when the interceptor sets `forwardAuthToken`.
`POST /anthropic/v1/messages/count_tokens` SHALL run no interceptors.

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

#### Scenario: Token counting is not intercepted
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` declares `interfaces.anthropicMessages`, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** Core sends the request to `m`'s origin, and `i1` receives nothing

### Requirement: Anthropic interceptors on the other routes
On chat completions, embeddings and the Responses API, Core SHALL skip an interceptor that declares
`interfaces.anthropicMessages` and serves no URL for the interface Core calls it on there: chat completions for a
chat or embeddings request, the Responses API for a Responses request. Every other interceptor SHALL run as before.

#### Scenario: Anthropic-only interceptor on chat completions
- **WHEN** model `m` declares `interfaces.openaiChatCompletions.base_url: http://adapter` and `interceptors: ["i1"]`,
  `i1` declares only `interfaces.anthropicMessages`, and a client sends
  `POST /openai/deployments/m/chat/completions`
- **THEN** Core sends the request to `http://adapter/openai/deployments/m/chat/completions`, and `i1` receives nothing

#### Scenario: Chat and Anthropic interceptor on the Responses API
- **WHEN** model `m` declares `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["g"]`, `g`
  declares `endpoint` and `interfaces.anthropicMessages` but no Responses endpoint, and a client sends
  `POST /openai/v1/responses` with body `model: m`
- **THEN** Core sends the request to `http://adapter/openai/v1/responses`, and `g` receives nothing

## ADDED Requirements

### Requirement: Anthropic interface of an interceptor
An interceptor SHALL serve `anthropicMessages` only when that entry is pass-through, an omitted `mode` included, and
resolves to a URL from its own `base_url` or the interceptor's `baseUrl`. A translator-mode entry SHALL NOT serve
it, whether or not its translator resolves. This rule SHALL NOT change which interceptors chat completions,
embeddings and the Responses API skip.

#### Scenario: Translated and unserved entries are skipped before a shared-base guard
- **WHEN** `m` has interceptors with a resolved translator-mode entry, an unresolved translator-mode entry, a
  pass-through Anthropic entry with no URL, and a pass-through guard with shared `baseUrl: http://guard`, in that order
- **THEN** an Anthropic request runs only the shared-base guard, followed by `m`, and makes no translator request
