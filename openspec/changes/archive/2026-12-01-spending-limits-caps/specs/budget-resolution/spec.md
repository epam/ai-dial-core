# budget-resolution Specification Delta

## ADDED Requirements

### Requirement: Standalone caps are checked before the payer
On a JWT caller's call to a model, Core SHALL check every effective standalone cap before it resolves the payer, whether
the payer is indicated, the user's default or found by the walk. When any effective standalone cap has no room in a
window, Core SHALL refuse the call, as the refusal of the spending-refusals capability says, and SHALL NOT read or
charge any budget. A call that no budget can pay, such as a `no_budget` refusal, SHALL still be refused first when a
cap has no room.

#### Scenario: Ceiling refuses an indicated call
- **WHEN** a standalone cap of the cost object `IMF` with `per` `[]` has spent its day amount, and a caller indicates
  `IMF/TKT-1`, which has room
- **THEN** Core answers `429` with `error.code` `cap_exhausted`, and `IMF/TKT-1` is not charged

#### Scenario: Ceiling refuses a default and a walked call
- **WHEN** the same cap is used up and a caller with a default budget, and another without, each send a chat
  completion to a model `IMF` covers
- **THEN** both are refused with `cap_exhausted`

#### Scenario: Cap before no budget
- **WHEN** the company-wide cap is used up and a caller with no budget sends a chat completion
- **THEN** Core answers `429` `cap_exhausted`, not `403` `no_budget`

#### Scenario: Cost-object-free cap counts every cost object
- **WHEN** a company-wide daily cap of $1 has been charged $0.60 through `IMF` and $0.40 through `EDU`
- **THEN** a call through either cost object is refused as `cap_exhausted`

#### Scenario: Room in every cap
- **WHEN** every effective standalone cap has room
- **THEN** the call goes on to the payer ladder as before

### Requirement: Attached caps are checked inside the payer step
Core SHALL treat a budget as used up when any effective attached cap has no room in a window, as when the budget
has none. The walk SHALL then go on to the next candidate; an indicated or default payer SHALL be refused with `429`
`budget_exhausted`, whose `retry-after` SHALL count down to the reset of every used-up window of the host and its caps.
A call the cap does not cover SHALL be paid by the host as before.

#### Scenario: Pool with a cap falls through
- **WHEN** a caller holds a pool budget `IMF/pool` (priority 10) with an attached cap on `strong` that is used up, and
  `IMF/personal` (priority 20) with room, and calls `strong`
- **THEN** the call is paid by `IMF/personal`, and the cap and the pool are not charged

#### Scenario: Indicated host with a used-up cap
- **WHEN** the caller indicates `IMF/pool`
- **THEN** Core answers `429` with `error.code` `budget_exhausted` and a `retry-after`, and no other budget pays

#### Scenario: Call the cap does not cover
- **WHEN** the cap covers `strong` only and the caller calls `medium`
- **THEN** the call is paid by `IMF/pool`

#### Scenario: Cap on one routing-target alias
- **WHEN** a project cap on the alias `claude-opus-vertex` is used up, a caller calls `strong`, which reaches that alias,
  and another call goes to model `m` directly
- **THEN** the first call is refused for the host, and the second is paid by it

#### Scenario: Retry-After covers cap and host
- **WHEN** the host's month window and an attached cap's day window are both used up
- **THEN** the `retry-after` counts down to the later of the two resets

### Requirement: Order of the checks
Core SHALL evaluate the checks of a call in this order: the effective standalone caps, then the payer ladder, with the
attached caps of each payer evaluated while that payer is. The 400 refusals of the ladder SHALL still be answered before
any of them.

#### Scenario: Malformed indication with a used-up cap
- **WHEN** a standalone cap is used up and a caller sends `X-DIAL-BUDGET: x`
- **THEN** Core answers `400` `invalid_budget_indication`
