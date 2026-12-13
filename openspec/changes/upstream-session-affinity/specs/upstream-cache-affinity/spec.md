## ADDED Requirements

### Requirement: Session affinity picks the first upstream
For a model with `sessionAffinity: true` (unset means off), Core SHALL send the first attempt of a request with a
session key to the upstream that the session key maps to, unless a pin in "Pins that win over session affinity"
applies. The mapping SHALL depend only on the session key, the identities, weights and tiers of the model's
`upstreams`, and which of them are available.

#### Scenario: Requests of one session with different last messages
- **WHEN** model `m` has `sessionAffinity: true` and four upstreams `up-a` to `up-d` in tier 0 with weight 1, and a
  client sends ten `POST /openai/deployments/m/chat/completions` requests with `x-claude-code-session-id: s-1`, each
  ending with a different user message, and no `X-UPSTREAM-ID`
- **THEN** all ten origin requests carry the `X-UPSTREAM-KEY` of the same upstream

#### Scenario: Same pick on a new balancer
- **WHEN** session `s-1` maps to upstream `up-c` of `m`, and Core builds the balancer of `m` again with the same
  upstreams, as it does after a restart or on another Core instance
- **THEN** the next request of `s-1` goes to `up-c`

### Requirement: The session id comes from the session id headers
Core SHALL take the session id from the static setting `upstreamSessionAffinity.sessionIdHeaders` (default
`x-claude-code-session-id`, `thread-id`, `x-session-id`, `X-CONVERSATION-ID`): the trimmed value of the first listed
header that is present, not blank and at most 256 characters long. A request without a session id has no session key.
With an empty list, no request has one. The list does not depend on `tracing.conversationIdHeaders`.

#### Scenario: The value decides, not the header name
- **WHEN** model `m` has `sessionAffinity: true` and four upstreams, and gets requests with `thread-id: s-2` and
  requests with `x-session-id: s-2`, none of them with `x-claude-code-session-id`
- **THEN** all of them reach the same upstream

#### Scenario: The client channel id is not a session id
- **WHEN** model `m` has `sessionAffinity: true` and four upstreams, and gets ten requests with
  `X-CONVERSATION-ID: conv-1`, each with a different `X-DIAL-CLIENT-CHANNEL-ID`
- **THEN** all ten reach the same upstream

### Requirement: A thread id splits a session
Core SHALL take a thread id from the static setting `upstreamSessionAffinity.threadIdHeaders` (default
`x-claude-code-agent-id`) by the same rules as the session id. The session key SHALL be the session id when the
request has no thread id, and the session id together with the thread id when it has one. Core SHALL drop credential
header names from both lists, as it does for `tracing.conversationIdHeaders`.

#### Scenario: Each sub-agent keeps its own upstream
- **WHEN** model `m` has `sessionAffinity: true` and four upstreams in tier 0 with weight 1, and gets ten requests for
  each of the 100 values `a-0` to `a-99` of `x-claude-code-agent-id`, all with `x-claude-code-session-id: s-1`
- **THEN** the ten requests of each agent id reach one upstream, and the 100 agent ids together reach all four
  upstreams

#### Scenario: Side requests stay with the main thread
- **WHEN** model `m` has `sessionAffinity: true`, and a request with `x-claude-code-session-id: s-1` and no
  `x-claude-code-agent-id` went to `up-b`
- **THEN** every later request of `s-1` without `x-claude-code-agent-id` goes to `up-b` while it is available

### Requirement: Session shares follow upstream weights and tiers
With session affinity, Core SHALL choose among the same upstreams as the weighted balancer: the available upstreams
with a weight above 0 in the highest tier (the lowest `tier` value) that has one. Each of them SHALL receive a share of
the session keys in proportion to its `weight`. When no upstream of any tier is available, Core SHALL choose as the
balancer does today.

#### Scenario: Shares follow weights
- **WHEN** model `m` has `sessionAffinity: true`, `up-a` with weight 1 and `up-b` with weight 3 in tier 0, and
  requests carry the 10,000 session ids `s-0` to `s-9999`
- **THEN** between 23% and 27% of the sessions go to `up-a`, and the others to `up-b`

#### Scenario: Lower tier only when the higher one is unavailable
- **WHEN** model `m` has `sessionAffinity: true`, `up-a` in tier 0, `up-b` and `up-c` in tier 1, and
  `maxRetryAttempts: 1`
- **THEN** every session goes to `up-a`, and after `up-a` answers `429` with `Retry-After: 1`, the requests of one
  session all go to the same one of `up-b` and `up-c` until `up-a` is available again, and then back to `up-a`

### Requirement: Sessions move only from an upstream that leaves
With session affinity, an upstream that cools down after a retriable answer SHALL be left out until it is available
again. Only the session keys that mapped to it SHALL move: each to the same other upstream on every request, spread
over the others in proportion to their weights, and back when it is available. When the config adds, removes or
reweights one upstream and the same tier stays in use, only the keys that map to that upstream or away from it SHALL
move.

#### Scenario: Upstream cooling down
- **WHEN** model `m` has `sessionAffinity: true` and upstreams `up-a`, `up-b` and `up-c` in tier 0 with weight 1,
  session `s-1` maps to `up-a`, and `up-a` answers `429` with `Retry-After: 60`
- **THEN** the next ten requests of `s-1` all go to the same one of `up-b` and `up-c`, and the sessions that map to
  `up-b` or `up-c` keep their upstream

#### Scenario: Added upstream takes only its share
- **WHEN** model `m` has `sessionAffinity: true` and upstreams `up-a`, `up-b` and `up-c` in tier 0 with weight 1, the
  sessions `s-0` to `s-9999` are mapped, and the config then adds `up-d` with weight 1
- **THEN** every session whose upstream changed now goes to `up-d`, and between 22% and 28% of the sessions moved

### Requirement: Upstream identity for session affinity
For the mapping, an upstream's identity SHALL be its `id`, or its `endpoint` when it has no `id`. When an identity
repeats in the model's current `upstreams` list (weight 0 included), its second occurrence in list order SHALL use the
identity followed by `#2`, the third `#3`, and so on, whatever its source.

#### Scenario: Two upstreams behind one endpoint
- **WHEN** model `m` has `sessionAffinity: true` and two upstreams in tier 0 with weight 1, no `id`, the same
  `endpoint` and different `key` values, and requests carry the 10,000 session ids `s-0` to `s-9999`
- **THEN** between 47% and 53% of the sessions go to each upstream

### Requirement: Pins that win over session affinity
Core SHALL use session affinity only when no other pin chooses the upstream. These pins SHALL choose instead, in this
order: a client `X-UPSTREAM-ID` header; a `reasoning` item in the `input` of `POST /openai/v1/responses` stamped by one
of the model's upstreams (see responses-api, "Reasoning item affinity"); `X-DIAL-CACHE-POLICY: cache-priority`, from
the client or the model's `defaultHeaders`, with a cache entry, which sends every attempt to the entry's upstream.

#### Scenario: X-UPSTREAM-ID wins
- **WHEN** model `m` has `sessionAffinity: true` and upstreams `up-a` and `up-b`, session `s-1` maps to `up-a`, and a
  request of `s-1` carries `X-UPSTREAM-ID: up-b`
- **THEN** the request goes to `up-b`

#### Scenario: Stamped reasoning item wins
- **WHEN** the same model serves Responses, and a `POST /openai/v1/responses` request of `s-1` has a `reasoning` item
  stamped by `up-b` in `input`
- **THEN** the request goes to `up-b`

#### Scenario: cache-priority with a cache entry wins
- **WHEN** model `m` has `sessionAffinity: true`, `autoCachingSupported: true` and upstreams `up-a` and `up-b`,
  session `s-1` maps to `up-a`, a cache entry for the request's prefix names `up-b`, and the request of `s-1` carries
  `X-DIAL-CACHE-POLICY: cache-priority`
- **THEN** the request goes to `up-b`

### Requirement: Session affinity wins over the upstream cache entry
For a request with a session key to a model with `sessionAffinity: true`, an upstream cache entry SHALL NOT choose the
upstream, unless `X-DIAL-CACHE-POLICY: cache-priority` applies. Core SHALL still look up the entry, send its breakpoint
path and `X-DIAL-CACHE-EXTRA-METADATA` to the upstream and write the entry, as it does without session affinity. This
also holds where "A string and its text block are the same prefix" sends a request to the pinned upstream.

#### Scenario: Session pick wins over the cache entry
- **WHEN** model `m` has `sessionAffinity: true`, `autoCachingSupported: true` and upstreams `up-a` and `up-b`, session
  `s-1` maps to `up-a`, a first `POST /anthropic/v1/messages` request of `s-1` with `X-UPSTREAM-ID: up-b` gets `200`
  with `X-DIAL-CACHE-BREAKPOINT-PATH`, and a second request of `s-1` without `X-UPSTREAM-ID` extends that prefix
- **THEN** the second request goes to `up-a`

#### Scenario: Cache entry written for the session's upstream
- **WHEN** model `m` has `sessionAffinity: true` and `autoCachingSupported: true`, a request of `s-1` that matches no
  cache entry goes to `up-a` by the session pick, and `up-a` answers `200` with `X-DIAL-CACHE-BREAKPOINT-PATH`
- **THEN** Core stores a cache entry that names `up-a` for that prefix

#### Scenario: Cache entry still pins a request without a session key
- **WHEN** the cache entry of the first scenario names `up-b`, and the same API key sends a third request without any
  of the session id headers that extends the first request's prefix but not the second's
- **THEN** the request goes to `up-b`

### Requirement: Retries follow the session's next choices
With session affinity, Core SHALL send each later attempt of a request with a session key to the session key's best
choice among the upstreams that are available, have a weight above 0 and that this request has not tried, in the
highest tier that has one. When none is left, Core SHALL choose among the untried upstreams as the balancer does today
when none is available. The attempt bound stays (see deployment-origin, "Upstream choice and the attempt bound").

#### Scenario: Retry after the session's upstream fails
- **WHEN** model `m` has `sessionAffinity: true`, upstreams `up-a`, `up-b` and `up-c` and `maxRetryAttempts: 2`,
  session `s-1` maps to `up-a`, and `up-a` answers `503`
- **THEN** the second attempt goes to the upstream that the next request of `s-1` reaches while `up-a` cools down, and
  the client gets its answer with `X-UPSTREAM-ATTEMPTS: 2`

#### Scenario: Retry moves to a lower tier
- **WHEN** model `m` has `sessionAffinity: true`, `up-a` in tier 0, `up-b` and `up-c` in tier 1 and
  `maxRetryAttempts: 2`, and `up-a` answers the first attempt of a request of `s-1` with `429` and `Retry-After: 0`
- **THEN** the second attempt goes to the one of `up-b` and `up-c` that ranks first for `s-1`, not to `up-a`

### Requirement: Requests without a session key are balanced as today
For a model without `sessionAffinity: true`, and for a request without a session key, Core SHALL choose every attempt
as it does today.

#### Scenario: No session id
- **WHEN** model `m` has `sessionAffinity: true` and a request carries none of the headers in
  `upstreamSessionAffinity.sessionIdHeaders`
- **THEN** Core chooses the upstream as today: the cache entry, else the weighted random balancer

#### Scenario: Field not set
- **WHEN** model `m` does not set `sessionAffinity`, and its requests carry `x-claude-code-session-id: s-1`
- **THEN** Core chooses each request's upstream as for a request without the header
