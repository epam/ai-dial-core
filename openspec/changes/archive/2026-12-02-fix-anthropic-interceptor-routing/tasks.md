## 1. Fix and verify Anthropic interceptor routing

- [x] Add cross-API regressions: `chatKeyWithRemainingInterceptorsCallsMessagesWithoutInterceptors`,
  `chatKeyWithRemainingInterceptorsStartsTheMessagesChain`, `lastChatInterceptorKeyStartsTheMessagesChain`,
  `lastChatInterceptorKeyCallsMessagesWithoutInterceptors` in `MessagesInterceptorApiTest`.
- [x] Cover escaped targets with `escapedApplicationNameContinuesTheChain` and
  `routerSelectedEscapedApplicationNameContinuesTheChain`; retain matching-chain and other-deployment tests.
- [x] Cover translated/unserved/shared-base entries with `messagesSkipsTranslatedAndUnservedInterceptors` and
  `DeploymentServiceTest.testMessagesInterceptorsRequirePassthroughWithUrl`.
- [x] Match target and ordered list before continuing, and start a mismatched route's list independently of the old position.
- [x] Require pass-through mode and a configured Anthropic URL without changing other routes' policy.
- [x] Update `docs/dynamic-settings/interceptors.md` and validate the follow-up OpenSpec delta.
- [x] Run `./gradlew checkstyleMain checkstyleTest` and the touched/related test classes with `--tests`.

## 2. Credentials, the other-routes decision and docs

- [x] Drop the client's `Authorization` on the Anthropic interceptor hop unless `forwardAuthToken`:
  `interceptorDoesNotReceiveTheClientsBearerToken`, `interceptorWithForwardAuthTokenReceivesTheClientsBearerToken`.
- [x] Pin the other-routes skip of an interceptor serving chat completions and Anthropic Messages on the Responses API:
  `responsesRequestSkipsMessagesGuardWithoutResponsesUrl`; split the long requirements so each states one behaviour.
- [x] Docs in `docs/dynamic-settings/interceptors.md`: `forwardAuthToken`, `overrideName` and `defaults` on the Anthropic
  route, the double run on translated deployments, calls back on the other APIs, interceptors on an interceptor's own
  calls, and the Responses skip. The 402 text in the `MessagesController` annotation and `docs/open_api_core.yaml`.
- [x] Run `./gradlew checkstyleMain checkstyleTest`, the touched test classes with `--tests`, and
  `openspec validate fix-anthropic-interceptor-routing --strict`.
