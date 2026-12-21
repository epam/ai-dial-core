## 1. Complete `GET /v1/user/budgets` and deprecate `budgets[]`

- [x] 1.1 Write the tests first: one per scenario in `specs/`, named there (`BudgetDiscoveryApiTest`, `UserBudgetsApiTest`)
- [x] 1.2 Add `costObject`, `Budget.policy` and `Budget.priority` to `UserBudgets`; fill them in `BudgetEnforcer`, sharing the cost object condition with `collectStats`
- [x] 1.3 Mark `budgets[]` deprecated in the `UserLimitStats` description and in the OpenAPI text of both routes; update `docs/open_api_core.yaml`
- [x] 1.4 Update `docs/dynamic-settings/policies.md`
- [x] 1.5 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests` for `BudgetDiscoveryApiTest`, `UserBudgetsApiTest`
- [x] 1.6 `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`
