# Proposal

## Why

Budgets pay only for JWT callers today. API keys are still limited by the role `costLimit`, so a project's
application keys cannot be put on a budget. This change makes every API key a budget subject bound to exactly one
budget, so key calls are paid, capped and reported like user calls, and the role `costLimit` retires for keys in
`enforce`.

## What Changes

- **Canonical key id.** Every project key has an id `keys/platform/<name>`. A blob key's id is its path. A
  file-config key gets an `id` field, checked for shape and uniqueness. File migration names the blob after it.
- **Binding on the key.** A key record gets `budget`: `{"policy": "<policy path>", "costObject": "<cost object>"}`.
  From it Core derives the key's assignment in memory: instance `<costObject>/key:<name>`, subject `key` `EQUAL`
  `<key id>`. Key `PUT`, manifest apply and file config write the key and its binding as one record, so they never
  disagree.
- **Single writer.** A stored policy or assignment whose subject has a rule on the `key` source is refused with 422,
  and so is an assignment id starting with `key:`, on `PUT` and on manifests. Only the key's `budget` binds a key.
- **The bound budget pays.** A bound key's calls, and the calls its chain makes with per-request keys, are paid by
  its bound budget only, as a standing indication. The cost object is the binding's. Answers: 403
  `budget_not_applicable` (does not cover the call), 429 `budget_exhausted`, and 403 `no_budget` when the binding's
  policy is gone or can no longer be bound (withdrawn); the key is kept. `X-DIAL-BUDGET` naming another budget gets
  400 `budget_mismatch`. `cost_object_mismatch` does not apply to keys.
- **Keys and subject rules.** A `key` rule never matches a JWT caller. For a key caller only `key` and `roles` rules
  match, and `roles` matches the key's roles. An unbound key in `shadow` is walked over its `project` with those
  rules, so a role rule reaches users and keys alike.
- **Mode scoping.** `budget` is required on a key write in `shadow` and `enforce` (400 without it) and optional in
  `off`, where a binding is still checked and stored. In `shadow` each rebuild logs the unbound keys. In `enforce`
  Core does not start, and does not take a config, while a key is unbound.
- **Counters.** A key's per-key folder is `key:<name>`, for the key `keys/platform/<name>`. A rebuild counts a bound key as a live assignment, so the
  sweep keeps its rows. `PUT /v1/keys/...?copyCounters=true` copies the key's current day and month spend from its
  role cost records into the bound budget's rows, so this period's spend stays counted.
- **Role cost limit.** In `enforce` the role `costLimit` is not read for key callers, and the spend caps of the
  Messages and Responses routes come from the bound budget.

Out of scope: the script that proposes a budget per key from its role `costLimit` (outside Core, #2361); `Key.owner`;
budgets of key callers in `GET /v1/user/limits` and `/v1/user/usage`; dropping `Key.project` from the record (still
the key's identity for role limits and the unbound walk).

## Capabilities

### New Capabilities
- `budget-subjects`: whom a budget's subject rules reach (JWT callers, API key callers, the `key` source) and which
  writes may create a rule on `key`.
- `key-budget-binding`: a key's `budget` binding, its validation and mode scoping, the boot guard, and the counter copy.

### Modified Capabilities
- `budget-resolution`: the payer of a key caller's call (bound budget, unbound walk in `shadow`), `budget_mismatch`,
  and the key's cost object.
- `budget-counters`: the `key:<name>` rows, the sweep for bound keys, shadow rejections naming the key, and the
  role `costLimit` for keys in `enforce`.
- `spending-refusals`: the 403 and 400 refusals for key callers.
- `spend-limit-reporting`: spend caps of key callers in `enforce` come from the bound budget.
- `analytics-log`: `spending_limits` on a key caller's row.
- `config-store`: the canonical key id, the file key's `id` field, key migration naming, and `Key` after `Policy` in a
  manifest batch.

## Impact

- Issue epam/ai-dial-core#2369 (part of #2361, Spending Limits M2). Covered: every point of "What to build" and every
  acceptance criterion, except the bulk script, which lives outside Core.
- Supersedes: none.
- Two departures from the issue's wording, argued in design.md: the binding lives on the key record rather than in a
  stored assignment blob (D2), and a rule on `key` cannot be written directly at all, so only `EQUAL` on one key id
  ever exists (D4).
- Code: `config/Key`, `config/policy/{CostObjectIndex,PolicyAssignmentValidator}`, `server/config/{KeyValidator,
  FileConfigStore,MergedConfigStore}`, `server/controller/{ConfigResourceController,ConfigFileMigrateController}`,
  `server/service/config/ConfigApplyService`, `server/service/policy/PolicyService`, `server/data/ApiKeyData`,
  `server/limiter/RateLimiter`, `server/limiter/budget/{BudgetEnforcer,EffectiveBudgets,BudgetCounterStore,
  BudgetCounterSweepService,CostObject}`.
- Docs: `docs/dynamic-settings/keys.md`, `docs/dynamic-settings/policies.md`, `docs/error_codes.md`.
