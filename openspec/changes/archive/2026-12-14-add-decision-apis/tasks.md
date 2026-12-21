# Tasks

Each spec scenario names its test below.

## 1. Interface definitions

- [x] 1.1 `KnownInterface` (sealed: `InterfaceType`, `InterfaceDefinition`), `InterfaceDefinition` (an enum) with its `Definition`, `Operation` and `UsagePaths` (model pointer and
  usage paths required) and the constants for `openaiDecisions`, `geminiDecisions` and `typesafeSystemOne` (D1-D3). Verify
  with `InterfaceDefinitionTest`: unique keys, operation paths and override keys; lookup by key and by path; required model and
  usage; counters read by pointer, a missing counter 0 and a missing total the sum.
- [x] 1.2 The services resolving something per interface take `KnownInterface`; the switches get a case for
  `InterfaceDefinition`; listings, aliases and consent iterate `KnownInterface.values()`. Verify with `UpstreamInterfaceUtilTest`,
  `AliasPassesTest`, `GenAiTraceAttributesTest`.
- [x] 1.3 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :config:test --tests "*InterfaceDefinitionTest"`.

## 2. Request object and usage

- [x] 2.1 `InterfaceDefinitionRequest` (D5, D6, D8): model by pointer, never streaming, no attachments, defaults, prefix keys seeded
  with the interface key. Verify with `InterfaceDefinitionRequestTest`, and "Two decision APIs, same input" of
  upstream-cache-affinity with `theHashDiffersBetweenDefinitionsForTheSameInput`.
- [x] 2.2 Usage by pointer in `TokenUsageParser` and `StandardFieldResolver` (D7). Verify with `TokenUsageParserTest` and
  `StandardFieldResolverTest`; the batches per 64 `input` items with `UpstreamCacheServiceTest`.
- [x] 2.3 Run checkstyle and the test classes of 2.1 and 2.2 with `--tests`.

## 3. Route, controller, validation

- [x] 3.1 `InterfaceDefinitionController` (D1, D4, D8) and `ControllerSelector.api`; `VertxHostDelegate.takesBodyTree`;
  `ConfigPostProcessor` validates the definitions' override keys; the OpenAPI generator expands the controller's
  operation per interface operation and `docs/open_api_core.yaml` is regenerated.
- [x] 3.2 `DecisionsApiTest` covers `openaiDecisions`. decision-apis: "Forwarded under a base url" `forwardedUnderBaseUrl`,
  "Override name" `overrideName`, "Override path" `overridePath`, "Origin error relayed" and "Error answer charges nothing"
  `originErrorIsRelayedAndChargesNothing`, "Wrong content type" `wrongContentType`, "Body not JSON" `bodyNotJson`,
  "No model" `noModel`, "Only Responses declared" `onlyResponsesDeclared`, "Legacy fields do not serve a decision API"
  `legacyFieldsDoNotServeDecisions`, "Upstream without id" `upstreamWithoutId`, "Application"
  `applicationServesDecisions`, "Router in proxy mode" `routerInProxyModeServesDecisions`, "Router in decision mode"
  `routerInDecisionModeServesTheCandidate`, "Alias" `aliasServesDecisionsThroughItsTarget`, "Listed for every kind"
  `listingAdvertisesDecisionsForEveryKind`, "Interceptor skipped" `interceptorIsSkipped`, "Request limit reached"
  `requestLimitReached`, "Token limit reached" `tokenLimitReached`, "Cost with cached tokens" `costWithCachedTokens`,
  "Decision tree on cached tokens" `decisionTreeOnCachedTokens`, "One pricing for every interface"
  `oneModelPricingForEveryInterface`, "Missing counters count as zero" `missingCountersCountAsZeroAndMissingTotalAsTheirSum`,
  "Header sent with the last item" `breakpointHeaderSentWithTheLastItem`, "Feature off" `noBreakpointHeaderWithoutTheFeature`,
  "Pin stored and used" `pinStoredAndUsedForOtherQuestions`, "Header ignored without the feature"
  `headerIgnoredWithoutTheFeature`, "Row with bodies" and "Origin error" `rowCarriesTheBodies`,
  `originErrorIsRelayedAndChargesNothing`, "Secured caller" `securedCallerRowIsWrittenWithoutBodies`, "Stream flag"
  `streamFlagIsForwardedAndTheOriginsRefusalRelayed`, "Image URL" `urlsInTheBodyAreForwardedUnchanged`, "Unversioned path"
  `unversionedPathIsNotRouted`. deployment-interfaces-config: "Decision API entry advertised"
  `interfaceConfigsListTheDecisionsEntry`, "Endpoints do not serve a decision API" `legacyFieldsDoNotServeDecisions`,
  "Decision API defaults come from the entry only" `defaultsComeFromTheEntryOnly`. app-to-model-accounting: "Decisions
  call refused" `deploymentClosedToPerRequestKeysIsRefused`. deployment-origin: "Base url completes the entry"
  `upstreamEndpointAndCredentials`, "Entry endpoint wins" `upstreamEntryEndpointWins`, "Legacy fields serve nothing"
  `upstreamLegacyFieldsServeNothing`, "Entry key overrides, extra data inherited" `upstreamEndpointAndCredentials`,
  "Upstream key inherited" `upstreamKeyIsInherited`. upstream-cache-affinity: "Other questions, same prefix"
  `pinStoredAndUsedForOtherQuestions`, "Longer input shares a prefix" `longerInputSharesPrefix`, "String input is one item"
  `stringInputIsOneItem`, "Different first item" `differentFirstItemHasNoPin`, "Responses pin does not route Decisions"
  `responsesPinDoesNotRouteDecisions`, "Decisions pin does not route Responses" `decisionsPinDoesNotRouteResponses`.
  request-routing: "Decision API call" `forwardedUnderBaseUrl` and `InterfaceDefinitionsApiTest.servedFromTheDefinition`.
- [x] 3.3 `InterfaceDefinitionsApiTest` covers `geminiDecisions` and `typesafeSystemOne`. decision-apis: "Gemini Decisions forwarded",
  "TypeSafe System One forwarded", "Gemini cost with cached tokens" and "System One answer without a total"
  `servedFromTheDefinition`, "Gemini Decisions not served" `deploymentNotServingTheApi`, "Listed for every decision API"
  `listed`, "Gemini header sent with the last item" `geminiPrefixEndsAtTheLastItemOfInput`, "System One never cached"
  `systemOneHasNoPrefix`. deployment-origin: "Gemini upstream" and "TypeSafe System One on Microsoft Foundry"
  `servedFromTheDefinition`. deployment-interfaces-config: "Decision API override path" `overridePathOfTheOperation`.
- [x] 3.4 `ConfigPostProcessorTest`: "Id on a decision API override" `testSemanticAbortThrowsOnIdInDecisionsOverridePath`,
  "Decision API key under the wrong interface" `testSemanticRejectsDecisionsKeyUnderAnotherInterface`.
- [x] 3.5 Run checkstyle and the test classes of 3.2 to 3.4 with `--tests`.

## 4. Operator docs

- [x] 4.1 `docs/dynamic-settings/models.md`: the decision APIs section with its table, the interface keys, the
  override-path, upstream-path and defaults tables, examples with Azure OpenAI and Databricks upstreams;
  `applications.md`, `routers.md` and `docs/tracing.md` where the interface types are listed; a model serving
  `openaiDecisions` in `sample/aidial.config.json`.

## 5. Integration checks

- [x] 5.1 Run `npx -y @fission-ai/openspec@1.14.3 validate add-decision-apis --strict` and `validate --all --strict`.
- [x] 5.2 Run the test suites of `config`, `server` and `openapi-generator`.
