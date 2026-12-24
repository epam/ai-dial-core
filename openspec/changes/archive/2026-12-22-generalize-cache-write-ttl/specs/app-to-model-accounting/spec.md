## MODIFIED Requirements

### Requirement: Cache writes per TTL in the analytics row
When the usage of a `Model` pass that answered 200 splits its cache writes by TTL, its analytics row SHALL carry `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`, an object of raw TTL label to tokens, after `cache_write_tokens`. It SHALL be the split pricing applies to `cacheWrite`: longest TTL first, each bucket cut to the remaining cache-write total, with empty buckets omitted. The row SHALL omit the split when no bucket survives.

#### Scenario: Two TTLs
- **WHEN** a Messages call to model `m` answers 200 with `usage` `{"input_tokens": 10, "output_tokens": 5,
  "cache_creation_input_tokens": 500, "cache_creation": {"ephemeral_5m_input_tokens": 200,
  "ephemeral_1h_input_tokens": 300}}`
- **THEN** the row has `token_usage.prompt_tokens_details` `{"cached_tokens": 0, "cache_write_tokens": 500,
  "cache_write_tokens_by_ttl": {"1h": 300, "5m": 200}}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTwoTtlsOnModelWithoutPricing`

#### Scenario: Streamed call
- **WHEN** a streamed Messages call to model `m` reports `cache_creation_input_tokens: 200` and
  `cache_creation: {"ephemeral_5m_input_tokens": 200}` in `message_start`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"5m": 200}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedCall`

#### Scenario: Buckets above the total
- **WHEN** a Messages call reports `cache_creation_input_tokens: 400` and `cache_creation` with
  `ephemeral_1h_input_tokens: 300` and `ephemeral_5m_input_tokens: 300`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 300, "5m": 100}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBucketsAboveTotal`

#### Scenario: Model without pricing
- **WHEN** model `m` has no `pricing` and a Messages call to it reports `cache_creation_input_tokens: 500` and
  `cache_creation` with `ephemeral_1h_input_tokens: 300` and `ephemeral_5m_input_tokens: 200`
- **THEN** the row has `cache_write_tokens_by_ttl` `{"1h": 300, "5m": 200}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTwoTtlsOnModelWithoutPricing`

#### Scenario: No split reported
- **WHEN** a chat completion to model `m` answers 200 with `usage.prompt_tokens_details` `{"cached_tokens": 0,
  "cache_write_tokens": 100}` and no `custom_fields.upstream_usage`
- **THEN** the row has `cache_write_tokens: 100` and no `cache_write_tokens_by_ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testChatWithoutSplit`

## ADDED Requirements

### Requirement: Cache-write TTL discovery
Core SHALL discover `ephemeral_<ttl>_input_tokens` in Anthropic Messages `usage.cache_creation` and `ttl_<ttl>_tokens` in OpenAI Responses `usage.input_tokens_details.cache_write_tokens_details`. Native Chat Completions SHALL have no TTL split. If `custom_fields.upstream_usage` is present, its interface and usage SHALL be authoritative; Core SHALL NOT fall back to native buckets.

#### Scenario: Responses prices two lifetimes
- **WHEN** a Responses model has prompt rate `1`, cache-write rate `2.5` for `ttl == "12h"` and `1.25` otherwise,
  and answers 200 with `input_tokens: 7000`, `input_tokens_details.cache_write_tokens: 7000` and
  `cache_write_tokens_details: {"ttl_30m_tokens": 3000, "ttl_12h_tokens": 4000}`
- **THEN** its analytics row has split `{"12h": 4000, "30m": 3000}` and cost `13750`, and the same cost is charged
  to the applicable spending counters
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testResponsesTwoTtlsPriceAndAnalytics`

#### Scenario: Streamed Responses split
- **WHEN** a streamed Responses call's `response.completed` reports the same usage as Responses prices two lifetimes
- **THEN** the model row has the same split and cost as that scenario, and spending counters are charged `13750`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedResponsesTwoTtls`

#### Scenario: New Anthropic lifetime
- **WHEN** a Messages call reports `cache_creation_input_tokens: 300` and `cache_creation` with
  `ephemeral_24h_input_tokens: 200` and `ephemeral_5m_input_tokens: 100`
- **THEN** the row has split `{"24h": 200, "5m": 100}` and each bucket is charged at the rate its own raw TTL selects
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testNewAnthropicTtl`

#### Scenario: Translated usage is authoritative
- **WHEN** a chat completion to a model answers with native `cache_write_tokens: 300` and
  `custom_fields.upstream_usage` naming `openaiResponses`, whose `usage.input_tokens_details` has
  `cache_write_tokens: 300` and `cache_write_tokens_details: {"ttl_12h_tokens": 200, "ttl_30m_tokens": 100}`
- **THEN** the row has split `{"12h": 200, "30m": 100}` and pricing uses that same split
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedResponsesUsage`

#### Scenario: Streamed Messages translated upstream
- **WHEN** a streamed Messages call carries `custom_fields.upstream_usage` on `message_start.message`, naming
  `openaiResponses` and reporting `cache_write_tokens: 300` with `ttl_12h_tokens: 300`
- **THEN** the row and pricing use the `12h` bucket of `300`, even if native Messages usage has no cache-write split
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testStreamedMessagesTranslatedResponses`

### Requirement: Cache-write bucket counts
Core SHALL truncate numeric bucket counts toward zero, cap them at the signed 64-bit maximum and ignore nonpositive results, nonnumeric counts, unrelated fields and non-object split containers.

#### Scenario: Oversized bucket is trimmed to the total
- **WHEN** a Responses call has a cache-write total of `100` and `ttl_12h_tokens` is
  `9223372036854775808` or `18446744073709551617`
- **THEN** the row has split `{"12h": 100}` and all 100 writes are charged at the `12h` rate
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testOversizedBucketIsTrimmedBeforePricing`

#### Scenario: Uncovered writes and ignored fields
- **WHEN** a Responses call reports cache-write total `500`, a `ttl_30m_tokens` bucket of `200`, a zero bucket,
  a nonnumeric bucket and an unrelated field
- **THEN** the row has split `{"30m": 200}` and the other `300` writes are priced with unresolved `ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testUncoveredWritesAndIgnoredFields`

### Requirement: Cache-write TTL ordering and pricing
Buckets with ASCII digits followed by lowercase `s`, `m`, `h` or `d` SHALL be ordered by duration descending, then by raw label ascending for equal durations. Other labels SHALL follow in raw-label order. Core SHALL use raw labels for rate selection and analytics, without normalization. Writes not covered by the buckets SHALL be priced with unresolved `ttl`.

#### Scenario: Duration ordering determines trimming
- **WHEN** a Responses call has a cache-write total of `250` and buckets `ttl_30m_tokens: 100`,
  `ttl_12h_tokens: 100`, `ttl_2d_tokens: 100`, and `ttl_bad_tokens: 100`
- **THEN** the row has split `{"2d": 100, "12h": 100, "30m": 50}` and pricing uses those same counts
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testDurationOrderAndTrimming`

#### Scenario: Raw equal and malformed labels
- **WHEN** a Responses call has a cache-write total of `400` and buckets `ttl_1h_tokens: 100`,
  `ttl_60m_tokens: 100`, `ttl_bad_tokens: 100` and `ttl_z_tokens: 100`, and its pricing tests `ttl == "1h"`
- **THEN** the row orders its split `{"1h": 100, "60m": 100, "bad": 100, "z": 100}` and only `1h` selects
  the matching branch
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testRawLabelsAndMalformedDurations`

### Requirement: Cache-write total in analytics
The cache-write total used for pricing SHALL be the active usage's numeric counter, or the parsed answer's `cache_write_tokens` otherwise. If parsed prompt-token details exist or the total is positive, the analytics row SHALL carry that total even when parsed usage differs. If parsed details are absent and the total is positive, the row SHALL include them with `cached_tokens: 0`. This SHALL NOT change client statistics or prompt/completion total selection.

#### Scenario: Translated usage without a split
- **WHEN** a Responses answer has a native TTL split and `custom_fields.upstream_usage` naming an interface whose
  usage has no split
- **THEN** the row has no TTL split and all cache writes are priced with unresolved `ttl`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedUsageWithoutSplit`

#### Scenario: Translated writes absent from parsed usage
- **WHEN** a chat completion answers with `custom_fields.upstream_usage` naming `openaiResponses`, with upstream
  `cache_write_tokens: 300` and `ttl_12h_tokens: 300`, followed by top-level usage with no prompt-token details
- **THEN** pricing uses the 300-token `12h` bucket, and the row has `cached_tokens: 0`, `cache_write_tokens: 300` and
  `cache_write_tokens_by_ttl: {"12h": 300}`
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testTranslatedWritesMissingFromNativeUsage`

### Requirement: Background Responses cache-write accounting
For a background Responses `Model` job with nonempty parsed usage, Core SHALL report cache writes as for a foreground call and, when configured, apply pricing, whether completion is detected by polling or a client operation. If parsed usage is absent or empty, Core SHALL neither charge the job nor derive a TTL split solely from upstream usage.

#### Scenario: Background Responses terminal row
- **WHEN** a background Responses model job completes by polling or client operation and its terminal body reports
  the usage in Responses prices two lifetimes
- **THEN** its terminal model row has split `{"12h": 4000, "30m": 3000}` and cost `13750`, and the same cost is
  charged to the applicable spending counters
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundResponsesTwoTtls` (polling),
  `CacheWriteTtlClientCompletionApiTest.testClientCompletion` (client operation)

#### Scenario: Background model without pricing
- **WHEN** a background Responses model without pricing completes with a cache-write total of `300` and a
  `ttl_30m_tokens` bucket of `300`
- **THEN** its terminal row has split `{"30m": 300}` and no cost
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundWithoutPricing`

#### Scenario: Background model without parsed usage
- **WHEN** a background Responses model job completes with absent or empty native usage and an upstream usage that
  reports a cache-write split
- **THEN** its terminal row has no TTL split or cost, and Core does not charge the job
- **Test:** `CacheWriteTtlAnalyticsLogApiTest.testBackgroundWithoutParsedUsage`
