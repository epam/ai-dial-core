# upstream-cache-affinity Specification

## Purpose
How Core sends a request whose prompt prefix an upstream has already cached to that same upstream. So far this spec
covers only which request shapes count as the same prefix. How Core stores a pin when an upstream answers with
`X-DIAL-CACHE-BREAKPOINT-PATH`, which positions it looks up under `cacheSupported` and `autoCachingSupported`, the
initiator scope and the pin lifetime are not specified here yet; until a baseline adds them, the code is the reference.

## Requirements

### Requirement: A string and its text block are the same prefix
On `POST /anthropic/v1/messages` to a model with `cacheSupported` or `autoCachingSupported`, Core SHALL look up a
pin as if a string `messages[i].content` or `system` were `[{"type": "text", "text": <the string>}]`. With
`autoCachingSupported`, the same prefix sent later in the other shape SHALL go to the pinned upstream; with only
`cacheSupported`, only when it matches at a `cache_control` position. A text block with a field other than `type`,
`text` and `cache_control` is a different prefix.

#### Scenario: String message after its text block
- **WHEN** model `m` has `autoCachingSupported: true` and upstreams `up-a` (tier 0) and `up-b` (tier 1), a client
  sends `messages: [{"role": "user", "content": [{"type": "text", "text": "Hello", "cache_control": {"type":
  "ephemeral"}}]}]` to `m` with `X-UPSTREAM-ID: up-b`, and `up-b` answers `200` with
  `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.messages[0].content[0]`
- **AND** the same API key then sends, without `X-UPSTREAM-ID`, messages that start with
  `{"role": "user", "content": "Hello"}`, followed by an assistant answer and a new user text block with
  `cache_control`
- **THEN** the first attempt of the second request goes to the pinned `up-b` in place of the balancer's pick `up-a`
  (see deployment-origin, "Upstream choice and the attempt bound"): its origin request carries the `X-UPSTREAM-KEY`
  of `up-b`

#### Scenario: String system after its text block
- **WHEN** the same model gets `system: [{"type": "text", "text": "Be brief", "cache_control": {"type":
  "ephemeral"}}]` with `X-UPSTREAM-ID: up-b`, and `up-b` answers `200` with
  `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.system[0]`
- **AND** the same API key then sends `system: "Be brief"` with a longer conversation and no `X-UPSTREAM-ID`
- **THEN** the second request goes to `up-b`

### Requirement: Prefix of a Decisions request
On `POST /openai/v1/decisions` to a model with `autoCachingSupported`, Core SHALL take the items of `input` in order as the
prefix, a string being one item, and SHALL give the prefix ending at item `i` the path `prefix.body.input[i]`. The
prefix ending at an item SHALL cover that item and the ones before it, and SHALL NOT cover `questions`, `model`,
`prompt_cache_key` or `prompt_cache_options`. The longest prefix a pin exists for decides the upstream, and the origin
is sent that pin's path.

#### Scenario: Other questions, same prefix
- **WHEN** model `m` has `autoCachingSupported: true` and upstreams `up-a` (tier 0) and `up-b` (tier 1), a client sends
  `input: [A, B]` with `X-UPSTREAM-ID: up-b`, and `up-b` answers `200` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[1]`
- **AND** the same API key then sends `input: [A, B]` with different `questions` and no `X-UPSTREAM-ID`
- **THEN** the second request goes to `up-b`, in place of the balancer's pick `up-a`

#### Scenario: Longer input shares a prefix
- **WHEN** `up-b` has answered for `input: [A]` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]`, and the same API key
  sends `input: [A, B]` without `X-UPSTREAM-ID`
- **THEN** the request goes to `up-b` and its origin request carries `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]`

#### Scenario: String input is one item
- **WHEN** `up-b` has answered for `input: "Hello"` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]`, and the same API
  key sends `input: "Hello"` again without `X-UPSTREAM-ID`
- **THEN** the request goes to `up-b`

#### Scenario: Different first item
- **WHEN** the same API key sends `input: [C, B]` after the pin for `input: [A, B]`
- **THEN** no pin applies and the balancer picks the upstream

### Requirement: Decisions and Responses prefixes are separate
A pin made by a Decisions request SHALL NOT route a Responses request of the same model, and a pin made by a Responses
request SHALL NOT route a Decisions request, even when the `input` is the same and the Responses request has no `tools`
or `instructions`.

#### Scenario: Responses pin does not route Decisions
- **WHEN** model `m` serves both interfaces with `autoCachingSupported: true`, upstreams `up-a` (tier 0) and `up-b` (tier 1),
  and `up-b` has answered a Responses request with `input: "Hello"` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]`
- **AND** the same API key sends a Decisions request with `input: "Hello"` and no `X-UPSTREAM-ID`
- **THEN** the Decisions request goes to the balancer's pick `up-a`

#### Scenario: Decisions pin does not route Responses
- **WHEN** `up-b` has answered a Decisions request with `input: "Hello"` with `X-DIAL-CACHE-BREAKPOINT-PATH: prefix.body.input[0]`,
  and the same API key sends a Responses request with `input: "Hello"` and no `X-UPSTREAM-ID`
- **THEN** the Responses request goes to `up-a`
