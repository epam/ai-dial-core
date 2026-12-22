# Tasks

## 1. Cache writes per TTL

- [x] 1.1 `CacheWriteSplitTest`: two TTLs longest first, buckets above the total cut (scenario "Buckets above the
  total"), the live usage node over the body, the adapter's `upstream_usage` on a chat completion, no split reported,
  no read without cache writes, and `notInTheClientsStatistics` (requirement "Cache writes per TTL stay out of the
  client's statistics")
- [x] 1.2 `GfLogStoreTest`: `testCacheWriteTokensByTtlIsWrittenAfterCacheWriteTokens` (scenario "Two TTLs") and
  `testNoCacheWriteTokensByTtlWithoutSplit`
- [x] 1.3 `CacheWriteTtlAnalyticsLogApiTest`: `testTwoTtlsOnModelWithoutPricing` (scenarios "Two TTLs" and "Model
  without pricing"), `testStreamedCall` (scenario "Streamed call") and `testNoSplitReported` (scenario "No split
  reported")
- [x] 1.4 `CacheWriteSplit` (`cut`, `total`, `forCall`); `ModelCostCalculator.calculate` and `addCacheWriteCost` use it
- [x] 1.5 `TokenUsage.cacheWriteTokensByTtl` (`@JsonIgnore`, copied by `assign`); set in `BaseDeploymentPostController`
  for a `Model` pass
- [x] 1.6 `GfLogStore.append`: `cache_write_tokens_by_ttl` inside `prompt_tokens_details`
- [x] 1.7 `./gradlew checkstyleMain checkstyleTest` and the test classes above with `--tests`

## 2. API key in the row

- [x] 2.1 `ApiKeyAnalyticsLogApiTest` (spending limits `off`): `testDirectCallWithKey`, `testModelCalledByAnApplication`,
  `testFileKeyWithoutAnId` and `testTokenCaller`
- [x] 2.2 `GfLogStoreTest`: `testApiKeyIsWrittenAfterCostObject`, `testApiKeyIsOmittedWhenNull`, `testApiKeyIsEscaped`,
  `testApiKeyFromBackgroundJobRecord` (scenario "Background job") and `testBackgroundJobRecordStoredWithoutKeyIdLoadsWithNone`
- [x] 2.3 `ApiKeyData.initFromContext`: pass `keyId` down whatever the mode
- [x] 2.4 `AnalyticsLogContext.apiKeyId` from `ProxyContext.getKeyId()`; `BackgroundJobRecord.keyId`; `GfLogStore.append`
  writes `api_key`
- [x] 2.5 `./gradlew checkstyleMain checkstyleTest` and `ApiKeyAnalyticsLogApiTest`, `GfLogStoreTest`,
  `BackgroundJobServiceTest`, `CostObjectAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `KeyBudgetBindingApiTest` and
  `limiter.budget.*` with `--tests`

## 3. Router pick in the serving row

- [x] 3.1 `RouterDecisionApiTest`: `firstPickRowCarriesTheSelection` ("First pick served"),
  `failingFirstCandidateSkipped` ("Fallback served"), `routerDecidesAgainWithTheHistory` ("Served after a new
  verdict"), `backgroundResponsesJobDecidedAndRecorded` ("Decided background job") and
  `passBelowTheServingOneHasNoSelection` ("Pass below the serving one"); `GfLogStoreTest`:
  `testSelectionIsWrittenAndTheRouterRowHasNone`, `testSelectionFromBackgroundJobRecord`
- [x] 3.2 `RouterDecision.Selection`; `AnalyticsLogContext.selection` from the decision, live and from the job record,
  cleared in `routerRow`; `GfLogStore.append` writes it after `decision`
- [x] 3.3 `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `EmbeddedDecisionApiTest`,
  `GfLogStoreTest` with `--tests`

## 4. Docs and checks

- [x] 4.1 `docs/tracing.md`: "API key in analytics", "Router pick in analytics", "Cache writes per TTL in analytics"
- [x] 4.2 `docs/dynamic-settings/models.md` (`ttl` under `pricing`) and `docs/dynamic-settings/keys.md` (`id`)
- [x] 4.3 `./gradlew checkstyleMain checkstyleTest`, the test classes of groups 1-3 with `--tests`, and
  `npx -y @fission-ai/openspec@1.14.3 validate analytics-cache-ttl-key-router-pick --strict`
