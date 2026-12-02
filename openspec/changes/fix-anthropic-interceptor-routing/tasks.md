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
