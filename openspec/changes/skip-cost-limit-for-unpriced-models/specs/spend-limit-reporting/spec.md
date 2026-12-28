## ADDED Requirements

### Requirement: No spend caps for an unpriced model
On `POST /anthropic/v1/messages`, `POST /openai/v1/responses` and `POST /openai/responses`, a call to an unpriced
model (app-to-model-accounting) SHALL get no spend caps, in every `spendingLimits.mode`: Core SHALL NOT refuse it
because a cap is reached and SHALL NOT send `anthropic-ratelimit-unified-*` or `x-codex-*` headers. This SHALL hold
for a deployment in `translator` mode too. Token and request limits SHALL still refuse it as today.

#### Scenario: Messages with the role day cost limit reached
- **WHEN** a caller who has spent their role's whole day `costLimit` sends a Messages request to `free`, which has no
  `pricing`, and the upstream answers `200`
- **THEN** Core answers `200` without any `anthropic-ratelimit-unified-*` header

#### Scenario: Responses with the budget used up
- **WHEN** `spendingLimits.mode` is `enforce`, a caller's one budget has spent its day amount, and the caller sends a
  Responses request to `free`
- **THEN** Core answers `200` without any `x-codex-*` header

#### Scenario: Priced model keeps its caps
- **WHEN** a caller at 82% of their role day `costLimit` sends a Messages request to `m`, which has token `pricing`
  with rates above `0`, and the upstream answers `200`
- **THEN** the answer carries the `anthropic-ratelimit-unified-*` headers of the day cap

#### Scenario: Translated unpriced model
- **WHEN** a caller who has spent their role's whole day `costLimit` sends a Messages request to `free`, which serves
  `anthropicMessages` in `translator` mode
- **THEN** Core forwards the request to the translator, without any `anthropic-ratelimit-unified-*` header
