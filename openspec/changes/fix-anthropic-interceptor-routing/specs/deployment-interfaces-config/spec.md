## MODIFIED Requirements

### Requirement: Interceptors on the Anthropic Messages route
On `POST /anthropic/v1/messages`, Core SHALL run the called deployment's interceptors whose
`interfaces.anthropicMessages` entry is pass-through and resolves to a configured service URL, in the order chat
completions runs them, and skip the others. An omitted mode SHALL mean pass-through. The URL MAY come from the
entry's `base_url` or the interceptor's shared `baseUrl`. Translator-mode entries SHALL be skipped whether or not
their translator resolves. Core SHALL send each eligible interceptor the request body as `POST` to the entry's base
URL plus the ingress path, with `X-DIAL-DEPLOYMENT-ID` naming the called deployment and a per-request key as `API-KEY`.
`POST /anthropic/v1/messages/count_tokens` SHALL run no interceptors. This eligibility rule SHALL NOT change the
declaration-based skipping policy on chat completions, embeddings or the Responses API.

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

#### Scenario: Token counting is not intercepted
- **WHEN** model `m` has `interceptors: ["i1"]`, `i1` declares `interfaces.anthropicMessages`, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** Core sends the request to `m`'s origin, and `i1` receives nothing

#### Scenario: Translated and unserved entries are skipped before a shared-base guard
- **WHEN** `m` has interceptors with a resolved translator-mode entry, an unresolved translator-mode entry, a
  pass-through Anthropic entry with no URL, and a pass-through guard with shared `baseUrl: http://guard`, in that order
- **THEN** an Anthropic request runs only the shared-base guard, followed by `m`, and makes no translator request
