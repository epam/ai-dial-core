# encrypted-content-affinity Specification

## Purpose
How Core keeps encrypted provider content tied to the upstream that made it. So far this spec covers Anthropic web
search results and citations: which models stamp them, how the stamp names the model and the upstream, how
the stamped values are restored and pinned to their upstream, and what Core removes when the chosen upstream cannot read
them.

## Requirements

### Requirement: Web search results stamped with their upstream
For a model with `webSearchAffinity: true` (default `false`), Core SHALL replace the `encrypted_content` of each
`web_search_result` and the `encrypted_index` of each `web_search_result_location` citation in a `200` answer of
`POST /anthropic/v1/messages`, JSON or streamed, with a stamped value that holds the model name and the `id` of the
upstream that answered. Core SHALL not change any other value of the answer.

#### Scenario: Streamed search result stamped
- **WHEN** model `m` has `webSearchAffinity: true` and upstreams `up-a` and `up-b`, a streamed request reaches `up-a`,
  and `up-a` sends a `content_block_start` event with a `web_search_tool_result` whose result has
  `encrypted_content: "cipher-1"`, and a `content_block_delta` event with a `citations_delta` whose citation has
  `encrypted_index: "idx-1"`
- **THEN** the client gets both events with other strings in place of `cipher-1` and `idx-1`, and every other value as
  `up-a` sent it

#### Scenario: Stamp holds the model and the upstream id
- **WHEN** the upstream that answered has `id` `region-1:project-x`, for model `m`
- **THEN** the base64url-decoded payload of the stamped value has `u` `region-1:project-x` and `d` `m`

#### Scenario: JSON answer stamped
- **WHEN** the same model answers a non-streamed request from `up-a` with the same blocks in `content`
- **THEN** the client gets the answer with `cipher-1` and `idx-1` replaced, and every other value as `up-a` sent it

#### Scenario: Field not set
- **WHEN** model `m` does not set `webSearchAffinity` and answers with the same blocks
- **THEN** the client gets `cipher-1` and `idx-1` as `up-a` sent them

### Requirement: Unique upstream ids required for web search affinity
A model with `webSearchAffinity: true` SHALL give every upstream an `id`, and no two of its upstreams SHALL have the
same `id`. The config load, the Configuration API, apply and validate SHALL reject a model that does not.

#### Scenario: Upstream without id
- **WHEN** a model sets `webSearchAffinity: true` and one of its upstreams has no `id`
- **THEN** the model is rejected, naming the upstream

#### Scenario: Two upstreams with the same id
- **WHEN** a model sets `webSearchAffinity: true` and two of its upstreams have the same `id`
- **THEN** the model is rejected, naming the second upstream

#### Scenario: Upstream without id, field not set
- **WHEN** a model does not set `webSearchAffinity` and has an upstream without `id`, or two upstreams with the same `id`
- **THEN** the model is accepted as today

### Requirement: Web search content stamped in the chat completion state
For a model with `webSearchAffinity: true`, Core SHALL stamp the same two values in a chat completion answer wherever a
`web_search_result` or a `web_search_result_location` object appears inside `custom_content.state` of
`choices[*].message` (JSON) or `choices[*].delta` (stream). Core SHALL not depend on the key names of the state and
SHALL not change any other value in it.

#### Scenario: Chat answer of the Anthropic adapter
- **WHEN** model `m` has `webSearchAffinity: true` and upstreams `up-a` and `up-b`, a streamed
  `POST /openai/deployments/m/chat/completions` reaches `up-a`, and a chunk carries the `custom_content.state`
  `{"claude_message_content": [S, R, T]}`, where `S` is a `server_tool_use` with `id` `srv_1`, `R` a
  `web_search_tool_result` for `srv_1` with a result with `encrypted_content: "cipher-1"`, and `T` a text block with a
  citation with `encrypted_index: "idx-1"`
- **THEN** the client gets the chunk with other strings in place of `cipher-1` and `idx-1`, and the state otherwise
  as `up-a` sent it

### Requirement: Stamped web search content restored and sent to its upstream
Core SHALL restore each stamped value that it keeps to the value the upstream returned, before it forwards a request
to a model on `POST /anthropic/v1/messages`, `POST /anthropic/v1/messages/count_tokens` or chat completions with
stamps in `messages[*].content` or `messages[*].custom_content.state`. Core SHALL send such a request to the upstream
that "Upstream chosen for stamped web search content" chooses. This SHALL hold whatever the value of
`webSearchAffinity`.

#### Scenario: Second Messages turn goes back to its upstream
- **WHEN** model `m` has `webSearchAffinity: true` and upstreams `up-a` and `up-b`, a first
  `POST /anthropic/v1/messages` reaches `up-a` and gets the blocks `S`, `R` and `T`, and the client sends the
  answer's `content` back as an assistant message of a second request, followed by a user message
- **THEN** the second request reaches `up-a`, and its origin body carries `encrypted_content: "cipher-1"` and
  `encrypted_index: "idx-1"`

#### Scenario: Second chat turn goes back to its upstream
- **WHEN** model `m` answered a chat completion from `up-a` with the state of "Chat answer of the Anthropic adapter",
  and the client sends the assistant message with that `custom_content.state` back in a second request, followed by a
  user message
- **THEN** the second request reaches `up-a`, and its origin body carries the state with `cipher-1` and `idx-1`

#### Scenario: Token count restored
- **WHEN** the client sends the `messages` of the second Messages turn to `POST /anthropic/v1/messages/count_tokens`
- **THEN** the request reaches `up-a` and its origin body carries `cipher-1` and `idx-1`

#### Scenario: Field turned off later
- **WHEN** an operator removes `webSearchAffinity` from model `m` after the first turn, and the client sends the
  stamped content back
- **THEN** the request reaches `up-a` with the values restored, and the answer is not stamped

### Requirement: Upstream chosen for stamped web search content
Core SHALL choose the upstream in this order: the one `X-UPSTREAM-ID` names; else the upstream named by the last stamp
of the current model, in message order, whose upstream is in the model's `upstreams`, has a weight above 0 and is not
cooling down on this Core instance; else none, and Core SHALL choose as for a request without stamps. An upstream
cache entry or a session pick SHALL apply only when no upstream is chosen this way.

#### Scenario: X-UPSTREAM-ID wins
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and a request holds content stamped by `up-a` and carries
  `X-UPSTREAM-ID: up-b`
- **THEN** the request reaches `up-b`, and its origin body holds none of the `up-a` content (see "Web search content
  the chosen upstream cannot read is removed")

#### Scenario: Stamp wins over the cache entry
- **WHEN** model `m` also has `autoCachingSupported: true`, an upstream cache entry pins the request's prefix to
  `up-b`, and the request holds content stamped by `up-a`
- **THEN** the request reaches `up-a`

#### Scenario: Stamped upstream cooling down
- **WHEN** model `m` has `maxRetryAttempts: 2` and upstreams `up-a` and `up-b`, `up-a` answered `429` with
  `Retry-After: 60` to an earlier request without stamps, and a new request holds content stamped by `up-a`
- **THEN** the request reaches `up-b`, and its origin body holds none of the `up-a` content

#### Scenario: Stamped upstream drained
- **WHEN** the config sets the `weight` of `up-a` to 0, and a request holds content stamped by `up-a`
- **THEN** the request reaches `up-b`, and its origin body holds none of the `up-a` content

### Requirement: Web search content the chosen upstream cannot read is removed
Before forwarding, Core SHALL remove a `web_search_tool_result` with a result stamped by another model, by an upstream
not in the model's `upstreams`, or by an upstream other than the chosen one (any upstream when none is chosen), with
each `server_tool_use` whose `id` is its `tool_use_id`, and a citation stamped that way, and a list left empty by it
(such as `citations`). Unstamped content SHALL be forwarded unchanged. Core SHALL log one warning per request that
removed content.

#### Scenario: Content from another deployment
- **WHEN** model `n` has upstream `up-c` and gets a request that holds `S`, `R` and `T` stamped by `m` and `up-a`,
  followed by a user message, as after a router fell back from `m` to `n`
- **THEN** the request reaches `up-c`, the client gets the `200` of `up-c`, and the origin body holds `T` without
  `citations`, and neither `S` nor `R`

#### Scenario: Content from two upstreams
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `messages` hold a search stamped by `up-a` in an earlier
  assistant message and a search stamped by `up-b` in a later one
- **THEN** the request reaches `up-b`, and the origin body holds the `up-b` search, restored, and none of the `up-a`
  search

#### Scenario: Upstream no longer configured
- **WHEN** a request to model `m` holds content stamped by `m` and `up-old`, which `m` no longer has
- **THEN** the origin body holds none of that content, and Core chooses the upstream as for a request without stamps

#### Scenario: Unstamped content
- **WHEN** a request holds web search content without stamps
- **THEN** Core forwards it unchanged and chooses the upstream as for a request without stamps

#### Scenario: Removal inside the chat completion state
- **WHEN** a chat completion request to model `n` holds an assistant message whose `custom_content.state` is
  `{"claude_message_content": [K, S, R, T]}`, where `K` is a thinking block and `S`, `R` and `T` are stamped by `m`
  and `up-a`
- **THEN** the origin body holds that message with the state `{"claude_message_content": [K, T']}`, where `T'` is `T`
  without `citations`

### Requirement: A message left without content is removed
When the removal of web search content leaves a message of `POST /anthropic/v1/messages` with empty `content`, Core
SHALL remove that message before forwarding, because the provider rejects a message without content.

#### Scenario: Assistant turn made only of a search
- **WHEN** a request to model `m` holds an assistant message whose `content` is only `S` and `R`, stamped by `up-a`,
  between two user messages, and the request is sent to `up-b`
- **THEN** the origin body holds the two user messages and no assistant message between them

### Requirement: A failed pinned attempt is not retried
A request sent to an upstream chosen by a stamp SHALL get one attempt. When that attempt gets a retriable answer, Core
SHALL answer as in deployment-origin, "No upstream left", and SHALL mark the upstream failed, so that a later request
with content stamped by it is routed as "Upstream chosen for stamped web search content" says for an upstream that
is cooling down.

#### Scenario: 503 then the next request moves
- **WHEN** model `m` has `maxRetryAttempts: 2` and upstreams `up-a` and `up-b`, a request holds content stamped by
  `up-a`, and `up-a` answers `503`
- **THEN** the client gets `502` with the message `No route`, and the origin body of the next request with the same
  content holds none of the `up-a` content
