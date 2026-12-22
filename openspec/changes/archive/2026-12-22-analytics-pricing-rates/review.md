# Review

## What shipped

- The row of a `Model` pass that Core priced per token at a positive cost carries `token_usage.rates` right after
  `deployment_price`: `prompt`, `completion`, `cache_read`, `cache_write` (cache writes no TTL bucket covers) and
  `cache_write_by_ttl`, each the rate in effect, as JSON numbers in plain notation. Each rate times its tokens, summed,
  is `deployment_price`. A background Responses job's row carries them too.
- Rows Core did not price per token at a positive cost carry none: a model without `pricing`, a model priced per
  character, a zero cost, a cost the upstream reports, and application, alias and router rows. A client's `statistics.usage_per_model` carries none.
- Docs: `docs/tracing.md` "Rates in analytics"; `docs/dynamic-settings/models.md` (`pricing`) points to it.
- Row growth, measured as the bytes of the `rates` fragment the writer adds (the rest of the row is unchanged, and
  `GfLogStoreTest` pins the fragment): 74 bytes on the row of "Above a prompt-tokens threshold", whose `token_usage`
  is 112 bytes without it, and 126 bytes on the row of "Cache writes per TTL".

## Verification

- `./gradlew checkstyleMain checkstyleTest`: pass.
- `--tests` `ModelCostCalculatorTest`, `GfLogStoreTest`, `PricingRatesAnalyticsLogApiTest`, `CostRateLimitTest`,
  `CacheWriteTtlAnalyticsLogApiTest`, `BackgroundJobServiceTest`, `RouterDecisionApiTest`, `RateLimiterTest`,
  `TokenUsageTest`: pass.
- `npx -y @fission-ai/openspec@1.14.3 validate analytics-pricing-rates --strict` and `validate --all --strict`: pass.

## Drift from design.md

- `AppliedRates` is in `token`, not `pricing`: `pricing` already depends on `token`, and `TokenUsage` holds the rates.
- `ModelCostCalculator.calculate` itself returns `CallCost` instead of a new `price` method beside it, so it keeps one
  entry point. `addCacheWriteCost` is folded into the `token` overload, which needs both of its outputs, and
  `resolveRate` returns `BigDecimal`. `CostRateLimitTest` mocks `calculate`, so its mocks return `CallCost`.
- `PricingRatesAnalyticsLogApiTest.backgroundJob` shortens the first job poll (`additionalSettingsOverrides`) and
  records the job service's rows itself, as `RouterDecisionApiTest` and `DelegatedLinkApiTest` do.

## Not done

- The full suite runs in CI after the push.
- A background Responses job's row has no `cache_write_tokens_by_ttl`, as before this change, so a consumer cannot split
  its cache writes over `cache_write_by_ttl`.
- A consumer that maps row fields to columns reads `rates` only after it maps them (named in the proposal).
