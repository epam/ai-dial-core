# Design

## Context

When a `Model` pass answers 200 with usage, Core charges the caller's limits, and that step prices the call. For
`unit: token` the cost calculation picks one rate each for prompt, completion and cache-read tokens. A rate can be a
decision tree over the call's own usage. For cache writes it picks one rate per cache TTL bucket the upstream reports,
plus one for the cache-write tokens no bucket covers. It multiplies each rate by its tokens and adds the products up.
Core keeps only the sum: it becomes `deployment_price` and `price` on the `TokenUsage` the row writes, and the rates
are dropped. A background Responses job is priced the same way when the job ends, on the usage its row writes. The
router's row and an application's row build their usage from the rolled-up cost and write no `deployment_price` of
their own.

## Decisions

### D1. The row carries the rates applied, not the name of a branch
A leaf of a pricing tree is a bare rate string. Nothing names a branch, so the rate is the one fact Core has. With the
rates, a consumer tells the branches apart (a model shows two prompt rates) and splits the price into its parts. None
of this needs a config change.

**Rejected: a `label` on a tree leaf, written to the row** - a new config field. Today a leaf is a string, and an
object without `test` is refused, so a config with labels fails to load on a Core without them, which breaks a rolling
upgrade and a rollback.
**Rejected: the results of the tests along the path (`[true, false]`)** - they mean nothing without the config of that
moment.

### D2. Every rate the price multiplies, and only those
`prompt`, `completion` and `cache_read` are present whenever the pricing has them, even for zero tokens: the
calculation multiplies them on every call, and they show the branch of a call that had, say, no completion tokens.
`cache_write` and `cache_write_by_ttl` are present only for the tokens they priced, because the calculation resolves a
cache-write rate only for tokens it has. So `deployment_price` is always the sum of each rate times the tokens it
priced. A rate is the one in effect: the prompt rate where `cacheRead` or `cacheWrite` is unset or its tree ends at a
branch left out.

The tokens priced are the row's counts, with two exceptions that exist today. An answer with
`custom_fields.upstream_usage` is priced on the cache counts reported there, which its own `usage` may leave out. A
background job's row carries no `cache_write_tokens_by_ttl`, though its cache writes are priced per TTL.

**Rejected: every rate the config defines, resolved for the call** - a `cache_write` resolved without a TTL, beside
tokens that were all priced per TTL, reads as if it had applied.
**Rejected: only rates whose token count is above zero** - hides the branch of a call that read its whole prompt
from the cache.

### D3. The rates come out of the price calculation, not a second evaluation when the row is written
The config reloads while Core runs, so a second evaluation at write time can read a newer config than the one that
priced the call. It would also need the usage node and the model's `pricing` again at write time, and the background
job's row path has neither.

**Rejected: evaluating the trees in the row writer** - can disagree with `deployment_price`, and needs the pricing
inputs carried to every row path.

### D4. Rates only where `deployment_price` is Core's own price per token
The rates explain the number next to them. They are written when the calculation priced per token and the cost is
positive, the same condition under which Core sets `deployment_price` from its own calculation. A cost the upstream
reports in `usage`, a zero cost, a per-character price and a rolled-up `price` have no Core rate per token behind them.
A model's request served through a translator is not priced; the call the translator makes back to Core is.

**Rejected: rates on an application or router row, one list per model** - that is `usage_per_model`'s job, and that
list goes to clients.
**Rejected: per-character rates too** - they multiply characters, which the row does not carry, and a per-character
rate cannot be a tree.

### D5. The rates stay on `TokenUsage`, outside its JSON
`TokenUsage` is parsed from upstream bodies and written to the token-stats record. Keeping the rates outside its JSON,
as `cacheWriteTokensByTtl` is, means only the row writer reads them, and an upstream body cannot set them.

**Rejected: a JSON field of `TokenUsage`** - lets an upstream set `rates`, and puts them in the token-stats record.

### D6. Rates are JSON numbers in plain notation
They sit beside `deployment_price` and `price`, which are numbers. Plain notation (`0.0000003`, not `3E-7`) is what a
reader of the row sees in the config.

**Rejected: the config's text verbatim, as JSON strings** - the config accepts any text a double parses (`3e-7`,
`.0000003`), so one rate would reach the data spelled several ways, and a consumer would parse a second format.

### D7. `rates` is one object in `token_usage`, right after `deployment_price`
The rates belong with the counts they multiply and the price they explain. One object takes a new kind of token or a
new TTL without a new field.

**Rejected: flat fields (`prompt_rate`, `cache_write_1h_rate`)** - a row format change for every new TTL.
**Rejected: a top-level `pricing`** - reads as the model's config, not as what one call was charged.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| Row of a `Model` pass Core priced per token at a positive cost | `deployment_price`, `price` | also `token_usage.rates` | Rates in the analytics row |
| Row of a background Responses job Core priced per token | `deployment_price`, `price` | also `token_usage.rates` | Rates in the analytics row |

## Effect per request

| | Today | After |
|---|---|---|
| `Model` pass priced per token | resolves 3 rates, plus 1 per TTL bucket and 1 for uncovered cache writes, then multiplies | the same resolution; the resolved rates are kept in one small object |
| Its analytics row | - | one `rates` object, measured in task 1.8 |
| Every other pass | - | none |

No new body parse and no new Redis or blob round trip: the rates come from the calculation that already runs.

## Risks / Trade-offs

- [Every priced model row grows by one object] -> measured on the rows of the scenarios (task 1.8) and recorded in
  review.md. It is small next to a row that carries the bodies.
- [Consumers do not read the field yet] -> named as a dependency in the proposal; old rows have no `rates`, and
  nothing can backfill them.
- [A rate with more digits than a consumer's decimal column keeps] -> the row keeps the config's digits; the
  consumer chooses its scale.

## Migration Plan

None. No config field changes and no stored record changes other than the row. While pods of both versions run, rows
from old pods have no `rates`. A rollback stops writing them.

## Code map

- `server/.../util/ModelCostCalculator.java:calculate` - returns `CallCost`, the cost and the rates. The `token`
  overload resolves `promptRate`, `completionRate` and `cacheReadRate` through `resolveRate`, now as `BigDecimal`; its
  cache-write loop, which replaces `addCacheWriteCost`, resolves one rate per bucket and one for the uncovered rest.
  The `char_without_whitespace` overload returns no rates. Its one production caller is `RateLimiter.increase`;
  `CostRateLimitTest` mocks it.
- `server/.../token/AppliedRates.java` (new) - `prompt`, `completion`, `cacheRead`, `cacheWrite` (nullable
  `BigDecimal`) and `cacheWriteByTtl` (ordered map, longest TTL first, as `CacheWriteSplit.cut` returns the buckets).
  In `token` beside `PromptTokensDetails`, since `pricing` already depends on `token`.
- `server/.../pricing/CacheWriteSplit.java:cut` - the buckets and their order, the same ones `forCall` gives
  `cache_write_tokens_by_ttl`.
- `server/.../limiter/RateLimiter.java:increase` - sets `cost` and `aggCost` when the cost is positive; set the rates
  there too.
- `server/.../token/TokenUsage.java` - a `@JsonIgnore` field for the rates beside `cacheWriteTokensByTtl`; `assign`
  copies it, as it copies every field but `aggCost`.
- `server/.../log/GfLogStore.java:append(AnalyticsLogContext, LogEntry)` - write `rates` right after
  `deployment_price`, each number with `BigDecimal.toPlainString`.
- `server/.../controller/BaseDeploymentPostController.java:increaseLimits` and
  `server/.../service/BackgroundJobService.java:processResult` - the two callers of `RateLimiter.increase`. Both pass
  the `TokenUsage` the row writes, so neither changes.
- `server/.../log/AnalyticsLogContext.java:routerRow` - builds a new `TokenUsage` with only `aggCost`, so a router row
  gets no rates; no change.
- `server/.../token/UsagePerModel.java` (constructor) - copies named fields only, so `usage_per_model` gets no rates;
  no change.
- `server/.../pricing/PricingRateEvaluator.java:evaluate` - no change.
- Tests: `ModelCostCalculatorTest`, `GfLogStoreTest`, and a new `PricingRatesAnalyticsLogApiTest` with
  `dial-config/pricing-rates.json` (models `m`, `m2`, `c`, `m3`, `m4`, `pc` and application `app`). Its background job test
  follows `RouterDecisionApiTest:backgroundResponsesJobDecidedAndRecorded`.
- Docs: `docs/tracing.md` (a section "Rates in analytics" after "Cache writes per TTL in analytics") and
  `docs/dynamic-settings/models.md` (`pricing`: the row carries the rates applied).
