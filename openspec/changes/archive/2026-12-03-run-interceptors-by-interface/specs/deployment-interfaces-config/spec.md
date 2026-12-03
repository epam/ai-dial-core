## RENAMED Requirements

- FROM: `### Requirement: Anthropic interceptors on the other routes`
- TO: `### Requirement: Interceptors on the other routes`

## ADDED Requirements

### Requirement: Skipped interceptors are logged
On every route, Core SHALL log at INFO each interceptor of the called deployment that it skips because the interceptor
does not serve the interface Core calls it on there, naming the interceptor, the deployment and that interface.

#### Scenario: Chat-only interceptor skipped on the Responses API
- **WHEN** model `m` declares `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["chat-only"]`,
  `chat-only` declares only `endpoint`, and a client sends `POST /openai/v1/responses` with body `model: m`
- **THEN** Core logs at INFO a line naming `chat-only`, `m` and `openaiResponses`

## MODIFIED Requirements

### Requirement: Interceptors on the other routes
On chat completions, embeddings and the Responses API, Core SHALL run only the interceptors that have a URL for the
interface Core calls them on there, chat completions for a chat or embeddings request and the Responses API for a
Responses request, and SHALL skip the others, as the Anthropic Messages route does.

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

#### Scenario: Chat-only interceptor on the Responses API
- **WHEN** model `m` declares `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["chat-only"]`,
  `chat-only` declares only `endpoint`, and a client sends `POST /openai/v1/responses` with body `model: m`
- **THEN** Core sends the request to `http://adapter/openai/v1/responses`, and `chat-only` receives nothing
