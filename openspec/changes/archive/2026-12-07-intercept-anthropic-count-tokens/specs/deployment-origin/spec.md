## REMOVED Requirements

### Requirement: Interceptor plugin on every intercepted route
**Reason**: It kept `POST /anthropic/v1/messages/count_tokens` from interceptor plugins. Its rules move to "Interceptor
plugin on every route that runs interceptors", which adds that path.
**Migration**: A plugin serving an interceptor's `anthropicMessages` must also answer
`POST /anthropic/v1/messages/count_tokens`. No released config is affected.

## ADDED Requirements

### Requirement: Interceptor plugin on every route that runs interceptors
Core SHALL hand an interceptor's hop to its plugin, as "Interceptor plugin request" states, on every route that runs
interceptors: deployments-POST (`chat/completions`, `completions` and `embeddings`), `/openai/v1/chat/completions`,
the Responses create on `/openai/v1/responses` and `/openai/responses` and its item operations,
`/anthropic/v1/messages` and `/anthropic/v1/messages/count_tokens`.

#### Scenario: Embeddings handed to the interceptor's plugin
- **WHEN** embedding model `e` has `interceptors: ["pi"]`, `pi` declares only `interfaces.openaiChatCompletions:
  {"base_url": "dial-plugin://p1"}`, and a client sends `POST /openai/deployments/e/embeddings`
- **THEN** `p1` receives `POST /openai/deployments/pi/embeddings`

#### Scenario: Unified chat endpoint handed to the interceptor's plugin
- **WHEN** a client sends `POST /openai/v1/chat/completions` with `"model": "m"`, `m` having `interceptors: ["pi"]` as
  in "Chat completion handed to the interceptor's plugin"
- **THEN** `p1` receives `POST /openai/v1/chat/completions`

#### Scenario: Responses create handed to the interceptor's plugin
- **WHEN** `pi` declares `interfaces.openaiResponses: {"base_url": "dial-plugin://p1"}`, `m` serves `openaiResponses`
  and has `interceptors: ["pi"]`, and a client sends `POST /openai/v1/responses` with `"model": "m"`
- **THEN** `p1` receives `POST /openai/v1/responses`

#### Scenario: Responses item operation handed to the interceptor's plugin
- **WHEN** a client has created a response on `m` through `pi`, `pi`'s plugin calling on, got the id `<dial id>`, and
  sends `GET /openai/v1/responses/<dial id>`
- **THEN** `p1` receives `GET /openai/v1/responses/<dial id>` with no body

#### Scenario: Messages handed to the interceptor's plugin
- **WHEN** model `m` serves `anthropicMessages` and has `interceptors: ["pi"]`, `pi` declares
  `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}` and does not set `forwardAuthToken`, and a client
  sends `POST /anthropic/v1/messages` with body `model: m` and `Authorization: Bearer <DIAL API key>`
- **THEN** `p1` receives `POST /anthropic/v1/messages` with the client's body, `X-DIAL-DEPLOYMENT-ID: m`, a
  per-request key as `API-KEY` and no `Authorization` header

#### Scenario: Token counting handed to the interceptor's plugin
- **WHEN** `pi` declares `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}`, `m` serves
  `anthropicMessages` and has `interceptors: ["pi"]`, and a client sends `POST /anthropic/v1/messages/count_tokens`
  with body `model: m`
- **THEN** `p1` receives `POST /anthropic/v1/messages/count_tokens` with the client's body, `X-DIAL-DEPLOYMENT-ID: m`
  and a per-request key as `API-KEY`, and `m`'s origin receives nothing until `p1` calls on

## MODIFIED Requirements

### Requirement: Chain continued from an interceptor plugin
An interceptor plugin's calls SHALL carry the key of the interceptor's pass, and a call SHALL go on along the chain as
an HTTP interceptor's call back with that key does: by position on `/openai/v1/chat/completions` and the Responses API
(create and item operations), whatever `model` names; on the two Anthropic Messages paths as app-to-model-accounting
"Interceptor call back on the Anthropic Messages route" states; on deployments-POST as "Interceptor plugin's call on
deployments-POST" states.

#### Scenario: Chat completions and Responses calls go on by position
- **WHEN** `pi` declares `interfaces.openaiChatCompletions` and `interfaces.openaiResponses` with `base_url:
  dial-plugin://p1`, a client sends `POST /openai/v1/chat/completions` and then `POST /openai/v1/responses` with
  `"model": "m"`, and `p1` calls the path it received through its host with `"model": "other"` in the body
- **THEN** `m`'s origin receives both requests, and `other` receives nothing

#### Scenario: Messages call goes on
- **WHEN** `pi` declares `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}`, a client sends
  `POST /anthropic/v1/messages` with body `model: m`, and `p1` calls `POST /anthropic/v1/messages` through its host
  with the body it received
- **THEN** `m`'s origin receives the request at `/anthropic/v1/messages`, and the client gets `m`'s answer

#### Scenario: Token counting call goes on
- **WHEN** `pi` declares `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}`, a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`, and `p1` calls
  `POST /anthropic/v1/messages/count_tokens` through its host with the body it received
- **THEN** `m`'s origin receives the request at `/anthropic/v1/messages/count_tokens`, and the client gets `m`'s count

#### Scenario: Item operation goes on
- **WHEN** a client has created a response on `m` through `pi`, sends `GET /openai/v1/responses/<dial id>`, and `p1`
  calls `GET /openai/v1/responses/<dial id>` through its host
- **THEN** `m`'s origin receives `GET /openai/v1/responses/<its own response id>`, and the client gets that answer with
  the dial id

#### Scenario: HTTP interceptor before a plugin interceptor
- **WHEN** model `m` has `interceptors: ["hi", "pi"]`, `hi` is an HTTP interceptor that calls Core back on
  `POST /openai/deployments/interceptor/chat/completions` with the key and the headers it received, and `p1` serving
  `pi` calls on as in "Last interceptor goes on"
- **THEN** `hi`, then `p1`, then `m`'s origin receive the request, each once

#### Scenario: Plugin interceptor before an HTTP interceptor
- **WHEN** model `m` has `interceptors: ["pi", "hi"]` with the same `pi` and `hi`
- **THEN** `p1`, then `hi` with an `API-KEY` holding a per-request key, then `m`'s origin receive the request, each once

#### Scenario: Limits and rows as behind an HTTP interceptor
- **WHEN** model `m` has `interceptors: ["pi"]`, `p1` goes on as in "Last interceptor goes on", and `m` answers `200`
  with `usage.total_tokens: 15`
- **THEN** the caller's token limit record for `m` grows by `15`, as `GET /v1/deployments/m/limits` reports in
  `minuteTokenStats.used`, and one analytics row is written, for `m`, with `execution_path` `["pi", "m"]`
