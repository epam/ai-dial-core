# Proposal

## Why

The DIAL CLI and the platforms must show a person the budgets they can indicate with `X-DIAL-BUDGET` before a
session starts. Today `GET /v1/user/limits` lists budgets one entry per slice, with no value to put in the header, no
caps, no default marker, and nothing for an API key caller.

## What Changes

- **`GET /v1/user/budgets`**: the caller's effective budget instances across all cost objects, one entry each, with
  the `X-DIAL-BUDGET` value, `displayName`, `costObject`, `packages`, the caller's `default` marker, `per`, `windows`
  and `caps` (the effective standalone caps and the caps attached to the instance). Top level: `autoBudgetSelection`,
  `budgetMandatory`, `defaultBudget`. Expired and unresolvable instances are left out. A key caller gets its bound
  budget; a per-request key gets the root caller's list. No pagination, no selector, not on the call path.
- **`displayName` on a policy assignment**, optional. The assignment's wins over the policy's; when neither is set the
  name is the budget value. **BREAKING for `budgets[].displayName`** of `/v1/user/limits` and `/v1/user/usage`: the
  fallback was the policy path.
- **`packages` on `budgets[]`** of `/v1/user/limits` and `/v1/user/usage`, and on the new entries. It never lists the
  models behind a package.

## Capabilities

### New Capabilities
- `budget-discovery`: what `GET /v1/user/budgets` returns and to whom.

### Modified Capabilities
- `user-limits`: `budgets[]` gains `packages`; the display name rule gains the assignment's name and a new fallback.
- `config-store`: a policy assignment accepts `displayName`.

## Impact

- Issue: [epam/ai-dial-core#2370](https://github.com/epam/ai-dial-core/issues/2370), part of the M2 epic
  [epam/ai-dial-core#2361](https://github.com/epam/ai-dial-core/issues/2361). Covers all of #2370. Leaves out
  selecting a budget (the header and `PUT /v1/user/budgets/default` exist) and any change to `/v1/user/info`.
- Depends on #2365, #2366, #2368 and #2369: the ladder, packages, caps and key budgets this endpoint reports.
- Code: `config` (`PolicyAssignment`, `PolicyAssignmentValidator`), `server` (`LimitController`, `BudgetEnforcer`,
  `EffectiveBudgets`, `BudgetCounterStore`, `BudgetStats`). Docs: `docs/dynamic-settings/policies.md`,
  `docs/open_api_core.yaml` (generated).
