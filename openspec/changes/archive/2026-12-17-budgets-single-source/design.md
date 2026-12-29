# Design

## Context

`BudgetEnforcer.listHeldBudgets` builds the answer of `GET /v1/user/budgets` from the budget instances the caller holds,
and `BudgetEnforcer.collectStats` builds `budgets[]` and `costObject` of the limits and usage answers from the same
instances. Both read the policy path and priority from the instance, but the first does not copy them to its entries,
and only the second reports the caller's cost object.

## Effect per request

None: the values are already in memory when the answer is built; no extra Redis or blob read.

## Code map

- `BudgetEnforcer.listHeldBudgets`, `toDiscoveredBudget`: add `policy` (`BudgetInstance.policyPath()`) and `priority`
  (`instance.policy().getPriority()`).
- `BudgetEnforcer.collectStats`: the condition for the cost object (mode not `off`, root caller has claims) moves to one
  helper that `listHeldBudgets` also calls, so both routes answer alike.
- `UserBudgets`: new `costObject` (omitted when null) and `Budget.policy`, `Budget.priority`.
- `UserLimitStats.budgets` and the OpenAPI description of the two routes: deprecation text; `docs/open_api_core.yaml`.
- `docs/dynamic-settings/policies.md`: the new fields and the deprecation.
