# budget-coverage Specification Delta

## ADDED Requirements

### Requirement: Matched object
The matched object of a call paid by a budget SHALL be the name of the coverage chain that covers it: the first name
of the chain that the budget's object set contains, with packages replaced by their members. For `"*"` it SHALL be the
model, the last name of the chain. The matched object SHALL be the same for a budget picked by indication, as the
default budget, or by the walk.

#### Scenario: Tier package
- **WHEN** a budget has `object` `"@tiers"` = `["weak", "medium", "strong"]` and the caller calls `strong`, which
  reaches `m` through router `r1`
- **THEN** the matched object is `strong`

#### Scenario: Model list
- **WHEN** a budget has `object` `["m", "m2"]` and the caller calls `m` directly
- **THEN** the matched object is `m`

#### Scenario: Every deployment
- **WHEN** a budget has `object` `"*"` and the caller calls `strong`, which reaches `m`
- **THEN** the matched object is `m`

#### Scenario: Alias and model both listed
- **WHEN** a budget has `object` `["strong", "m"]` and the caller calls `strong`, which reaches `m`
- **THEN** the matched object is `strong`
