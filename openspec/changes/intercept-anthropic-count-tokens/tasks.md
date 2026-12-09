# Tasks

## 1. Interceptors on `count_tokens`

- [ ] 1.1 In `MessagesInterceptorApiTest`, extend `mapInterceptor` to serve `/<name>/anthropic/v1/messages/count_tokens` as well. It calls Core back on the path it received, and marks a relayed count in a way a count body allows (it has no `stop_reason`), for example by adding a `via_<name>` field. Write the tests before the code, one per scenario:
  - `countTokensIsIntercepted` replaces `countTokensIsNotIntercepted` ("Token counting is intercepted"). It also asserts that `assertUsed` stays `0` for the model and that the row's `execution_path` is `["i1", "claude-guarded"]`.
  - `countTokensSkipsTheChatOnlyInterceptor` ("Token counting skips an interceptor without an Anthropic interface").
  - `countTokensUsesTheInterceptorsOverridePath` ("Interceptor's override path for token counting") and `countTokensAppliesTheInterceptorsDefaults` ("Interceptor's defaults on token counting"), each with a new interceptor in `messages-interceptors.json`.
  - `countTokensGoesOnAlongTheChain` ("Token counting goes on along the chain").
  - `countTokensRunsTheRouterCandidatesInterceptors` ("Router candidate on token counting"), modelled on `routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun`.
  - `messagesKeyGoesOnAlongTheChainOnCountTokens` ("Key made on messages goes on along the chain on token counting").
  - `chatKeyOnCountTokensStartsTheMessagesChain` ("Chat key on token counting starts the Anthropic chain").

  Verify each fails against `development` for the reason its scenario states.
- [ ] 1.2 In `InterceptorPluginApiTest`, `testTokenCountingHandedToThePlugin` replaces `testTokenCountingNotInterceptedByThePlugin` ("Token counting handed to the interceptor's plugin"). Add `testTokenCountingCallGoesOn` ("Token counting call goes on"). Verify both fail against `development`.
- [ ] 1.3 The scenarios carried unchanged into the re-added requirements keep their tests; update the spec-name comments above them:
  - "Interceptors on Anthropic messages and token counting":
    - `interceptorReceivesTheAnthropicRequest`
    - `chatOnlyInterceptorIsSkipped`
    - `chainSkipsTheChatOnlyInterceptor`
    - `interceptorDoesNotReceiveTheClientsBearerToken`
    - `interceptorWithForwardAuthTokenReceivesTheClientsBearerToken`
  - "Interceptor plugin on every route that runs interceptors":
    - `testEmbeddingsHandedToTheInterceptorsPlugin`
    - `testUnifiedChatEndpointHandedToTheInterceptorsPlugin`
    - `testResponsesCreateHandedToTheInterceptorsPlugin`
    - `testResponsesItemOperationHandedToTheInterceptorsPlugin`
    - `testMessagesHandedToTheInterceptorsPlugin`

  Verify that grep finds no comment in either test class still naming a removed requirement.
- [ ] 1.4 Remove `MessagesBaseController.isIntercepted` and the `MessagesController` override, so that `dispatch`, `serveCandidate` and `setupDeployment` take the interceptor branches on both routes (design.md Code map). Refresh the Javadoc listed in the Code map: `MessagesCountTokensController`, `MessagesBaseController.buildEnhancementFunctions`, `MessagesBaseController.dispatch` and the `MessagesInterceptorController` class. Verify the tests from 1.1 and 1.2 pass.
- [ ] 1.5 Measure the per-request cost. `countTokensGoesOnAlongTheChain` asserts that `i1`, `i2` and the mock origin each receive the count once (`n + 1` passes for `n` interceptors, design.md Effect per request). The existing `MessagesApiTest` count tests still see one origin request with no interceptor.
- [ ] 1.6 Update `docs/dynamic-settings/interceptors.md`:
  - In "Interceptors on the Anthropic Messages API": both paths run the chain, the interceptor receives the ingress path, calls back on the path it received, and a key goes on along the chain on either path. An interceptor with nothing to check on a count sends it on unchanged, and its `anthropicMessages.defaults` apply to count bodies too.
  - In the interceptor `overridePaths` keys under `anthropicMessages`, add `postAnthropicMessagesCountTokens`.
  - In the plugin section's list of call-back paths, add `/anthropic/v1/messages/count_tokens`.

  Verify that nothing in the file still says `count_tokens` runs no interceptors.
- [ ] 1.7 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.MessagesInterceptorApiTest" --tests "com.epam.aidial.core.server.InterceptorPluginApiTest" --tests "com.epam.aidial.core.server.MessagesApiTest" --tests "com.epam.aidial.core.server.AliasApiTest"`, then `npx -y @fission-ai/openspec@1.14.3 validate intercept-anthropic-count-tokens --strict`. All pass.
- [ ] 1.8 "Defaults on a token count" (D3): in `ApplyDefaultDeploymentSettingsFn.applyDefaults`, leave the generation fields out of a count body. `countTokensAppliesTheInterceptorsDefaults` ("A generation default stays out of a count") gives `defaults-guard` a `temperature` default, and `ApplyDefaultDeploymentSettingsFnTest` covers the deployment's defaults on a count and on a message. Update the `anthropicMessages.defaults` paragraph of `docs/dynamic-settings/models.md`, and the `count_tokens` `@ApiResponse` in `MessagesCountTokensController` with `docs/open_api_core.yaml`: the client gets what an interceptor answers.
- [ ] 1.9 "Deployment closed to per-request keys": `countTokensRefusedForDeploymentClosedToPerRequestKeys` ("Token counting behind an interceptor refused"). `routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun` and `countTokensRunsTheRouterCandidatesInterceptors` share `assertRouterCandidateRunsOnlyItsOwnInterceptors`, which also asserts the candidate's origin row names the router as `parent_deployment`. `chatOnlyInterceptorIsSkipped` and `countTokensSkipsTheChatOnlyInterceptor` share `assertChatOnlyInterceptorIsSkipped`. One `readKey` in `ResourceBaseTest` replaces the private copies. Then run checkstyle, the 1.7 test classes plus `ApplyDefaultDeploymentSettingsFnTest`, `AliasPublicApiTest`, `DelegatedLinkApiTest` and `RouterDecisionApiTest`, and the validate.

## Workflow follow-up

- Write `review.md`, archive the change with `npx -y @fission-ai/openspec@1.14.3 archive intercept-anthropic-count-tokens -y`, then run `validate --specs --strict`.
