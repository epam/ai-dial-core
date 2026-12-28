# Proposal

## Why

Operators run paid cloud models next to free models on their own servers, which have no `pricing`, and expect those
free models to stay callable once a caller's money is spent. Today a caller over its cost limit or out of budget gets
`429` on every model, so the planned fallback to free models does not work.

## What Changes

- A model is **unpriced** when it has no `pricing`, a `pricing.unit` Core does not price (neither `token` nor
  `char_without_whitespace`), or every rate it gives is `0`. A call to it can never cost anything.
- The role `costLimit` is no longer checked on a call to an unpriced model. Token and request limits still are.
- Budgets (`shadow` and `enforce`) still decide who pays a call to an unpriced model, so `no_budget`,
  `budget_not_applicable` and a withdrawn key binding still refuse it. A used-up budget or spending cap does not.
- No spend caps are reported or enforced on a call to an unpriced model on the Messages and Responses routes,
  including a translated deployment's read-only check: no `anthropic-ratelimit-unified-*` or `x-codex-*` headers.

## Capabilities

### Modified Capabilities

- `app-to-model-accounting`: "Limits charged to the initiator" and "Translated interface not limit-checked" leave the
  cost limit out for an unpriced model; a new requirement defines an unpriced model.
- `budget-resolution`: a new requirement that a used-up budget or cap does not refuse an unpriced model.
- `spend-limit-reporting`: a new requirement that an unpriced model gets no spend caps.

## Impact

- Issue [epam/ai-dial-core#2572](https://github.com/epam/ai-dial-core/issues/2572): points 1 and 2 (the limit counts
  only priced usage; unpriced models stay callable). Point 3 needs no change: `/openai/models` already lists every
  model the caller may use.
- Out of scope: applications, routes, toolsets and interceptors, which are not models and keep today's checks; the
  analytics row and the charging of a call, which already skip a call that costs nothing.
