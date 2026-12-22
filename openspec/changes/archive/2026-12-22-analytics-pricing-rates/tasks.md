# Tasks

## 1. Rates in the row

- [x] 1.1 `ModelCostCalculatorTest`: the rates of both branches of a `promptTokens` tree (scenarios "Above a
  prompt-tokens threshold" and "Below the threshold"), the cache rates defaulting to the prompt rate ("Cache rates
  default to the prompt rate"), one rate per TTL bucket ("Cache writes per TTL"), the rate of the uncovered rest
  ("Cache writes no bucket covers") and no rates for `char_without_whitespace` ("Model priced per character"). In each,
  the sum of rate times tokens equals the cost.
- [x] 1.2 `GfLogStoreTest`: `testRatesAreWrittenAfterDeploymentPrice`, `testRatesOfCacheWritesKeepTheTtlOrder`,
  `testRatesAreOmittedWhenNull` and `testRatesUsePlainNotation`
- [x] 1.3 `PricingRatesAnalyticsLogApiTest` with `dial-config/pricing-rates.json`: `aboveThreshold` ("Above a
  prompt-tokens threshold"), `belowThreshold` ("Below the threshold"), `cacheRatesDefaultToPrompt` ("Cache rates
  default to the prompt rate"), `cacheWritesPerTtl` ("Cache writes per TTL"), `cacheWritesNoBucketCovers` ("Cache
  writes no bucket covers"), `cacheReadTreeWithoutTheBranchTaken` ("Cache-read tree without the branch taken"),
  `modelWithoutPricing` ("Model without pricing"), `upstreamReportsCostAndRates` ("Upstream reports a cost and rates"),
  `zeroCost` ("Zero cost"), `modelPricedPerCharacter` ("Model priced
  per character"), `applicationRowAndClientStatistics` ("Application row and the client's statistics") and
  `backgroundJob` ("Background job")
- [x] 1.4 `AppliedRates`; `ModelCostCalculator.calculate` returns the rates with the cost, and its cache-write loop
  collects one rate per bucket and one for the uncovered rest
- [x] 1.5 `TokenUsage` rates field (`@JsonIgnore`, copied by `assign`); `RateLimiter.increase` sets it beside `cost`
  when the cost is positive
- [x] 1.6 `GfLogStore.append`: `rates` right after `deployment_price`, numbers in plain notation
- [x] 1.7 `./gradlew checkstyleMain checkstyleTest` and `ModelCostCalculatorTest`, `GfLogStoreTest`,
  `PricingRatesAnalyticsLogApiTest`, `CostRateLimitTest`, `CacheWriteTtlAnalyticsLogApiTest`,
  `BackgroundJobServiceTest` and `RouterDecisionApiTest` with `--tests`
- [x] 1.8 Measure the row growth: the bytes of the rows of "Above a prompt-tokens threshold" and "Cache writes per
  TTL", with and without `rates`, recorded in review.md

## 2. Docs and checks

- [x] 2.1 `docs/tracing.md`: a section "Rates in analytics" after "Cache writes per TTL in analytics": what `rates`
  holds, that the rates and the counts give back `deployment_price`, and which rows have none
- [x] 2.2 `docs/dynamic-settings/models.md` (`pricing`): the analytics row carries the rates a call was priced at
- [x] 2.3 `./gradlew checkstyleMain checkstyleTest`, the test classes of group 1 with `--tests`, and
  `npx -y @fission-ai/openspec@1.14.3 validate analytics-pricing-rates --strict`

## Workflow follow-up

- This is not a small change, so a draft PR carries `proposal.md` and the spec delta before the code is written.
- After apply: `review.md`, then `npx -y @fission-ai/openspec@1.14.3 archive analytics-pricing-rates -y` and
  `validate --specs --strict`.
