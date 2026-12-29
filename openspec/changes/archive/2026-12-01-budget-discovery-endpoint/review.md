# Review

## What shipped

- `GET /v1/user/budgets`: the budgets the caller holds in every cost object, one entry each, with `budget` (the `X-DIAL-BUDGET` value), `displayName`, `costObject`, `packages`, `default`, `per`, `windows` or `slices`, and `caps` (standalone and attached). Top level: `autoBudgetSelection`, `budgetMandatory`, `defaultBudget`. A key sees its bound budget; a per-request key sees the root caller's list and no default. Spending limits `off` gives an empty list and `defaultBudget` `null`.
- `displayName` on a policy assignment, optional, a non-string is 400. The name is the assignment's, else the policy's, else the budget value; `/v1/user/limits` and `/v1/user/usage` follow it, so their old fallback (the policy path) is gone.
- `packages` on `budgets[]` of both stats endpoints: the policy's `object` terms as written, never the members of a package.
- Docs: `docs/dynamic-settings/policies.md`, `docs/open_api_core.yaml` (regenerated).

## Verification

- `checkstyleMain checkstyleTest`: pass.
- `BudgetDiscoveryApiTest`, `BudgetDisplayNameApiTest`, `UserBudgetsApiTest`, `PolicyApiTest`, `PolicyRecordCodecTest`, `EffectiveBudgetsTest`, `BudgetCounterStoreTest`, `PolicyAssignmentValidatorTest`: pass.
- Call path unchanged: `LimitApiTest`, `ApiKeyBudgetApiTest`, `BudgetCapsApiTest`, `BudgetResolutionApiTest`, `BudgetPerShapesApiTest`, `DefaultBudgetApiTest`, `KeyBudgetBindingApiTest`, `BudgetChainCoverageApiTest`: pass.
- `openspec validate --all --strict`: pass. The full server suite was not run; it runs in CI.

## Drift from design.md

None in the decisions. The code map gained `RateLimiter.listUserBudgets`, as the enforcer is private to `RateLimiter`.

## Not done

- Task 2.8, the Redis read count of one request (deferred: needs a read counter on `ResourceService` in the tests).
- No test for "unresolvable instance" and "dangling package reference": the policy API refuses to write either. No unit test of `listHeldBudgets`; `BudgetDiscoveryApiTest` covers it.
- Expiry tests sleep about three seconds each, as a write needs a future `expiresAt`.
