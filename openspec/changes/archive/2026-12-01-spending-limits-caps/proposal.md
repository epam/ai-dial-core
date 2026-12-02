# Proposal

## Why

Budgets pay; nothing yet limits what a budget or the whole company may spend. Operators need "no more than $500 on
opus within the project's budget" (an attached cap) and a ceiling over a cost object or over every call (a
standalone cap). A cap only refuses and never pays.

## What Changes

- **A second policy kind, `cap`** (`quantity: cost` only; `tokens` and `requests` stay rejected). A cap has no
  `priority`. Its `per` takes the four shapes of budgets and its `cost` is the amount per slice.
- **Attached caps.** An assignment of a cap policy carries `attachedTo: "<costObject>/<id>"`, the id of a budget
  instance in the same cost object. The cap is effective when its host is the payer being checked, its subject matches
  the caller, its object covers the call along the chain, and it is not expired. A cap with no room in a window makes
  its host used up for that call: a declared payer answers 429 `budget_exhausted`, and the walk goes on to the next
  candidate. Calls the cap does not cover are still paid by the host. The cap is charged with its host.
  Deleting a host with attached caps is refused.
- **Standalone caps.** A cap policy that pins its subject, with or without a `costObject`, applies by itself; a cap
  with a `costObject` and no pinned subject is bound by an assignment without `attachedTo`. A cap with a `costObject`
  counts the calls whose effective cost object it is; one without counts every call. A cap's `TRUE` subject reaches
  every call in its scope, however the cost object arrived.
- **The check.** Every effective standalone cap must have room in every window, before the payer is resolved, for
  indicated, default and walked payers alike: 429 `cap_exhausted` with `Retry-After`. Order: standalone caps, then the
  payer ladder, with attached caps inside the payer step.
- **Charging.** Caps are charged in the call's cost pass, and only when a budget pays. A call no budget pays charges no
  cap. Shadow mode logs and meters cap refusals.
- **Counter rows.** `platform/limits/<costObject>/budgets/<host>/caps/<cap>/<per-key>[/<object>]/costs` for an attached
  cap, `platform/limits/<costObject>/caps/<cap>/...` and `platform/limits/caps/<cap>/...` for standalone caps; the
  sweep removes closed rows of caps that no longer exist.
- **Config rules.** `attachedTo` moves from "reserved on the policy" to a field of the assignment; on a policy it
  stays refused. `caps` is reserved as a cost object name.

## Capabilities

### Modified Capabilities
- `budget-counters`: the cap kind, the cap and attachment rules on write, cap counter rows, the cap check and charge,
  the sweep of cap rows, reserved names.
- `budget-resolution`: where the cap checks sit in the ladder, and how an attached cap makes its host used up.
- `spending-refusals`: `cap_exhausted` (429, `Retry-After`), its metric and shadow behaviour.
- `spend-limit-reporting`: a cap refusal on the Messages and Responses routes.

## Impact

- Issue: [epam/ai-dial-core#2368](https://github.com/epam/ai-dial-core/issues/2368), part of the M2 epic
  [epam/ai-dial-core#2361](https://github.com/epam/ai-dial-core/issues/2361). Covers all of #2368. Leaves out: keys as
  subjects (#2369) and the discovery endpoint (#2370); reporting caps in `budgets[]` of `GET /v1/user/limits`; token and
  request caps, which stay role limits.
- Assumptions the issue leaves open: a cap policy that pins its subject applies by itself and takes no assignment; an
  attached cap's assignment sits in the host's cost object folder; the kind of a stored policy cannot change.
- Depends on #2365 (ladder) and #2367 (per shapes), both merged.
- Code: `config` (`Policy`, `PolicyKind`, `PolicyAssignment`, `PolicyAssignmentValidator`, `CostObjectIndex`),
  `server` (`PolicyService`, `ConfigPostProcessor`, `limiter/budget/BudgetEnforcer`, `BudgetCounterStore`,
  `EffectiveBudgets`, `BudgetPayer`, `BudgetCounterSweepService`). Docs: `docs/dynamic-settings/policies.md`,
  `docs/error_codes.md`, `docs/open_api_core.yaml` (generated).
