## ADDED Requirements

### Requirement: Spent money does not refuse an unpriced model
In `shadow` and `enforce`, on a call to an unpriced model (app-to-model-accounting), Core SHALL NOT check the
standalone caps, and SHALL NOT read the counters of the candidates or of their attached caps. The first candidate of
the payer ladder SHALL be the payer, whether it has room or not. A refusal that comes before any counter is read,
such as `no_budget`, `budget_not_applicable` or a withdrawn key binding, SHALL still be answered.

#### Scenario: Bound budget used up
- **WHEN** `spendingLimits.mode` is `enforce`, `IMF/key:imf-app` bound to key `keys/platform/imf-app` has spent its
  month amount, and the key sends a chat completion to `free`, which has no `pricing`
- **THEN** Core answers `200`, and the row has `cost_object` `IMF`

#### Scenario: Priced model with the same budget
- **WHEN** the same key sends a chat completion to `m`, which has token `pricing` with rates above `0`
- **THEN** Core answers `429` with `error.code` `budget_exhausted`

#### Scenario: Standalone cap used up
- **WHEN** a standalone cap of the cost object `IMF` with `per` `[]` has spent its day amount, and a JWT caller with a
  budget of `IMF` that covers `free` calls `free`
- **THEN** Core answers `200`

#### Scenario: No budget covers the unpriced model
- **WHEN** `spendingLimits.mode` is `enforce` and no budget of the caller's cost object covers `free`
- **THEN** Core answers `403` with `error.code` `no_budget`

#### Scenario: Bound budget does not cover the unpriced model
- **WHEN** the bound policy of `keys/platform/imf-app` has `object` `["m"]` and the key calls `free`
- **THEN** Core answers `403` with `error.code` `budget_not_applicable`

#### Scenario: Walk takes the first candidate
- **WHEN** a JWT caller holds `IMF/pool` (priority 10), used up, and `IMF/personal` (priority 20), with room, both
  covering `free`, and calls `free`
- **THEN** the call is paid by `IMF/pool`

#### Scenario: Shadow logs no would-be rejection
- **WHEN** `spendingLimits.mode` is `shadow` and the bound budget of `keys/platform/imf-app` is used up, and the key
  calls `free`
- **THEN** the call succeeds, and `dial_budget_rejections_total` does not grow
