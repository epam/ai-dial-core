## RENAMED Requirements

- FROM: `### Requirement: Anthropic interceptors on the other routes`
- TO: `### Requirement: Interceptors on the other routes`

## ADDED Requirements

### Requirement: An interceptor whose translator is not registered still runs
On chat completions, embeddings and the Responses API, Core SHALL run an interceptor whose entry for the interface Core
calls it on is in translator mode with a translator no `translators` entry registers, and its pass SHALL answer `503`
instead of letting the request reach the deployment without it.

#### Scenario: Chat interceptor whose translator is not registered
- **WHEN** model `m` declares `interfaces.openaiChatCompletions.base_url: http://adapter` and `interceptors: ["g"]`, `g`
  declares `interfaces.openaiChatCompletions` in `translator` mode with a translator name no `translators` entry
  registers, and a client sends `POST /openai/deployments/m/chat/completions`
- **THEN** Core answers `503`, and `http://adapter` receives nothing

### Requirement: Skipped interceptors are logged
On every route, Core SHALL log at INFO each interceptor of the called deployment that the route skips, naming the
interceptor, the deployment and the interface Core calls interceptors on there, each time it resolves the deployment's
chain.

#### Scenario: Chat-only interceptor skipped on the Responses API
- **WHEN** model `m` declares `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["chat-only"]`,
  `chat-only` declares only `endpoint`, and a client sends `POST /openai/v1/responses` with body `model: m`
- **THEN** Core logs at INFO a line naming `chat-only`, `m` and `openaiResponses`

## MODIFIED Requirements

### Requirement: Interceptors on the other routes
On chat completions, embeddings and the Responses API, Core SHALL skip the interceptors that do not declare the
interface Core calls them on there, chat completions for a chat or embeddings request and the Responses API for a
Responses request, as the Anthropic Messages route does. An interceptor declares it with a URL for it, from its flat
field or its `interfaces` entry, or with an entry in translator mode.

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
