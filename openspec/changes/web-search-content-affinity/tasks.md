# Tasks

## 1. Config field and test models

- [x] 1.1 Compare `design.md` with the code on `development`; on a drift, correct the decision or the Code map entry in
      place
- [x] 1.2 D6: `Model.webSearchAffinity` (boolean, default `false`, alias `web_search_affinity`)
- [x] 1.2a Tests first: `ConfigPostProcessorTest` - a model with `webSearchAffinity` and an upstream without `id` is
      rejected, one without the field is accepted (`testWebSearchAffinityRequiresUpstreamIds`); a Configuration API
      PUT of such a model gets `422`, and a PUT of a model with the field round-trips through GET
- [x] 1.2b D6: the rule in `ConfigPostProcessor.validateModelInvariants`
- [x] 1.3 Test models in `server/src/test/resources/aidial.config.json`: `m` with `webSearchAffinity: true`,
      `maxRetryAttempts: 2` and upstreams `up-a` and `up-b` with distinct keys that serve Messages and chat
      completions; `n` with one upstream `up-c` and no field
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*UpstreamRouteProviderTest"`

## 2. Stamp, restore and drop

- [x] 2.1 Tests first, in `EncryptedContentAffinityUtilTest`: a result and a citation stamped and restored
      (`webSearchValuesRoundTrip`), no `h` without configured upstreams (`webSearchStampWithoutUpstreamId`), the stamp does not
      show the upstream id (`webSearchStampHidesUpstreamId`), the walk
      finds blocks at any depth of a state (`webSearchBlocksFoundInState`), removal of a result with its
      `server_tool_use` in another message (`webSearchResultDroppedWithItsToolUse`), a citation removed and an empty
      `citations` list removed (`webSearchCitationDropped`), the header's upstream wins
      (`webSearchHeaderUpstreamWins`), the last available stamped upstream wins (`webSearchLastAvailableUpstreamWins`),
      unstamped content untouched (`webSearchUnstampedContentKept`), and the reasoning tests unchanged
- [x] 2.2 D1: the web search stamps reuse the stamp encode and decode steps of the reasoning stamps (`encodeContentStamp`,
      `readContentStamp`) for any field name, with a payload with `h` or with neither field accepted;
      a generic `hmac(purpose, value)` in `EncryptionService`, and the `h` made from it in `EncryptedContentAffinityUtil`
- [x] 2.3 D2, D4: the stamp walk over a JSON tree and the resolve walk over block arrays, with the preferred upstream
      and the availability check as inputs; one warning per request
- [x] 2.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*EncryptedContentAffinityUtilTest"`

## 3. Upstream availability

- [x] 3.1 Tests first. `TieredBalancerTest`: an upstream cooling down and an upstream with weight 0 are not available
      (`testUpstreamAvailability`). `UpstreamRouteProviderTest`: a failure of a narrowed route makes the upstream not
      available (`testNarrowedRouteFailureMakesUpstreamUnavailable`)
- [x] 3.2 D5: a synchronized availability check in `TieredBalancer` and the method in `UpstreamRouteProvider` that reads
      the model's balancer and the narrowed balancer of the upstream
- [x] 3.3 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*TieredBalancerTest"
      --tests "*UpstreamRouteProviderTest"`

## 4. Messages path

- [x] 4.1 Tests first, in `MessagesApiTest`: "Streamed search result stamped" (`testWebSearchStreamStamped`), "JSON
      answer stamped" (`testWebSearchJsonStamped`), "Field not set" (`testWebSearchNotStampedWithoutField`), "Second
      Messages turn goes back to its upstream" (`testWebSearchSecondTurnPinned`), "Token count restored"
      (`testWebSearchCountTokensRestored`), "X-UPSTREAM-ID wins" (`testWebSearchHeaderWins`), "Stamped upstream cooling
      down" (`testWebSearchMovesFromCoolingUpstream`), "Content from another deployment"
      (`testWebSearchFromAnotherDeploymentDropped`), "Content from two upstreams" (`testWebSearchLastUpstreamWins`),
      "Unstamped content" (`testWebSearchUnstampedForwarded`), "503 then the next request moves"
      (`testWebSearchPinnedFailureThenMove`), "Stamp wins over the cache entry" (`testWebSearchStampWinsOverCacheEntry`).
      "Upstream no longer configured" and "Field turned off later" are covered by
      the resolve walk tests of `EncryptedContentAffinityUtilTest` (which reads no field), and "Stamped upstream drained" by
      `testUpstreamAvailability`
- [x] 4.2 D3, D7: `ResolveEncryptedContentAffinityFn` for `MessagesApiRequest` in both Messages chains, before
      `BuildUpstreamCacheFn`; `MessagesBaseController.prepareUpstreamRoute` uses the resolved upstream after the header
- [x] 4.3 D7: `StampWebSearchContentFn` in the `MessagesSseListener` functions; the stamp in
      `MessagesController.handleNonStreamingResponse` behind the byte check
- [x] 4.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*MessagesApiTest"`

## 5. Chat completions path

- [x] 5.1 Tests first, in `ChatCompletionApiTest`: "Chat answer of the Anthropic adapter" (`testWebSearchStateStamped`),
      the same for a JSON answer (`testWebSearchStateStampedInJson`), "Second chat turn goes back to its upstream"
      (`testWebSearchStateSecondTurnPinned`), "Removal inside the chat completion state"
      (`testWebSearchStateBlocksDropped`)
- [x] 5.2 D2, D3: `ResolveEncryptedContentAffinityFn` for `ChatCompletionRequest` in
      `BaseChatCompletionController.buildEnhancementFunctions`, returning `true` on a change;
      `processChatCompletionsRequestBody` uses the resolved upstream after the header
- [x] 5.3 D7: `StampWebSearchContentFn` in the `ChatCompletionSseListener` functions; the stamp in
      `handleNonStreamingChatCompletionResponse` behind the byte check, before the body is stored and sent
- [x] 5.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*ChatCompletionApiTest"
      --tests "*ResponsesApiTest"`

## 6. Provider check and docs

- [ ] 6.1 Before release, on a test deployment with two Vertex AI upstreams in two projects and one Bedrock deployment:
      a conversation whose search result pair and citations were removed gets `200` on the other project and on
      Bedrock; record whether a citation alone, with its result removed, is rejected. On a surprise, correct D4 and the
      spec in place (deferred: needs provider access)
- [x] 6.2 `docs/dynamic-settings/models.md`: `webSearchAffinity` - what it stamps, that restoring runs for every model,
      the precedence of the pins, setting it on every deployment a router can pick for one conversation, and the
      rollout and rollback rules of the Migration Plan
- [x] 6.3 `docs/open_api_core.yaml` regenerated with `webSearchAffinity` in the `Model`
      schema (`:openapi-generator:replaceSpec`; `checkOpenApiDiff` is clean)
- [x] 6.4 `./gradlew checkstyleMain checkstyleTest`, then
      `npx -y @fission-ai/openspec@1.14.3 validate web-search-content-affinity --strict`
