# Design

## Context

When a `Model` pass answers 200, Core parses its usage into one `TokenUsage` and prices it. For Anthropic Messages
usage (native, or carried by an adapter in `custom_fields.upstream_usage`), pricing reads the cache writes per TTL from
`usage.cache_creation` and prices each bucket with the `cacheWrite` rate its `ttl` selects; the log gets only the
total `cache_write_tokens`. A chain started with an API key knows the key's id at the root (`keys/platform/<name>`);
the per-request keys below carry it only while spending limits are on, and no row writes it. In decision mode Core
walks the router's candidates and records every skipped or failed one in the decision; the router's row writes that
record as `decision`, while the row of the deployment that served it carries none. A background Responses job writes
its row from a record saved at the start, which already keeps the decision.

## Decisions

### D1. The TTL split is the one pricing uses, computed once from the same usage
Core builds the split with the bucket list pricing already reads (`StandardFieldResolver.cacheWriteBuckets`, longest
TTL first) and cuts each bucket to what is left of `cache_write_tokens`, as pricing does. Pricing reads the same split,
so the row and the price never disagree. Core builds it only when `cache_write_tokens` is above zero, so calls without
cache writes pay nothing.

**Rejected: parse `cache_creation` in `MessagesTokenUsageParser`** - misses the adapter's `upstream_usage` on chat
completions, which pricing reads, and needs the cut rule a second time.
**Rejected: build it inside the cost calculation** - the calculation runs only for a model with `pricing` and with
Redis; the split is usage, and a model without pricing should report it too.

### D2. The split goes to the analytics row only, not to `statistics.usage_per_model`
`PromptTokensDetails` is also what a client gets in `statistics.usage_per_model` and what Core reads from an upstream
body. The split is kept on `TokenUsage` outside its JSON, and only the row writer reads it.

**Rejected: a field of `PromptTokensDetails`** - changes the client's answer and the token-stats record, and lets an
upstream body set the field.

### D3. The split is an object of TTL to tokens, not one field per TTL
`{"1h": 300, "5m": 200}` takes a new TTL without a new field. Only buckets with tokens are written; tokens no bucket
covers (`cache_write_tokens` minus the sum) are the ones priced with no TTL.

**Rejected: `cache_write_5m_tokens` and `cache_write_1h_tokens`** - a row format change for every new TTL.

### D4. The key's id is passed down whatever `spendingLimits.mode` is
Every row of the chain then names the key, including the model rows under an application, where the price is.
`ApiKeyData.keyId` exists since 0.51.0, so pods of 0.51.0 and later read keys that carry it. Every reader of the id
(`BudgetEnforcer`) checks the mode itself, so budgets do not change with `off`.

**Rejected: keep the gate** - with spending limits off, which is the default, only the root row would name the key.
**Rejected: read it from `originalKey`** - `Key.id` is write-only in JSON, so the per-request key's copy has none.

### D5. `api_key` is an object after `cost_object`
`{"id": "keys/platform/imf-app"}`, beside the other caller fields, leaves room for a stable id later (out of scope). A
file key that declares no `id` writes none: Core has no name for it but its secret.

**Rejected: a flat `api_key_id`** - a second field for the stable id would be split from it.

### D6. The serving row gets `selection` with `router` and `attempt`, not a copy of `decision`
`attempt` is the number of candidates tried up to and including the one that served, across every verdict: 1 is the
router's first pick, more is a fallback. `router` joins the row to the router's row without the span tree.

**Rejected: the whole `decision` on the serving row too** - doubles the candidate list and attempts on every decided
request, and the router's row already has them.
**Rejected: a boolean `fallback`** - drops how far down the list the call went; `attempt > 1` gives it.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Row of a `Model` pass with cache writes split by TTL | `cache_write_tokens` only | also `cache_write_tokens_by_ttl` | Cache writes per TTL in the analytics row |
| Row of a chain started with an API key | project and cost object | also `api_key.id` | API key in the analytics row |
| Per-request key of a chain started with an API key, spending limits off | no `keyId` | `keyId` | API key in the analytics row |
| Background job record | no key id | `keyId` | API key in the analytics row |
| Row of the deployment that served a decided request | no router pick | `selection` | Router pick in the serving row |
| Interceptor key, and job record, of a router's candidate behind its own interceptors | no router pick | `selection` | Router pick in the serving row |

## Effect per request

| | Today | After |
|---|---|---|
| Model pass with cache writes > 0, non-streamed | one parse of the response body, for pricing only | one parse, shared by the split and pricing |
| Model pass with cache writes > 0, streamed | the live usage node read for pricing | the same node read once more for the split |
| Every other pass | - | none |
| Per-request key, spending limits off | no `keyId` | `keyId` string added |
| Interceptor key of a router's candidate | - | `selection` object added |

Measured by `ModelCostCalculatorTest` and the API tests asserting one row per call; no new Redis or blob round trip.

## Risks / Trade-offs

- [Rolling upgrade from a Core before 0.51.0] -> a pod without `ApiKeyData.keyId` refuses a per-request key that
  carries it, so calls through applications fail on old pods while both run. Upgrade through 0.51.0, or roll out
  without mixing.
- [The key's id is its name] -> a key deleted and created again under the same name keeps the id. Stated in the docs;
  the stable id is a separate change.
- [Consumers do not read the fields yet] -> named as a dependency in the proposal.

## Migration Plan

None for config. The job record ignores unknown fields both ways: a job a pod of the old version finishes has no
`api_key.id` or `selection`. Rollback to 0.51.x reads per-request keys with `keyId`.

## Code map

- `server/.../pricing/StandardFieldResolver.java:cacheWriteBuckets` and `server/.../pricing/UsageEvalContext.java:build`,
  `cacheWriteBuckets` - the bucket list.
- `server/.../pricing/CacheWriteSplit.java` - `cut` (the buckets cut to a total), `total` (the total pricing bills) and
  `forCall` (the row's split, read only when `cache_write_tokens > 0`); used by
  `util/ModelCostCalculator.java:calculate`, `addCacheWriteCost` and by the controller.
- `server/.../controller/BaseDeploymentPostController.java` (the `Model` branch after `parseTokenUsage`) - set the split
  on the `TokenUsage` when `cache_write_tokens > 0`, from `context.getPricingUsageNode()` or the response body parsed
  there, with `interfaceType()`; pricing (`increaseLimits`) then reads that node instead of parsing the body again.
- `server/.../token/TokenUsage.java` - `cacheWriteTokensByTtl`, `@JsonIgnore`; `assign` copies it.
- `server/.../log/GfLogStore.java:append(AnalyticsLogContext, LogEntry)` - write the split inside
  `prompt_tokens_details`, `api_key` after `cost_object`, `selection` where `decision` goes.
- `server/.../log/AnalyticsLogContext.java:from(ProxyContext, String)`, `from(BackgroundJobRecord, ...)`, `routerRow`
  - add `apiKeyId` and `selection`; `routerRow` clears `selection`.
- `server/.../data/RouterDecision.java` - `Selection`; `toSelection()` from `router.getName()` and the attempts, plus the
  current candidate unless its failure is already the last attempt (no new verdict replaced it), and
  `AnalyticsDecision.toSelection()` for a job record an older Core wrote.
- `server/.../data/ApiKeyData.java` - `selection`, set by `BaseInterceptorController.handle` from the decision or the
  incoming interceptor key; `resolveSelection` is the row's pick (decision, else the chain's on the pass it ends in).
- `server/.../data/BackgroundJobRecord.java` - `selection`, from `ApiKeyData.resolveSelection`.
- `server/.../data/ApiKeyData.java:initFromContext` - drop the `spendingLimits.mode` gate on `keyId`.
- `server/.../data/BackgroundJobRecord.java:from(ProxyContext, UnaryOperator)` - add `keyId`.
- `server/.../limiter/budget/BudgetEnforcer.java:isKeyCaller`, `listHeldBudgets` - read `keyId` and check the mode; no
  change.
- Tests: `CacheWriteSplitTest`, `CacheWriteTtlAnalyticsLogApiTest`, `ApiKeyAnalyticsLogApiTest` with
  `dial-config/api-key-analytics.json`, `GfLogStoreTest`, `RouterDecisionApiTest`, `ModelCostCalculatorTest`.
- Docs: `docs/tracing.md`, `docs/dynamic-settings/models.md` (`ttl` under `pricing`), `docs/dynamic-settings/keys.md`
  (`id`).
