## What shipped

- Discover cache-write TTL buckets from Anthropic Messages and OpenAI Responses, including translated and streamed usage.
- Price each bucket by its raw TTL and record the effective total and split in model analytics, including completed background Responses jobs.
- Document the supported usage shapes, ordering and analytics fields in `docs/dynamic-settings/models.md` and `docs/tracing.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passed.
- Server API tests passed: `CacheWriteTtlAnalyticsLogApiTest`, `CacheWriteTtlClientCompletionApiTest`, `ConfigEntityWriteApiTest`.
- Server controller, streaming and logging tests passed: `DeploymentPostControllerTest`, `CollectMessagesTokenUsageFnTest`, `GfLogStoreTest`.
- Server pricing and job tests passed: `CacheTtlDurationTest`, `CacheWriteSplitTest`, `PricingRateEvaluatorTest`, `StandardFieldResolverTest`, `UsageEvalContextTest`, `BackgroundJobServiceTest`, `ModelCostCalculatorTest`.
- `npx -y @fission-ai/openspec@1.14.3 validate generalize-cache-write-ttl --strict`: passed.
- `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`: passed.

## Drift from design.md

None.

## Not done

- TTL condition format validation remains out of scope; previously accepted conditions remain accepted.
- Background jobs with empty or missing parsed usage retain their existing no-charge behavior and do not derive a split from upstream usage alone.
- Malformed upstream TTL labels are logged as reported, without truncation, as requested.
