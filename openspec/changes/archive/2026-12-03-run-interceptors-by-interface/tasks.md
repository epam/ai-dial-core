## 1. Run interceptors only on the routes they have a URL for

- [x] Extend `responsesRequestSkipsInterceptorsWithoutResponsesUrl` in `MessagesInterceptorApiTest` with an
  interceptor that declares only `endpoint` (scenarios: Chat and Anthropic interceptor on the Responses API, Chat-only
  interceptor on the Responses API); the chat-only case fails before the fix with `500`.
- [x] Keep only interceptors with a URL for the route in `DeploymentService.isRunOn`, and update `DeploymentServiceTest`.
- [x] Keep `chatCompletionSkipsAnAnthropicOnlyInterceptor` passing (scenario: Anthropic-only interceptor on chat
  completions).
- [x] Log each skipped interceptor at INFO in `DeploymentService.getInterceptors`, checked by
  `DeploymentServiceTest.testSkippedInterceptorIsLogged` (scenario: Chat-only interceptor skipped on the Responses API).
- [x] Update `docs/dynamic-settings/interceptors.md`, the other routes and the skip line.
- [x] Run `./gradlew checkstyleMain checkstyleTest`, the touched test classes with `--tests`, and
  `openspec validate run-interceptors-by-interface --strict`.
