# spending-refusals Specification Delta

## ADDED Requirements

### Requirement: Used-up cap refused with 429
With `spendingLimits.mode` `enforce`, when an effective standalone cap has no room in a window, Core SHALL refuse the
call with `429` and a `retry-after` of the seconds until every used-up window of the used-up caps has reset, rounded up
to a whole second and at least 1. Where the route answers with the DIAL error body, `error.code` SHALL be
`cap_exhausted`, and the message SHALL NOT name the cap or its amount. An attached cap that has no room SHALL be refused
as `budget_exhausted`.

#### Scenario: Cap used up on chat completions
- **WHEN** a standalone cap with a day amount of $20,000 has been charged $20,000 today, and a caller sends a chat
  completions request
- **THEN** Core answers `429` without calling the upstream, with `error.code` `cap_exhausted` and a `retry-after` of the
  seconds until the day resets

#### Scenario: Several caps used up
- **WHEN** a day cap and a month cap are both used up
- **THEN** the `retry-after` counts down to the month reset

#### Scenario: Attached cap
- **WHEN** an attached cap is the used-up one and the call has a declared payer
- **THEN** `error.code` is `budget_exhausted`

### Requirement: Cap refusals metered
Core SHALL count each cap refusal in `dial_budget_rejections_total` with `reason` `cap_exhausted` and `mode` set to
`spendingLimits.mode`. In `shadow` mode Core SHALL NOT refuse the call: it logs the refusal with its code, the user, the
cost object and the model, and the call goes on to the payer ladder.

#### Scenario: Shadow mode
- **WHEN** `spendingLimits.mode` is `shadow` and a caller's call meets a used-up standalone cap
- **THEN** the call reaches the upstream, an INFO line carries `cap_exhausted`, and `dial_budget_rejections_total` with
  `reason` `cap_exhausted` and `mode` `shadow` grows by one

#### Scenario: Enforce mode
- **WHEN** `spendingLimits.mode` is `enforce` and a call is refused for a used-up cap
- **THEN** the counter with `reason` `cap_exhausted` and `mode` `enforce` grows by one

#### Scenario: Mode off
- **WHEN** `spendingLimits.mode` is `off`
- **THEN** no cap is read, checked or charged
