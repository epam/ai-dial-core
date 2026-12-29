## Context

A model pass reads token usage from a buffered answer or an accumulated stream, and a translated answer can name the upstream interface and usage. Pricing resolves the cache-write total and cuts reported TTL buckets against it, then evaluates the rate for each bucket. The same cut supplies the model analytics row, even when the model has no pricing. Today only two Anthropic buckets are recognized. A background Responses job prices its terminal answer but does not attach the split to its terminal row.

## Decisions

### D1. Discover buckets by usage shape and preserve their labels

Read matching fields from `usage.cache_creation` for Anthropic and `usage.input_tokens_details.cache_write_tokens_details` for Responses, for the active upstream interface selected by `UsageEvalContext`. Truncate numeric counts to whole tokens and saturate positive values above `Long.MAX_VALUE` before trimming, so a large positive bucket cannot wrap; ignore nonpositive counts, unrelated fields and absent or non-object containers. Do not infer a split from native Chat Completions. A translated answer's `custom_fields.upstream_usage` remains authoritative, even if its interface or split is missing. For streamed Messages retain only `upstream_usage` from `message_start.message` and subsequent message events in the accumulated pricing node: merge objects recursively, replace other values, and retain absent fields. Keep the raw extracted label for matching and analytics.

**Rejected: hardcode known labels** - another provider lifetime would again be silently ignored.

**Rejected: normalize equivalent durations** - this changes analytics keys and condition matching; the issue asks to keep the provider's spelling.

### D2. Use one duration grammar and a deterministic ordering

For ordering provider labels, the parser accepts ASCII digits followed by one lowercase `s`, `m`, `h` or `d`; zero and leading zeroes are allowed. Convert to seconds by multiplying decimal digits in linear time and compare by digit count and value, so long labels do not overflow or trigger quadratic integer parsing on an event loop. Sort valid durations descending, then raw labels in ascending lexical order for equal durations. Unparseable labels follow valid ones in ascending lexical order, are retained and generate a warning with the reported label. This ordering determines which tokens survive when buckets exceed the total. Evaluate `ttl` conditions against the raw label using the existing comparison rules, not the parsed duration.

**Rejected: discard malformed provider labels** - that would silently lose a reported bucket and its tokens.

**Rejected: preserve provider object order for ties** - object member order is not a reliable billing priority.

### D3. Leave TTL condition validation unchanged

The duration parser is only for ordering upstream buckets. No new validation is applied to pricing conditions on configuration writes, startup or reload; existing string and numeric values retain their current acceptance and comparison behavior. This avoids invalidating existing configurations without a migration mechanism.

**Rejected: reject malformed TTL conditions** - an existing model with such a condition could break startup or reload, and there is no migration to repair it.

### D4. Report the same effective cache-write total and split as pricing

On foreground and both background completion paths with nonempty parsed usage, obtain the usage node even when the parsed cache-write total is zero or missing: translated upstream usage can still report writes and pricing already uses that upstream total. A background job whose native usage is absent or empty keeps the existing no-charge behavior; Core does not infer prompt totals or a split from upstream usage alone. Reuse a stream's accumulated node or parse the buffered answer once; pass it to both split and pricing. Retain the tree already parsed by `ResponsesApiClient.parseTerminalBody` on the terminal result, so the background path does not parse it again. Derive the effective cache-write total using `CacheWriteSplit.total` and attach it and the split for analytics without changing `TokenUsage`'s existing prompt totals or client statistics. The row writer uses that effective total even without a split, including when the parsed prompt details are absent. This keeps the existing usage selection, trimming and unresolved remainder rules.

**Rejected: derive the row from rates** - the split must also be present when pricing is absent.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Responses and new Anthropic TTL fields | No split / ignored | Extract all matching fields, price and log each bucket | Cache-write TTL discovery |
| Overflowing buckets | Fixed Anthropic order | Duration order, with deterministic ties and malformed labels | Cache-write TTL ordering and pricing |
| Positive bucket count above the signed-long range | Can wrap to a negative or smaller count | Saturates before trimming to the effective total | Cache-write bucket counts |
| Background Responses row | No split | Same split used by pricing | Background Responses cache-write accounting |
| Translated writes with parsed total missing or different | Pricing uses upstream counter; row can omit the split or show a different total | Row reports the effective total and split used for pricing | Cache-write total in analytics |

## Effect per request

| | Today | After | Measurement |
|---|---|---|---|
| Foreground model with native cache writes | Existing body parse or live usage; bucket scan for split and pricing | Same parse; scan and sort reported buckets for each consumer | Instrument parser and bucket extraction in targeted tests |
| Foreground buffered model without native cache writes | Pricing parses the body only when token pricing is active | One parse for the split, reused by pricing, including models without pricing | Counting test of body parsing |
| Background model terminal body | Terminal parser parses once; pricing parses again when token pricing is active | One terminal parse shared with split and pricing, including models without pricing | Instrument terminal-body parsing in background tests |
| Streamed model | Accumulated usage node | Reuse the same node, no new body parse | Counting test for streamed calls |
| Streamed Messages with translated usage | No accumulated upstream usage | Copy and merge its fields when an event reports them; no full-body copy or pricing-node allocation for unrelated events | `CollectMessagesTokenUsageFnTest` |
| Core passes and Redis / blob round trips | Existing | Unchanged | Counting test around the rate limiter / terminal completion |

## Risks / Trade-offs

- A well-formed condition can still name a TTL that a provider never emits; `60m` and `1h` remain distinct labels.
- A malformed upstream label is retained and warned about; it can still match a condition with the same raw value. Unknown and equal durations have deterministic, not provider-defined, priority when totals conflict.
- Warning labels come from upstream usage without truncation, so an unusually long label can produce a long warning. The default JSON console logger escapes control characters.
- Mistyped or numeric TTL conditions remain accepted and can select an unintended rate. Past charges and analytics are not recalculated.
- A translated answer can report a different parsed cache-write total from its authoritative upstream total. The row's cache-write total now follows pricing; client statistics and token accounting keep their existing selection.
- The existing calculator subtracts active cache counters from the parsed prompt total. If those reports disagree, the base prompt count can be negative; this change leaves that accounting rule unchanged.
- The row's `cached_tokens` still comes from parsed usage, while pricing may use a different upstream cache-read counter. This change aligns cache-write totals and splits only.
- A background job with empty or missing native usage is not charged and does not report a TTL split, even if its upstream usage contains one. This preserves the existing accounting gate.

## Migration Plan

None. No configuration is migrated or rejected by a new TTL rule, and no stored rows are rewritten.

## Code map

- `pricing/StandardFieldResolver.java:cacheWriteBuckets`, `anthropicCacheWriteBuckets` - extract the two interface-specific shapes and order all discovered buckets.
- `pricing/CacheTtlDuration.java:parse`, `multiplyTtlDigitsToSeconds`, `compareTo` - parse and compare unbounded TTL durations without changing raw labels.
- `pricing/UsageEvalContext.java:build`, `cacheWriteBuckets`, `forBucket` - preserve translated-usage priority and raw-label matching.
- `pricing/CacheWriteSplit.java:cut`, `total`, `setForCall` and `util/ModelCostCalculator.java:addCacheWriteCost` - reuse total selection, trimming and per-bucket evaluation; remove the parsed-total gate from split discovery.
- `controller/BaseDeploymentPostController.java:collectTokenUsage`, `function/CollectMessagesTokenUsageFn.java:apply`, `CollectChatCompletionUsageFn.java:apply`, `ExtractTerminalResponseFn.java:apply` - foreground and stream usage inputs.
- `service/BackgroundJobService.java:processResult`, `tryComplete`, `poll` and `service/ResponsesApiClient.java:parseTerminalBody` - attach the split and share the parsed terminal node; both polling and client-triggered completion reach `processResult`.
- `limiter/RateLimiter.java:increase`, `log/AnalyticsLogContext.java:from`, `log/GfLogStore.java:append` - cost, terminal-row usage and serialized effective cache-write total and split, including when parsed prompt details are absent.
- `pricing/PricingRateEvaluator.java:evaluate` - preserve condition evaluation, including numeric and non-duration values; the duration parser belongs in server-side bucket ordering only.
