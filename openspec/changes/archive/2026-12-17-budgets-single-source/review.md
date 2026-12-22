## What shipped

`GET /v1/user/budgets` now carries the top-level `costObject`, with the meaning and conditions it has in `GET /v1/user/limits`, and `policy` and `priority` in each entry. `budgets[]` of `GET /v1/user/limits` and `GET /v1/user/usage` is marked deprecated in the OpenAPI document and returned unchanged. `docs/dynamic-settings/policies.md` describes both.

## Verification

- `./gradlew checkstyleMain checkstyleTest` and `./gradlew test`: passed.
- `BudgetDiscoveryApiTest`, `UserBudgetsApiTest`, `BudgetSpendCapsApiTest`: passed, with a test for each new scenario.
- `openspec validate --all --strict`: passed.

## Drift from design.md

None, apart from `priority`: a budget policy always has one, so the spec no longer says "absent when none".

## Not done

- Removing `budgets[]` from both routes is a later release and a later change (issue point 3).
- The deprecation line for the release notes goes in the PR description; the repo has no release-notes file.
