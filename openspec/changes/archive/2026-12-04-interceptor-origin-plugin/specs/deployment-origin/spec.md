## ADDED Requirements

### Requirement: Interceptor plugin request
When the interface Core calls an interceptor on resolves to a plugin url (the entry's `base_url`, the interceptor's
`baseUrl` or its translator's `baseUrl`), Core SHALL send no HTTP request and SHALL call the plugin it names with what
an HTTP interceptor at that url would get: the client's method, the url's path after the name, then the path and query
Core appends, the headers Core sends an interceptor (no `traceparent`), the body, also as a parsed tree when there is
one, and the caller.

#### Scenario: Chat completion handed to the interceptor's plugin
- **WHEN** model `m` has `interceptors: ["pi"]`, `pi` declares `interfaces.openaiChatCompletions: {"base_url":
  "dial-plugin://p1"}`, `plugins.p1` is of id `test-origin`, and a client sends
  `POST /openai/deployments/m/chat/completions?api-version=1`
- **THEN** `p1` receives `POST /openai/deployments/pi/chat/completions?api-version=1` with a `body` holding the
  client's `messages` and a `bodyTree` equal to `body` parsed, `X-DIAL-DEPLOYMENT-ID: m` and an `API-KEY` holding a
  per-request key, not the client's key

#### Scenario: Caller handed to the interceptor's plugin
- **WHEN** a client with API key `proxyKey1` (project `EPM-RTC-GPT`, role `default`) sends the chat completion of the
  first scenario
- **THEN** `p1` receives project `EPM-RTC-GPT`, roles `["default"]` and no user id, as "Caller in the plugin request"
  states

#### Scenario: Interceptor's baseUrl with a path after the plugin name
- **WHEN** `pi` declares `baseUrl: dial-plugin://p1/v2` and `interfaces.openaiChatCompletions: {}`, and the same client
  request is sent
- **THEN** `p1` receives `POST /v2/openai/deployments/pi/chat/completions?api-version=1`

#### Scenario: Interceptor naming a translator with a plugin
- **WHEN** `pi` declares `interfaces.openaiChatCompletions: {"mode": "translator", "translator": "c2r"}`,
  `translators.c2r` is `{"in": "openaiChatCompletions", "out": "openaiResponses", "baseUrl": "dial-plugin://p1"}`,
  `plugins.p1` is of id `test-origin`, and a client sends a chat completion for `m`
- **THEN** `p1` receives `POST /openai/deployments/pi/chat/completions`, and the client gets `p1`'s answer

### Requirement: Interceptor plugin on every intercepted route
Core SHALL hand an interceptor's hop to its plugin, as "Interceptor plugin request" states, on every route that runs
interceptors: deployments-POST (`chat/completions`, `completions` and `embeddings`), `/openai/v1/chat/completions`,
the Responses create on `/openai/v1/responses` and `/openai/responses` and its item operations, and
`/anthropic/v1/messages`.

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

#### Scenario: Token counting not intercepted by a plugin
- **WHEN** `pi` declares `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}`, `m` has
  `interceptors: ["pi"]`, and a client sends `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** Core sends the request to `m`'s origin, and `p1` receives nothing

### Requirement: Interceptor plugin answer
Core SHALL relay the plugin's answer as it relays an HTTP interceptor's: its status, its headers and its body as it
arrives, streamed or not, and SHALL write no analytics row for the interceptor's pass. A plugin that answers without
calling Core ends the chain there: Core SHALL call no further interceptor and not the deployment. When the pass ends,
Core SHALL delete its key, as app-to-model-accounting "Key invalidated when its pass ends" states.

#### Scenario: Guard answers by itself
- **WHEN** model `m` has `interceptors: ["pi"]`, served by plugin `p1` of id `test-origin`, and `p1` answers a chat
  completion for `m` with `400` without calling Core
- **THEN** the client gets `400`, `m`'s origin receives nothing, and no analytics row is written

#### Scenario: Streamed answer from the interceptor's plugin
- **WHEN** a client sends a chat completion with `"stream": true` for `m`, and `p1` answers it by itself with
  `Content-Type: text/event-stream` and its events
- **THEN** the client gets those events, ending with `data: [DONE]`, and `m`'s origin receives nothing

#### Scenario: Interceptor's key deleted when its pass ends
- **WHEN** `p1` has answered a chat completion for `m` by itself, and a request is then sent to Core over HTTP with
  the `API-KEY` `p1` received
- **THEN** Core answers it `401` with body `Unknown api key`

### Requirement: Interceptor plugin failure
Core SHALL answer `502` `Failed to connect to upstream server` when the interceptor's plugin cannot serve: no `plugins`
entry has its name, the entry's provider is not loaded, or creating the plugin fails. A plugin call that fails, or
completes with no answer, SHALL be answered `502` `Failed to receive response header from interceptor`. In each case
the deployment SHALL receive nothing and no analytics row SHALL be written.

#### Scenario: Interceptor's plugin entry missing
- **WHEN** model `m` has `interceptors: ["pi"]`, `pi` declares `interfaces.openaiChatCompletions: {"base_url":
  "dial-plugin://missing"}`, no `plugins.missing` exists, and a client sends a chat completion for `m`
- **THEN** the client gets `502` with `message` `Failed to connect to upstream server`, and `m`'s origin receives
  nothing

#### Scenario: Interceptor's plugin cannot be created
- **WHEN** `pi`'s plugin url names `plugins.p2` of id `test-origin` with settings `{"failCreate": true}`, whose
  provider throws when it creates the plugin
- **THEN** the client gets `502` with `message` `Failed to connect to upstream server`, and `m`'s origin receives
  nothing

#### Scenario: Interceptor's plugin call fails
- **WHEN** `pi` is served by plugin `p1` of id `test-origin`, and `p1` fails the call instead of answering
- **THEN** the client gets `502` with `message` `Failed to receive response header from interceptor`, and `m`'s origin
  receives nothing

#### Scenario: Interceptor's plugin answers null
- **WHEN** `p1` completes the call with `null`
- **THEN** the client gets `502` with `message` `Failed to receive response header from interceptor`

### Requirement: Client gone from an interceptor plugin
When writing to the client fails during the relay of an interceptor plugin's answer, Core SHALL cancel the plugin's
answer and reset the client connection. When the client goes away before the plugin answers, Core SHALL tell the
plugin its request is cancelled, as "Client gone before the plugin answers" states.

#### Scenario: Client disconnects mid-stream from an interceptor's plugin
- **WHEN** the client closes its connection while `pi`'s plugin `p1` streams an answer for `m`
- **THEN** `p1`'s answer is cancelled

#### Scenario: Interceptor's plugin told the client is gone
- **WHEN** a client sends a chat completion for `m` and closes its connection before `pi`'s plugin `p1` answers
- **THEN** `p1` is told its request is cancelled

### Requirement: Interceptor plugin failing after its client left
When the client goes away before an interceptor's plugin answers and the plugin then fails its answer, Core SHALL end
the interceptor's pass as one whose HTTP interceptor failed to answer: with no analytics row, deleting the pass's key
and, on a root pass, the trace's token-stats record, and writing the router row of a decided request.

#### Scenario: Interceptor's key deleted after its client left
- **WHEN** a client sends a chat completion for `m`, closes its connection before `pi`'s plugin `p1` answers, and `p1`
  then fails its answer
- **THEN** a request sent to Core over HTTP with the `API-KEY` `p1` received is answered `401` with body
  `Unknown api key`, and no analytics row is written

### Requirement: Chain continued from an interceptor plugin
An interceptor plugin's calls SHALL carry the key of the interceptor's pass, and a call SHALL go on along the chain as
an HTTP interceptor's call back with that key does: by position on `/openai/v1/chat/completions` and the Responses API
(create and item operations), whatever `model` names; on `/anthropic/v1/messages` as app-to-model-accounting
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

### Requirement: Interceptor plugin's call on deployments-POST
On deployments-POST, an interceptor plugin's call to `/openai/deployments/interceptor/<action>` SHALL reach the next
interceptor, and after the last one the deployment the client called (app-to-model-accounting "Interceptor state in
the key"). A call naming another deployment SHALL call it, through its own interceptors. A call naming the chain's own
deployment SHALL start the chain again at its first interceptor while interceptors remain after the caller, else reach
the deployment.

#### Scenario: Last interceptor goes on
- **WHEN** model `m` has `interceptors: ["pi"]`, served by plugin `p1` of id `test-origin`, and `p1` calls
  `POST /openai/deployments/interceptor/chat/completions` through its host with the body it received
- **THEN** `m`'s origin receives the chat completion with that body and an `API-KEY` holding a per-request key, and the
  client gets `m`'s answer

#### Scenario: Next interceptor, each once
- **WHEN** model `m` has `interceptors: ["pi1", "pi2"]`, both declare `interfaces.openaiChatCompletions: {"base_url":
  "dial-plugin://p1"}`, and `p1` answers each request by calling `POST /openai/deployments/interceptor/chat/completions`
  through its host
- **THEN** `p1` receives `POST /openai/deployments/pi1/chat/completions` and then
  `POST /openai/deployments/pi2/chat/completions`, once each, and `m`'s origin receives one request

#### Scenario: Last interceptor calls the chain's deployment by name
- **WHEN** model `m` has `interceptors: ["pi"]`, served by plugin `p1`, and `p1` calls
  `POST /openai/deployments/m/chat/completions` through its host with the body it received
- **THEN** `m`'s origin receives one request, and the client gets `m`'s answer

#### Scenario: Chain's deployment called by name while interceptors remain
- **WHEN** model `m` has `interceptors: ["pi1", "pi2"]`, both served by plugin `p1`, and `p1` answers every request by
  calling `POST /openai/deployments/m/chat/completions` through its host and relaying the answer
- **THEN** `p1` receives `POST /openai/deployments/pi1/chat/completions` 32 times and never `pi2`'s path, the call of
  the 32nd gets the answer `400` with the message `Call depth limit reached: 32`, the client gets that `400`, and `m`'s
  origin receives nothing

#### Scenario: Interceptor's plugin calls another deployment
- **WHEN** model `m` has `interceptors: ["pi"]`, and `p1` calls `POST /openai/deployments/guard/chat/completions`
  through its host, `guard` having no interceptors
- **THEN** `guard`'s origin receives the chat completion, `m`'s origin receives nothing, and the client gets `guard`'s
  answer

#### Scenario: Call to a deployment behind the same interceptor
- **WHEN** models `m` and `guard` both have `interceptors: ["pi"]`, served by plugin `p1`, a client sends a chat
  completion to `m`, and `p1` answers every request by calling `POST /openai/deployments/guard/chat/completions`
  through its host and relaying the answer
- **THEN** `p1` receives `POST /openai/deployments/pi/chat/completions` twice, first in `m`'s chain and then in
  `guard`'s; the second call names `guard`'s chain's own deployment with no interceptor left, so `guard`'s origin
  receives one request, `m`'s origin receives nothing, and the client gets `guard`'s answer

### Requirement: Calls of an interceptor plugin
The rules of an origin plugin's calls SHALL apply to an interceptor plugin's calls, authenticated by the interceptor
pass's key: "Calling a deployment from an origin plugin" (a call that creates a background response fails, and a call
to a create operation needs a body), "Depth limit of calls from an origin plugin" (a loop stops as "Chain's
deployment called by name while interceptors remain" shows), "Calls end with the plugin's pass",
"Cancelling a call" and "Core's API through the host".

#### Scenario: Background create through a plugin interceptor
- **WHEN** `pi` declares `interfaces.openaiResponses: {"base_url": "dial-plugin://p1"}`, `m` serves `openaiResponses`
  and has `interceptors: ["pi"]`, a client sends `POST /openai/v1/responses` with `"model": "m"` and
  `"background": true`, and `p1` calls `POST /openai/v1/responses` through its host with the body it received and
  relays the answer
- **THEN** the call fails, the client gets `502` with `message` `Failed to receive response header from interceptor`,
  and `m`'s origin receives nothing

#### Scenario: Call after the interceptor's pass ended
- **WHEN** `pi`'s pass has ended, and `p1` then makes a call through the host of that request
- **THEN** that call's answer is `401`

#### Scenario: Client gone while an interceptor's call streams
- **WHEN** `pi`'s plugin `p1` relays the streamed answer of its call to application `app2`, served by plugin `p2`, and
  the client closes its connection
- **THEN** both `p1`'s answer and `p2`'s answer are cancelled

#### Scenario: User info through an interceptor's host
- **WHEN** a client with API key `proxyKey1` sends a chat completion for `m`, and `pi`'s plugin `p1` calls
  `GET /v1/user/info` through its host
- **THEN** `p1` gets the answer `200` that client gets from `GET /v1/user/info` over HTTP
