# Proposal

## Why

When a used-up budget or cap refuses a call, its row says `spending_limits.outcome` `exhausted` and nothing about
which budget did, because the row names a budget only when one pays. A budget that covers deployments through a
package (`@engineering`) cannot be tied to that package in analytics, and neither can the API key whose bound budget
refused. A `paid` row names its budget by `policy` and `assignment`, but not the package it covers the call by.

## What Changes

- The `spending_limits` object of a row whose `outcome` is `exhausted` or `paid` gets `package`, right after `outcome`:
  the name, without `@`, of the package through which the budget that decided covers the call. For `paid` that is the
  budget that pays; for `exhausted`, the budget or cap whose window sets the refusal's `retry-after`.
- No `package` is written when that budget's `object` is `*`, names the covered deployment directly, or has no package
  containing it, nor for `no_budget`.
- When an API key's bound budget decided an exhausted refusal and `package` is written, the row also gets a top-level
  `keyId`, right after `user`: the key's id as a string, never its secret.
- `shadow` mode writes both too, as it writes `exhausted` there.

Out of scope:
- `no_budget`, `budget_not_applicable` and `default_budget_not_applicable` (403) rows, which name no package.
- `keyId` for a JWT caller, an unbound key, a standalone cap, a refusal with no `package`, and `paid` rows.
- The refusing budget's policy and assignment paths, response bodies, headers and the metric labels.
- A standalone cap used up in `shadow` mode, which still sets no outcome.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds "Package of the budget in the analytics row", "No package in the row of a budget" and
  "Key of an exhausted bound budget in the analytics row".

## Impact

- **Code:** `server` module only (budget check, its result on the context, the row writer). **Records:** optional
  fields in the analytics row; a consumer shows them once it maps the new fields. No stored record changes.
- **Motivation:** identify the packages behind limit-related rejections and payments. The review of PR #2489 (the place and
  name of the key, `package` on `paid` rows) is part of this change.
