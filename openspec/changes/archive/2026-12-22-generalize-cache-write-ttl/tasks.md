## 1. Duration ordering and configuration compatibility

- [x] 1.1 Write tests for TTL duration ordering: all units, zero, leading zeros, malformed labels and large values without overflow.
- [x] 1.2 Add regression tests confirming previously accepted string and numeric TTL conditions remain accepted on model writes and retain existing comparison behavior.
- [x] 1.3 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.ConfigEntityWriteApiTest" --tests "com.epam.aidial.core.server.config.ConfigPostProcessorTest" --tests "com.epam.aidial.core.server.pricing.PricingRateEvaluatorTest"`.

## 2. Usage split, pricing and analytics

- [x] 2.1 Write or extend the server integration tests named in the accounting spec, including Responses buffered and streamed, translated and background paths, cost counters, model without pricing and existing Anthropic behavior. Exercise both background completion paths and a streamed translated answer.
- [x] 2.2 Extend `StandardFieldResolverTest`, `CacheWriteSplitTest`, `UsageEvalContextTest` and `ModelCostCalculatorTest` for discovery, no native chat split, authoritative unknown upstream, zero/non-numeric buckets, missing totals, exact raw matching, remainder, deterministic ties, malformed labels and warning, and overflow-safe ordering.
- [x] 2.3 Implement dynamic extraction and duration ordering; retain existing usage selection, total and trim rules. Preserve translated usage in streamed Messages, remove parsed-total gating, serialize the effective cache-write total without changing client statistics, and share the parsed node with pricing in foreground and `BackgroundJobService.processResult`.
- [x] 2.4 Add counting tests for the parse, extraction and I/O claims in design.md Effect per request, covering foreground and background with and without cache writes and pricing.
- [x] 2.5 Update `docs/dynamic-settings/models.md` and `docs/tracing.md` for supported usage shapes, raw labels, ordering, background rows and the risk of mistyped conditions.
- [x] 2.6 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.CacheWriteTtlAnalyticsLogApiTest" --tests "com.epam.aidial.core.server.CacheWriteTtlClientCompletionApiTest" --tests "com.epam.aidial.core.server.pricing.CacheTtlDurationTest" --tests "com.epam.aidial.core.server.pricing.StandardFieldResolverTest" --tests "com.epam.aidial.core.server.pricing.CacheWriteSplitTest" --tests "com.epam.aidial.core.server.pricing.UsageEvalContextTest" --tests "com.epam.aidial.core.server.util.ModelCostCalculatorTest" --tests "com.epam.aidial.core.server.service.BackgroundJobServiceTest"`.
- [x] 2.7 Run `npx -y @fission-ai/openspec@1.14.3 validate generalize-cache-write-ttl --strict`.
