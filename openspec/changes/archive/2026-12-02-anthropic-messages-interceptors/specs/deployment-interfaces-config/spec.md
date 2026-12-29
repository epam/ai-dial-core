## ADDED Requirements

### Requirement: Interceptors on the Anthropic Messages route
On `POST /anthropic/v1/messages`, Core SHALL run the called deployment's interceptors that declare an
`interfaces.anthropicMessages` entry, in the order chat completions runs them, and skip the others. Core SHALL send
each one the request body as `POST` to the entry's base URL plus the ingress path, with `X-DIAL-DEPLOYMENT-ID` naming
the called deployment and a per-request key as `API-KEY`. `POST /anthropic/v1/messages/count_tokens` SHALL run no
interceptors.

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
- **WHEN** model `m` has `interceptors: ["i1", "chat-only", "i2"]`, `i1` and `i2` declare
  `interfaces.anthropicMessages` and `chat-only` declares only `endpoint`, and a client sends
  `POST /anthropic/v1/messages` with body `model: m`
- **THEN** the request reaches `i1`, then `i2` when `i1` calls Core back, then `m` when `i2` calls Core back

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
