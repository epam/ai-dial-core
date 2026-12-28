## ADDED Requirements

### Requirement: Unpriced model
A `Model` SHALL be unpriced when it has no `pricing`, when its `pricing.unit` is neither `token` nor
`char_without_whitespace`, or when every rate it gives in `prompt`, `completion`, `cacheRead` and `cacheWrite`,
each rate of a decision tree included, is `0`. A call to an unpriced model SHALL NOT be checked against the
initiator's role `costLimit`, in any window. Its token and request limits SHALL still be checked and charged.

#### Scenario: Model without pricing over the cost limit
- **WHEN** API key `k1` has spent its role's whole month `costLimit`, model `free` has no `pricing`, and `k1` sends
  `POST /openai/deployments/free/chat/completions`
- **THEN** Core forwards the request to `free` and answers `200`

#### Scenario: Priced model over the cost limit
- **WHEN** the same key sends `POST /openai/deployments/gpt-4/chat/completions` and `gpt-4` has token `pricing` with
  a prompt rate above `0`
- **THEN** Core answers `429` and nothing is sent to `gpt-4`

#### Scenario: Zero rates
- **WHEN** model `zero` has `pricing` `{"unit": "token", "prompt": "0", "completion": "0"}` and `k1` calls it
- **THEN** Core answers `200`

#### Scenario: Decision tree with a priced branch
- **WHEN** model `tiered` has a `prompt` decision tree whose `ifTrue` rate is `0` and whose `ifFalse` rate is
  `0.00001`, and `k1` calls it
- **THEN** Core answers `429`

#### Scenario: Unit Core does not price
- **WHEN** model `img` has `pricing` `{"unit": "image", "prompt": "0.04"}` and `k1` calls it
- **THEN** Core answers `200`

#### Scenario: Token limit still applies
- **WHEN** `k1` has used its role's per-minute token limit for `free` and calls `free`
- **THEN** Core answers `429`

#### Scenario: Application calling an unpriced model
- **WHEN** user `u1` has spent their role's whole day `costLimit`, and `app`, called by `u1`, calls `free` with its
  per-request key
- **THEN** Core answers `app`'s call to `free` with `200`

## MODIFIED Requirements

### Requirement: Limits charged to the initiator
Core SHALL check and charge the token, request and cost limits of a `Model`, called by a client or with a
per-request key, against the initiator's bucket (`Users/<sub>/` for a JWT, `Keys/<project>/` for a project key) and
the initiator's roles; the calling deployment's own bucket is never charged. Only a `Model`'s answer is charged
token and cost usage. The cost limit SHALL NOT be checked for an unpriced model (see "Unpriced model").

#### Scenario: Initiator over quota
- **WHEN** user `u1` has used the `gpt-4` per-minute token limit of its role, and `app`, called by `u1`, calls `gpt-4`
- **THEN** Core answers `app`'s call `429` and nothing is sent to `gpt-4`

#### Scenario: Usage charged to the user
- **WHEN** `app`, called by user `u1`, calls `gpt-4` and it answers `200` with `usage.total_tokens: 15`
- **THEN** the `gpt-4/tokens` limit record under `Users/u1/` grows by 15

#### Scenario: Root call charged
- **WHEN** user `u1` calls `gpt-4` directly and it answers `200` with `usage.total_tokens: 15`
- **THEN** the `gpt-4/tokens` limit record under `Users/u1/` grows by 15

### Requirement: Translated interface not limit-checked
A request for an interface the deployment serves in `translator` mode SHALL be neither checked nor charged (bar a
background Responses job's finish, responses-api): the translator's call back to Core is. `/anthropic/v1/messages`
alone still refuses it `429` when the initiator's day, week or month cost limit is already reached, unless the
deployment is an unpriced model.

#### Scenario: Translated interface not charged
- **WHEN** user `u1` has used the `m` per-minute token limit of its role, and `m` serves `anthropicMessages` in
  `translator` mode, and `u1` sends `POST /anthropic/v1/messages` for `m`
- **THEN** Core forwards the request to the translator rather than answering `429`, and answers the translator's
  call back to `POST /openai/deployments/m/chat/completions` `429`

#### Scenario: Translator plugin's call charged once
- **WHEN** model `m` serves `anthropicMessages` in `translator` mode through a translator with `out:
  openaiChatCompletions` and `baseUrl: dial-plugin://p1`, `p1` calls `POST /openai/deployments/m/chat/completions` through
  its host, the origin of `m` answers `200` with `usage.total_tokens: 15`, and `p1` answers the client's request with
  that usage
- **THEN** the `m/tokens` limit record under `Users/u1/` grows by 15, not by 30

#### Scenario: Translator plugin's call refused over the limit
- **WHEN** user `u1` has used the `m` per-minute token limit of its role and sends `POST /anthropic/v1/messages` for
  that model
- **THEN** `p1` receives the request, and its call to `POST /openai/deployments/m/chat/completions` is answered `429`

#### Scenario: Translated unpriced model with the cost limit reached
- **WHEN** user `u1` has spent their role's whole day `costLimit`, model `free` has no `pricing` and serves
  `anthropicMessages` in `translator` mode, and `u1` sends `POST /anthropic/v1/messages` for `free`
- **THEN** Core forwards the request to the translator, and the translator's call back to Core is answered `200`
