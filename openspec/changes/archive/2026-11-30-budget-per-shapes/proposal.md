# Proposal

## Why

A budget counts spend per user only (`per: ["subject"]`). Operators also need one pot shared by a group ("$5,000 for
the team") and an amount per tier ("$300 per tier": `strong` and `medium` counted apart, whichever model the router
picked). M2 makes `per` choose what a counter is shared by.

## What Changes

- **Four `per` shapes** on a budget policy: `["subject"]` (today), `[]` (a pool: one counter for everyone),
  `["object"]` (one counter per matched object) and `["subject", "object"]` (per user and per object). Any other
  value is refused on write as before.
- **The matched object** is the object-set member that covered the call on the chain: the alias for a tier package
  (`strong`), the model for a model list or `"*"`.
- **Counter rows.** `per` changes only the per-key of the row path; `["subject"]` rows keep their path. `_` is the
  reserved per-key for "shared by everyone"; a subject id equal to `_` is stored under another key.
- **The check** sums the rows under the per-key for `["subject"]` and `[]`, and only the matched object's rows for the
  object shapes, against `cost` (the amount per object for those shapes).
- **Reporting.** `budgets[]` of `GET /v1/user/limits` and `/v1/user/usage` reports the slice the caller draws on:
  the pool's pot, or one entry per object slice with `per` and `slice` fields; the Messages and Responses answers
  report the payer's slice.
- **The sweep** also recognises the six-folder rows of the object shapes.

## Capabilities

### Modified Capabilities
- `budget-counters`: policy `per` shapes, the row path per shape, the check against the slice, the sweep of
  object-shape rows.
- `budget-coverage`: the matched object of a covered call.
- `user-limits`: `budgets[]` entries report the slice, with `per` and `slice`.

## Impact

- Issue: [epam/ai-dial-core#2367](https://github.com/epam/ai-dial-core/issues/2367), part of the M2 epic
  [epam/ai-dial-core#2361](https://github.com/epam/ai-dial-core/issues/2361).
- Covers all of #2367 for budgets. Leaves out: caps (`attachedTo`, `cap_exhausted`; #2368), where the same `per`
  shapes will apply once a cap policy exists, since no cap kind exists today; keys as subjects (#2369); the discovery
  endpoint (#2370).
- Out of scope: changing `per` of a policy that has counters (see design Risks); migrating rows.
- Depends on #2366 (packages and chain matching) and #2365 (resolution ladder), both merged.
- Code: `config` (`PolicyAssignmentValidator`), `server` (`limiter/budget/BudgetCounterStore`, `BudgetEnforcer`,
  `EffectiveBudgets`, `BudgetPayer`, `BudgetCounterSweepService`, `data/BudgetStats`). Docs:
  `docs/dynamic-settings/policies.md`, `docs/open_api_core.yaml` (generated).
