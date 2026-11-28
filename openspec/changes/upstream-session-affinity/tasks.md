# Tasks

## 1. Config and settings

- [ ] 1.1 Compare `design.md` with the code on `development`; on a drift, correct the decision or the Code map entry in
      place
- [ ] 1.2 D3: `Model.sessionAffinity` (`Boolean`, unset means off, alias `session_affinity`)
- [ ] 1.3 D4, D5: `upstreamSessionAffinity.sessionIdHeaders` and `threadIdHeaders` in
      `server/src/main/resources/aidial.settings.json`, a settings record that reuses the credential filter of
      `TracingSettings`, and `GenAiTraceAttributes.resolveConversationId` with the header list as a parameter
- [ ] 1.4 Test models in `server/src/test/resources/aidial.config.json`: four upstreams `up-a` to `up-d` with distinct
      keys; one upstream in tier 0 and two in tier 1; two upstreams with no `id` and one endpoint; two upstreams with
      `autoCachingSupported: true` that serve Messages and Responses; each with `sessionAffinity: true`
- [ ] 1.5 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*UpstreamRouteProviderTest"
      --tests "*TracingSettingsTest"`

## 2. Session pick

- [ ] 2.1 Tests first. `TieredBalancerTest`: "Shares follow weights" (`testSessionSharesFollowWeights`), "Added
      upstream takes only its share" (`testAddedUpstreamTakesOnlyItsShare`), "Two upstreams behind one endpoint"
      (`testRepeatedEndpointsGetDistinctIdentities`), plus unit cases for a cooled-down upstream
      (`testSessionMovesOnlyFromCooledDownUpstream`) and for skipping tried upstreams
      (`testSessionPickSkipsTriedUpstreams`). `UpstreamRouteProviderTest`: "Same pick on a new balancer"
      (`testSessionPickSameOnNewProvider`), "No session id" (`testNoSessionIdUsesCacheEntryOrRandomPick`), "Field not
      set" (`testSessionIgnoredWhenAffinityOff`), the last two with a fixed `Random`. `UpstreamRouteTest`: the session
      pick before the cache entry (`testSessionPickWinsOverCachedUpstream`) and the retry by the next choice
      (`testRetryAfterSessionPickTakesNextChoice`)
- [ ] 2.2 D1, D2, D8, D9: the score from SHA-256, the upstream identity, and the synchronized session pick in
      `TieredBalancer` over the same candidates as `next`, minus the tried ones, with its fallback when no upstream is
      available
- [ ] 2.3 D6, D7: `UpstreamRoute.next` (with a session key every attempt by the session pick; without one unchanged)
      and `UpstreamRouteProvider.get` (the session key only for a `Model` with `sessionAffinity` and no upstream id);
      the digests run before the lock
- [ ] 2.4 Measurement: a timing loop of 1,000,000 session picks over 20 upstreams, against the same number of random
      picks; the result goes to `review.md`
- [ ] 2.5 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*TieredBalancerTest"
      --tests "*UpstreamRouteTest" --tests "*UpstreamRouteProviderTest"`

## 3. Controllers

- [ ] 3.1 Tests first. New `UpstreamSessionAffinityApiTest` (full stack, `MockWebServer`, upstreams told apart by
      `X-UPSTREAM-KEY`): "Requests of one session with different last messages"
      (`testSessionRequestsReachSameUpstream`), "The value decides, not the header name"
      (`testSessionIdFromAnyListedHeader`), "The client channel id is not a session id"
      (`testChannelIdIsNotASessionId`), "Each sub-agent keeps its own upstream" (`testThreadIdSplitsSession`), "Side
      requests stay with the main thread" (`testRequestsWithoutThreadIdShareUpstream`), "Lower tier only when the
      higher one is unavailable" (`testSessionPickUsesLowerTierWhenHigherFails`), "Upstream cooling down"
      (`testSessionMovesToNextChoiceDuringCoolDown`), "X-UPSTREAM-ID wins" (`testUpstreamIdHeaderWinsOverSession`),
      "Retry after the session's upstream fails" (`testRetryTakesSessionNextChoice`). `MessagesApiTest`: "Session pick
      wins over the cache entry" (`testSessionPickWinsOverCacheEntry`), "Cache entry written for the session's
      upstream" (`testCacheEntryWrittenForSessionUpstream`), "Cache entry still pins a request without a session key"
      (`testCacheEntryPinsRequestWithoutSessionKey`). `ResponsesApiTest`: "Stamped reasoning item wins"
      (`testReasoningItemWinsOverSessionPick`)
- [ ] 3.2 D4, D5, D6: `BaseChatCompletionController.processChatCompletionsRequestBody`,
      `ResponsesController.handleRequestBody` and `MessagesBaseController.prepareUpstreamRoute` resolve the session key
      and pass it
- [ ] 3.3 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*UpstreamSessionAffinityApiTest"
      --tests "*MessagesApiTest" --tests "*ResponsesApiTest"`

## 4. Docs

- [ ] 4.1 `docs/dynamic-settings/models.md`: `sessionAffinity` - what it does, where the session key comes from, the
      precedence of the pins, an `id` on every upstream, comparing the busiest session-minute with the per-upstream
      token quota before turning it on, and that every Core instance must run this version before the field is set
- [ ] 4.2 `README.md` static settings table and `docs/tracing.md`: `upstreamSessionAffinity.sessionIdHeaders` and
      `threadIdHeaders`, why the client channel id is not in the default list, and that an empty `sessionIdHeaders`
      turns session affinity off
- [ ] 4.3 After the push, check that CI regenerated `docs/open_api_core.yaml` with `sessionAffinity` in the `Model`
      schema (deferred: needs the CI run)
- [ ] 4.4 `./gradlew checkstyleMain checkstyleTest`, then
      `npx -y @fission-ai/openspec@1.14.3 validate upstream-session-affinity --strict`
