# user-limits Specification Delta

## ADDED Requirements

### Requirement: Slices in the user stats
`used` of a `budgets[]` entry SHALL be the spend of the slice the caller draws on: their own for `["subject"]`, the pool's
for `[]`. A budget with `per` `["object"]` or `["subject", "object"]` SHALL have one entry per object slice instead, with
`per` and `slice` (the object's name) added: an entry for each deployment its `object` names, a package replaced by its
members, and for `"*"` one for each object that has spent in the current windows.

#### Scenario: Pool
- **WHEN** two callers match a `[]` budget and the first has spent $2 of it
- **THEN** the second caller's entry shows `used` $2, and has no `per` and no `slice`

#### Scenario: Object slices
- **WHEN** a caller matches a `["object"]` budget of `@tiers` = `["strong", "medium"]`, with $120 spent through
  `strong` and nothing through `medium`
- **THEN** `budgets` has two entries of that policy, `strong` with `used` 120 and `medium` with `used` 0, each with
  `per` `["object"]` and its `slice`

#### Scenario: Subject and object slices
- **WHEN** Alice and Bob match a `["subject", "object"]` budget and Alice has spent through `strong`
- **THEN** Bob's `strong` entry shows `used` 0 and Alice's shows her spend

#### Scenario: Slices of a wildcard budget
- **WHEN** a caller matches a `["object"]` budget with `object` `"*"` and has spent only through `m`
- **THEN** `budgets` has one entry of that policy, with `slice` `m`; a budget naming deployments or a package has an
  entry for each of them, spent or not

