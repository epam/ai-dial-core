## ADDED Requirements

### Requirement: Budgets in the user stats are deprecated
The OpenAPI document SHALL mark `budgets[]` of `GET /v1/user/limits` and `GET /v1/user/usage` as deprecated in favour
of `GET /v1/user/budgets`. Both routes SHALL keep returning it, and `costObject`, unchanged.

#### Scenario: Still returned
- **WHEN** a caller who holds a budget calls `GET /v1/user/limits` or `GET /v1/user/usage`
- **THEN** `budgets` has the entry with the fields the "Budgets in the user stats" requirement lists
- **Test:** `UserBudgetsApiTest` (the existing scenarios of that requirement)
