# Review

## What shipped
`POST /openai/v1/decisions` is served as the pass-through `openaiDecisions` interface: a model, application, router or alias declares it like `openaiResponses`; the upstream URL is the entry's `endpoint` or `baseUrl` + `/v1/decisions`; limits, budgets and cost are charged from the answer's `usage` (a missing counter counts as 0, also in a decision tree); `autoCachingSupported` caches by the items of `input` apart from Responses; every call writes a prompt-log row. A deployment closed to per-request keys refuses the route. Not shipped, by decision: interceptors, pricing by cache-write TTL, DIAL attachments and auto-sharing, streaming (the API has none). Docs: `models.md` (new "Decisions API" section and tables), `applications.md`, `routers.md`, `tracing.md`, the sample config.

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean.
- `DecisionsApiTest` (40), `DecisionsApiRequestTest`, `StandardFieldResolverTest`, `UpstreamInterfaceUtilTest`, `ConfigPostProcessorTest`, `UpstreamCacheServiceTest` (Redis calls per lookup: 1, 1 and 2 batches for 1, 64 and 65 items; none without the feature), `GenAiTraceAttributesTest`, `AliasPassesTest`, `InterfaceFeaturesApiTest`: pass.
- A wider run of 1,345 tests (aliases, deployments, routers, Responses, Messages, config): two unrelated tests failed once in the batch (`BudgetResolutionApiTest`, `AdminApplyApiTest`) and passed alone.
- E2E, Core in Docker with Redis and an Azure `gpt-6-luna` upstream, 21 tests per connector through the OpenAI adapter and the model provider: 19 pass and 2 expected-negative on each; prices equal usage x pricing in the row and the cost limit, rows are written for 200 and 400 answers, limits answer 429, pins are stored.
- `openspec validate --all --strict`: pass.

## Drift from design.md
D4's reason for leaving attachments out changed from "nobody sends DIAL files to this API" to "the adapter does not resolve DIAL URLs for Decisions either". The "Legacy fields serve nothing" scenario of deployment-origin named an upstream config Core rejects (`interfaces.openaiResponses` with no base url); it now names only `endpoint` and `responsesEndpoint`.

## Not done
The adapter README's Decisions example (upstream with only a `baseUrl`) does not work with Core and needs an `interfaces.openaiDecisions` entry and `/openai` in the base url; that is a change in the adapter repository. The smoke test used plain HTTP, not the OpenAI SDK.
