# Design

## Context

Before a call to a model, `RateLimiter` checks the caller's token and request limits and then the role `costLimit`,
which reads one account-wide `costs` record of the caller and refuses when any window is spent. It never looks at the
model's price. In `shadow` and `enforce`, `BudgetEnforcer` then resolves the payer: it reads the standalone caps, then
walks the candidate budgets, reading each one's counters and those of its attached caps, and refuses with
`cap_exhausted` or `budget_exhausted` when none has room. On the Messages and Responses routes the same checks return
the spend caps the route turns into client headers. After the call, `RateLimiter.increase` prices it with
`ModelCostCalculator.calculate` and charges nothing when the cost is null or zero, so an unpriced model is never
charged today; only the checks before the call refuse it.

## Decisions

### D1. Both cost gates skip an unpriced model

The role `costLimit` and the budgets both refuse on money already spent, and an operator may run either one, so the
fallback to free models has to work under both. Token and request limits are not about money and stay.

**Rejected: fix the role cost limit only** - in `enforce` a used-up key budget would still refuse the free model, and
the issue reports a key budget.

### D2. Budgets still resolve the payer, without reading counters

For an unpriced model Core resolves the candidates as today, so `no_budget`, `budget_not_applicable` and a withdrawn
binding still refuse it, and takes the first candidate as the payer without reading any counter. An operator who uses
budget coverage to say which callers may use which models keeps that control, and the analytics row still names the
cost object and the budget. The first candidate is the one the walk would pick if every budget had room.

**Rejected: skip the budget check entirely** - a caller with no budget for the model could call it, and the row would
have no budget.

**Rejected: walk to the first candidate with room** - it reads counters for a call that costs nothing, and a caller
whose budgets are all used up would still be refused.

### D3. Zero rates and units Core does not price count as unpriced

A model is unpriced exactly when `ModelCostCalculator.calculate` can only return null or zero for it: no `pricing`, a
unit other than `token` and `char_without_whitespace` (or none), or every rate given, each leaf of a decision tree
included, equal to `0`. An absent `cacheRead` or `cacheWrite` falls back to the prompt rate, so it adds nothing a zero
prompt rate does not. A rate that is not a number counts as priced, so a broken config never opens the limit.

**Rejected: only a missing `pricing` block** - the issue names zero-cost models too, and an operator may declare
`"0"` rates to show the model as free in the listing.

### D4. No spend caps for an unpriced model

A free call reports no caps, as a call with the role cost limit skipped in `enforce` already does today. Claude Code
and Codex CLI act on the caps they are sent: a reached cap shown on a call that succeeds would tell the user to stop
using a model they can use.

**Rejected: report the caps but never refuse** - the client shows a spent limit and may stop sending requests on its
own.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Unpriced model, role `costLimit` spent | `429` | `200` | Unpriced model |
| Unpriced model, budget or cap used up (`enforce`) | `429` `budget_exhausted` / `cap_exhausted` | `200`, paid by the first candidate | Spent money does not refuse an unpriced model |
| Unpriced model, used-up budget (`shadow`) | Would-be rejection logged and metered | Nothing logged | Spent money does not refuse an unpriced model |
| Unpriced model, standalone cap used up, no budget covers it | `429` `cap_exhausted` | `403` `no_budget` | Spent money does not refuse an unpriced model |
| Unpriced model on Messages / Responses | Spend-cap headers, cap `429` | No spend-cap headers, no cap `429` | No spend caps for an unpriced model |
| Translated unpriced model on Messages, cap reached | `429` before the translator | Forwarded | Translated interface not limit-checked |

## Effect per request

| Call | Today | After | Measured by |
|---|---|---|---|
| Unpriced model, mode `off` | Read of the caller's `costs` record | No read | `RateLimiterTest`: the resource service is not asked for `costs` |
| Unpriced model, `shadow` / `enforce` | Standalone cap reads, then one counter read per candidate tried, plus its attached caps | No counter read | `BudgetEnforcerTest`: the counter store is not called |
| Priced model, any mode | - | Unchanged, plus a walk over the pricing rates in memory | - |

## Risks / Trade-offs

- [A model that does cost money but has no `pricing` in DIAL is now unlimited] → Today such a model is already never
  charged, so the limit only blocked it once other models had spent the money. `docs/dynamic-settings/models.md`
  states that a model without pricing is not cost-limited.
- [The first candidate is named as payer though it may be used up] → The row's budget says whose coverage admitted the
  call; the call adds `0` to it.

## Migration Plan

None. No config or stored record changes; the next call after the deploy follows the new rule.

## Code map

- `util/ModelCostCalculator.java:calculate` - the units it prices; new `isUnpriced(RoleBasedEntity)` beside it, false
  for anything but a `Model`, walking `Pricing.prompt`/`completion`/`cacheRead`/`cacheWrite` and
  `PricingRate.ifTrue`/`ifFalse`, comparing each `rate` with `BigDecimal.ZERO`.
- `limiter/RateLimiter.java:checkLimits` - `isRoleCostLimitSkipped` also true for an unpriced model, which makes
  `checkLimit` skip the cost check and report no role caps; `checkBudgetsWithSpendCaps` and the `shadow` branch reach
  the budget check unchanged.
- `limiter/RateLimiter.java:readSpendCaps` - `SpendCaps.EMPTY` when the context's deployment is unpriced (the
  translated path of `controller/SpendCapCheck.java:verify`).
- `limiter/budget/BudgetEnforcer.java:checkBudgets` - for an unpriced model skip `checkStandaloneCaps`; after the
  candidates resolve without a refusal, build the payer from the first one (`BudgetPayer` with
  `EffectiveBudgets.resolveMatchedObject` and no caps), set `BudgetCheck.paidBy` with `resolveLimitPackage`, and
  return `RateLimitResult.SUCCESS` (with `SpendCaps.EMPTY` when `isWithSpendCaps`) instead of `pickAndReport`.
- `limiter/RateLimiter.java:increase` - unchanged: charges nothing at cost null or zero.
- Tests: `util/ModelCostCalculatorTest`, `limiter/RateLimiterTest`, `limiter/budget/BudgetEnforcerTest` (their default
  test model is now priced), the new `UnpricedModelCostLimitApiTest` (`unpriced-model-cost-limit.json`: the role cost
  limit in `off`), and `ApiKeyBudgetApiTest` (`api-key-budgets.json`), `BudgetSpendCapsApiTest`
  (`budget-spend-caps.json`) and `MessagesSpendLimitApiTest` (`anthropic-spend-limits.json`), whose configs gain a
  model without `pricing`. The cost-limited models of `codex-spend-limits.json`, `anthropic-spend-limits.json` and
  `mcp-cost-limit.json` had no `pricing`, so they gain a small one to stay limited.
- Docs: `docs/dynamic-settings/roles.md` (`costLimit`), `docs/dynamic-settings/models.md` (`pricing`),
  `docs/dynamic-settings/policies.md`, `docs/anthropic-spend-limits.md`, `docs/codex-spend-limits.md`.
