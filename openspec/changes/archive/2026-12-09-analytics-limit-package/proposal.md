# Proposal

## Why

When a used-up budget or cap refuses a call, its row says `spending_limits.outcome` `exhausted` and nothing about
which budget did, because the row names a budget only when one pays. A budget that covers deployments through a
package (`@engineering`) cannot be tied to that package in analytics. A `paid` row names its budget by `policy` and
`assignment`, but not the package it covers the call by.

## What Changes

- The `spending_limits` object of a row whose `outcome` is `exhausted` or `paid` gets `package`, right after `outcome`:
  the name, without `@`, of the package through which the budget that decided covers the call. For `paid` that is the
  budget that pays; for `exhausted`, the budget or cap whose window sets the refusal's `retry-after`.
- No `package` is written when that budget's `object` is `*`, names the covered deployment directly, or has no package
  containing it, nor for `no_budget`.
- `shadow` mode writes `package` too, as it writes `exhausted` there.

Out of scope:
- `no_budget`, `budget_not_applicable` and `default_budget_not_applicable` (403) rows, which name no package.
- The refusing budget's policy and assignment paths, response bodies, headers and the metric labels.
- The API key of the call: the rows already carry `api_key` (see the `analytics-log` requirement "API key in the analytics row").
- A standalone cap used up in `shadow` mode, which still sets no outcome.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds "Package of the budget in the analytics row" and "No package in the row of a budget", and rewords
  "Spending limits in the analytics row": `exhausted` is also the outcome of a used-up cap.

## Impact

- **Code:** `server` module only (budget check, its result on the context, the row writer). **Records:** one optional
  field in the analytics row; a consumer shows it once it maps the new field. No stored record changes.
- **Motivation:** identify the packages behind limit-related rejections and payments. The review of PR #2489 (`package` on
  `paid` rows) is part of this change.
