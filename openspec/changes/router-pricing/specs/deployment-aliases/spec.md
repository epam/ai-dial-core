## ADDED Requirements

### Requirement: Pricing of a router target
An alias entry of type `model` or `router` whose target is a router SHALL carry the router's `pricing` when the
router declares one, as an alias over a model carries the model's, and no `pricing` field otherwise.

#### Scenario: Pricing of a router target
- **WHEN** `routers.r-priced` declares `pricing: {"unit": "token", "prompt": "0.00001", "completion": "0.00003"}`, the
  alias `priced-model` with `presentAs: model` and the alias `priced-tier` without `presentAs` both target
  `routers/r-priced`, and a caller who may use both sends `GET /openai/models/priced-model` and
  `GET /v1/routers/priced-tier`
- **THEN** both answers are `200` with `pricing: {"unit": "token", "prompt": "0.00001", "completion": "0.00003"}`

#### Scenario: Router target without a price
- **WHEN** the alias `strong` with `presentAs: model` targets `routers/r-tier`, which declares no `pricing`
- **THEN** `/openai/models/strong` answers `200` with no `pricing` field
