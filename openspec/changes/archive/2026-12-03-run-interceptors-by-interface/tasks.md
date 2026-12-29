## 1. Run interceptors only on the routes whose interface they declare

- [x] Extend `responsesRequestSkipsInterceptorsWithoutResponsesInterface` in `MessagesInterceptorApiTest` with an
  interceptor that declares only `endpoint` (scenarios: Chat and Anthropic interceptor on the Responses API, Chat-only
  interceptor on the Responses API); the chat-only case fails before the fix with `500`.
- [x] Keep only interceptors that declare the route's interface in `DeploymentService.isRunOn`, and update
  `DeploymentServiceTest`.
- [x] Keep an interceptor whose translator is not registered on its route, and answer `503` at its pass in
  `BaseInterceptorController.handle`: `testInterceptorWithUnregisteredTranslatorStaysOnItsRoute` and
  `chatCompletionFailsAtAnInterceptorWhoseTranslatorIsNotRegistered` (scenario: Chat interceptor whose translator is
  not registered).
- [x] Keep `chatCompletionSkipsAnAnthropicOnlyInterceptor` passing (scenario: Anthropic-only interceptor on chat
  completions).
- [x] Log each skipped interceptor at INFO in `DeploymentService.getInterceptors`, checked by
  `DeploymentServiceTest.testSkippedInterceptorIsLogged` (scenario: Chat-only interceptor skipped on the Responses API).
- [x] Update `docs/dynamic-settings/interceptors.md`: the other routes, the skip line, `interfaces.openaiResponses`,
  `mode` and `translator`, and the Responses `overridePaths` keys.
- [x] Run `./gradlew checkstyleMain checkstyleTest`, the touched test classes with `--tests`, and
  `openspec validate run-interceptors-by-interface --strict`.
