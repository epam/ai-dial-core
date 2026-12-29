## ADDED Requirements

### Requirement: Router pick in the serving row
The row of the deployment that served a decided request SHALL carry `selection` with `router`, the router's name, and
`attempt`, the number of candidates tried up to and including it, across every verdict. A background job's row SHALL
carry it from the job record. Behind the candidate's own interceptors, the row of the pass the chain ends in SHALL carry
it. The router's row, interceptor rows and rows of passes below the serving one SHALL carry no `selection`.

#### Scenario: First pick served
- **WHEN** the router `r1` answers `{"candidates": ["m1", "m2"]}` and `m1` serves
- **THEN** the `m1` row has `"selection":{"router":"r1","attempt":1}` and the router row has no `selection`

#### Scenario: Fallback served
- **WHEN** the router `r1` answers `{"candidates": ["m1", "m2"]}`, `m1` is skipped for a `503` and `m2` serves
- **THEN** the `m2` row has `selection` `{"router": "r1", "attempt": 2}`

#### Scenario: Served after a new verdict
- **WHEN** the router `r1` answers `{"candidates": ["m1"]}`, `m1` answers `503`, and the second verdict
  `{"candidates": ["m2"]}` is served by `m2`
- **THEN** the `m2` row has `selection.attempt` `2`

#### Scenario: Decided background job
- **WHEN** the router `r3` answers `{"candidates": ["gpt-4"]}` for a background Responses create and the job ends
- **THEN** the `gpt-4` row has `selection` `{"router": "r3", "attempt": 1}`

#### Scenario: Candidate behind its own interceptors
- **WHEN** the router `r1` answers `{"candidates": ["private-model", "m-int"]}`, `private-model` is skipped for a `403`,
  `m-int` has `interceptors: ["i2"]` and `i2` calls Core back
- **THEN** the `m-int` row has `selection` `{"router": "r1", "attempt": 2}`

#### Scenario: Pass below the serving one
- **WHEN** the router `r1` answers `{"candidates": ["app"]}` and `app` calls model `m`
- **THEN** the `app` row has `selection` and the `m` row has none
