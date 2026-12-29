# Tasks

## 1. Tests first

- [x] 1.1 `MessagesInterceptorApiTest` (config `dial-config/messages-interceptors.json`), one test per scenario:
  - "Interceptor with an Anthropic interface": `interceptorReceivesTheAnthropicRequest`, `receivedBodyIsTheClientsBody`.
  - "Interceptor without an Anthropic interface": `chatOnlyInterceptorIsSkipped`.
  - "Skipped interceptor in the middle of a chain": `chainSkipsTheChatOnlyInterceptor`.
  - "Anthropic-only interceptor on chat completions": `chatCompletionSkipsAnAnthropicOnlyInterceptor`.
  - "Token counting is not intercepted": `countTokensIsNotIntercepted`.
  - "Next interceptor on the Anthropic Messages route": `chainSkipsTheChatOnlyInterceptor` (the key `i2` receives).
  - "Interceptor calling another deployment on the Anthropic Messages route":
    `interceptorCallsAnotherDeploymentThenGoesOnAlongTheChain`.
  - A streamed answer relayed through the interceptor: `streamedAnswerPassesThroughTheInterceptor`.
- [x] 1.2 `DeploymentServiceTest`: the chain on the Anthropic route keeps the interceptors declaring it and a name the
  config does not hold; chat completions and the Responses API skip only the Anthropic interceptors without their URL.

## 2. Code

- [x] 2.1 `MessagesInterceptorController`: the interceptor pass of the route, mirroring `ResponsesInterceptorController`.
- [x] 2.2 `MessagesBaseController`: the interceptor dispatch in `handle` and `serveCandidate`, and the chain in
  `setupDeployment`, for `MessagesController` only.
- [x] 2.3 `DeploymentService.getInterceptors` takes the interface Core calls an interceptor on; every caller passes it.

## 3. Docs

- [x] 3.1 `docs/dynamic-settings/interceptors.md`: `anthropicMessages` as a second interface an interceptor can declare,
  what an interceptor receives on the route, how it calls back, and that the other routes skip an Anthropic-only one.

## 4. Checks

- [x] 4.1 `./gradlew checkstyleMain checkstyleTest`
- [x] 4.2 `./gradlew :server:test --tests "com.epam.aidial.core.server.MessagesInterceptorApiTest" --tests "com.epam.aidial.core.server.service.DeploymentServiceTest" --tests "com.epam.aidial.core.server.controller.ChatCompletionsControllerTest" --tests "com.epam.aidial.core.server.controller.ResponseItemControllerTest" --tests "com.epam.aidial.core.server.MessagesApiTest" --tests "com.epam.aidial.core.server.controller.ResponsesInterceptorControllerTest" --tests "com.epam.aidial.core.server.RouterDecisionApiTest"`
- [x] 4.3 `npx -y @fission-ai/openspec@1.14.3 validate anthropic-messages-interceptors --strict`
