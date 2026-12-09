# Proposal

## Why

When a used-up budget or cap refuses a call, its row says `spending_limits.outcome` `exhausted` and nothing about
which budget did, because the row names a budget only when one pays. A budget that covers deployments through a
package (`@engineering`) cannot be tied to that package in analytics, and neither can the API key whose bound budget refused.

## What Changes

- The `spending_limits` object of a row whose `outcome` is `exhausted` gets `package`, right after `outcome`: the
  name, without `@`, of the package through which the budget or cap that decided the refusal covers the call.
- The deciding one is the budget or cap whose window sets the refusal's `retry-after`. No `package` is written when
  its `object` is `*`, names the covered deployment directly, or has no package containing it.
- When an API key's bound budget decided the refusal and `package` is written, the object
  also gets `key`, right after `package`: the key's id, never its secret.
- `shadow` mode writes both too, as it writes `exhausted` there.

Out of scope:
- `no_budget`, `budget_not_applicable` and `default_budget_not_applicable` (403) rows and `paid` rows.
- `key` for a JWT caller, an unbound key, and a refusal with no `package`.
- The refusing budget's policy and assignment paths, response bodies, headers and the metric labels.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds "Package of an exhausted budget in the analytics row", "No package in the row of an exhausted budget" and
  "Key of an exhausted bound budget in the analytics row".

## Impact

- **Code:** `server` module only (budget check, its result on the context, the row writer). **Records:** one optional
  field in the analytics row; a consumer shows it once it maps the field.
- **Motivation:** identify the packages behind limit-related rejections; covers all of it for exhausted budgets and caps.
