# Review

## What shipped
Three pass-through decision APIs, each an `InterfaceDefinition` in `InterfaceDefinitions.values()` served by `InterfaceDefinitionController`:
`openaiDecisions` (`POST /openai/v1/decisions`), `geminiDecisions` (`POST /gemini/v1beta/decisions`) and
`typesafeSystemOne` (`POST /typesafe/v1/systemone`). A model, application, router or alias declares one like
`openaiResponses`; the upstream URL is the entry's `endpoint` or `baseUrl` plus the API's path, so Azure OpenAI, Microsoft
Foundry and Databricks are reached with a `baseUrl` ending in their prefix. Limits, budgets and cost are charged from the
answer's usage counters, read by JSON pointer (a missing counter is 0, a missing total the sum of prompt and
completion); `autoCachingSupported` caches by the items of `input` for the two Decisions APIs, apart from every other
API; every call writes a prompt-log row; a deployment closed to per-request keys refuses the routes. Not shipped, by
decision: interceptors, streaming, DIAL attachments, pricing by cache-write TTL, definitions in config.

## Verification
- `./gradlew checkstyleMain checkstyleTest`: clean.
- `InterfaceDefinitionTest`, `DecisionsApiTest` (43), `InterfaceDefinitionsApiTest`, `InterfaceDefinitionRequestTest`, `TokenUsageParserTest`,
  `StandardFieldResolverTest`, `UpstreamInterfaceUtilTest`, `UpstreamCacheServiceTest`, `ConfigPostProcessorTest`,
  `GenAiTraceAttributesTest`, `AliasPassesTest`, `InterfaceFeaturesApiTest`, `ConfigEntityCodecTest` and the
  `openapi-generator` tests: pass.
- The suites of `config`, `server` and `openapi-generator` (6201 tests): four failures in unrelated classes
  (`AdminValidateApiTest`, `UserBudgetsApiTest` twice: connection reset; `AdminSystemExportServiceTest`: embedded Redis
  did not start), all passing when run again.
- `openspec validate --all --strict`: pass.

## Not done
No end-to-end run through an adapter for `geminiDecisions` and `typesafeSystemOne`: no adapter serves their routes yet.
The adapter has to tell Foundry from TypeSafe by the upstream endpoint to authenticate.
