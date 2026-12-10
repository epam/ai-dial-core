## What shipped

- A `Model` row whose usage splits cache writes by TTL (Anthropic Messages `usage.cache_creation`, native or in
  `custom_fields.upstream_usage`) carries `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`. Pricing and
  the row take the split from one helper, `CacheWriteSplit`, so it is the split `cacheWrite` was billed by. Models
  without `pricing` report it too; a client's `statistics.usage_per_model` does not carry it.
- Every row of a chain started with an API key that has an id carries `api_key.id`, after `cost_object`, the rows
  below the root and a background job's row included. The per-request key passes the id down whatever
  `spendingLimits.mode` is.
- The row of the deployment that served a decided request carries `selection` (`router`, `attempt`), live and from a
  background job record; the router's row and the rows below the serving one carry none.
- Docs: `docs/tracing.md` "API key in analytics", "Router pick in analytics", "Cache writes per TTL in analytics";
  the `ttl` bullet in `docs/dynamic-settings/models.md`; the `id` bullet in `docs/dynamic-settings/keys.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passed.
- `CacheWriteSplitTest`, `CacheWriteTtlAnalyticsLogApiTest`, `ApiKeyAnalyticsLogApiTest`, `GfLogStoreTest`,
  `RouterDecisionApiTest`, `EmbeddedDecisionApiTest`, `ModelCostCalculatorTest`, `pricing.*`, `limiter.budget.*`,
  `BackgroundJobServiceTest`, `CostObjectAnalyticsLogApiTest`, `ApiKeyBudgetApiTest`, `KeyBudgetBindingApiTest`,
  `MessagesApiTest`, `ErrorRowsApiTest`: passed.
- `validate analytics-cache-ttl-key-router-pick --strict` before the archive and `validate --specs --strict` after
  it: passed.

## Drift from design.md

- A file key that declares no `id` has no id to write, so its rows carry no `api_key`. The requirement, D5 and the
  docs say so; `ApiKeyAnalyticsLogApiTest.testFileKeyWithoutAnId` covers it.
- The Code map names the helper `CacheWriteSplit` (`cut`, `total`, `forCall`), which the design had left unnamed.

## Not done

- A key id that stays the same when a key is deleted and created again under the same name: a separate change.
- Consumers that map row fields to columns still have to map `api_key.id`, `selection` and
  `cache_write_tokens_by_ttl`.
