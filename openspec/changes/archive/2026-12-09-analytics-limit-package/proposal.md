# Proposal

## Why

When a used-up budget or cap refuses a call, its row says `spending_limits.outcome` `exhausted` and nothing about
which budget did, because the row names a budget only when one pays. A budget that covers deployments through a
package (`@engineering`) cannot be tied to that package in analytics. A `paid` row names its budget by `policy` and
`assignment`, but not the package it covers the call by. The row of a call made by an API key has an empty `user.id`
and names no key, so the calls of one key cannot be told from another's.

## What Changes

- The `spending_limits` object of a row whose `outcome` is `exhausted` or `paid` gets `package`, right after `outcome`:
  the name, without `@`, of the package through which the budget that decided covers the call. For `paid` that is the
  budget that pays; for `exhausted`, the budget or cap whose window sets the refusal's `retry-after`.
- No `package` is written when that budget's `object` is `*`, names the covered deployment directly, or has no package
  containing it, nor for `no_budget`.
- The row of a call made by an API key that has an `id` gets a top-level `keyId`, right after `user`: the key's id as a
  string, never its secret. It is written whatever the outcome and `spendingLimits.mode`, in error rows and in the row of a
  background job. A per-request key names the key that started the chain.
- The stored background job record gets a nullable `keyId`, so that the row of a job can name the key.
- `shadow` mode writes `package` too, as it writes `exhausted` there.

Out of scope:
- `no_budget`, `budget_not_applicable` and `default_budget_not_applicable` (403) rows, which name no package.
- The refusing budget's policy and assignment paths, response bodies, headers and the metric labels.
- The key in spans and log lines.
- A standalone cap used up in `shadow` mode, which still sets no outcome.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds "Package of the budget in the analytics row", "No package in the row of a budget" and
  "API key in the analytics row".

## Impact

- **Code:** `server` module only (budget check, the row context and its writer, the background job record). **Records:**
  optional fields in the analytics row, and one nullable field in the stored background job record; pods of the old and the
  new version read each other's records. A consumer shows the new fields once it maps them.
- **Motivation:** identify the packages behind limit-related rejections and payments, and the API key of a call. The review
  of PR #2489 (the place and name of the key, `package` on `paid` rows, the key on every row of a key call) is part of this change.
