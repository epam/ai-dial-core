# Tasks

## 1. Accept a plugin url on an interceptor

- [x] 1.1 Tests first, in `config/ConfigPostProcessorTest`: turn `testEmbeddedInterceptorRejected` and
  `testInterceptorWithInlineTranslatorPluginRejected` into `testEmbeddedInterceptorAccepted` and
  `testInterceptorWithInlineTranslatorPluginAccepted` (no warnings), add `testInterceptorWithBlankPluginNameRejected`
  (`A plugin name cannot be blank`), and add `testConfigFileWithPluginInterceptorLoads` (scenario: Config file with a
  plugin interceptor). Verify the accept cases fail before 1.3.
- [x] 1.2 Tests first, in `EmbeddedOriginApiTest`: turn `testEmbeddedInterceptor` and `testInterceptorWithPluginBaseUrl`
  into `200` checks (scenarios: Interceptor with a plugin interface base url, Interceptor with a plugin baseUrl, and
  Interceptor plugin not registered yet, as no `plugins.p1` exists there), and add `testInterceptorPluginUrlWithBlankName`
  (the deployment-interfaces-config scenario of that name). Interceptor with an inline translator plugin is the PUT of
  `InterceptorPluginApiTest.testTranslatedAnthropicEntryWithPluginIsSkipped`.
- [x] 1.3 Remove the interceptor branches and `NO_PLUGIN_FOR_INTERCEPTOR` from
  `ConfigPostProcessor.validatePluginReference` and `validateDeploymentPluginUrls`, with the Javadoc sentences that say
  an interceptor cannot name a plugin. Verify 1.1 and 1.2 pass.
- [x] 1.4 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.config.ConfigPostProcessorTest" --tests "com.epam.aidial.core.server.EmbeddedOriginApiTest"`.

## 2. Serve the interceptor hop by its plugin

- [x] 2.1 Tests first: a new `InterceptorPluginApiTest` in the server module (extends `ResourceBaseTest`; plugins,
  interceptors and models written with `adminPut` as `EmbeddedCallApiTest` does; HTTP origins on `TestWebServer`;
  `TestOriginPluginProvider.reset()` before each test), one test per scenario:
  - deployment-origin "Interceptor plugin request": `testChatCompletionHandedToTheInterceptorsPlugin` (the request's
    `body` holds the client's `messages`, `bodyTree` equals `body` parsed, the client gets the plugin's answer; also
    plugin-registry "Plugin targets are a hint", as `test-origin` declares only `router`), `testCallerHandedToTheInterceptorsPlugin`,
    `testInterceptorsBaseUrlWithPathAfterThePluginName`;
  - "Interceptor plugin on every intercepted route": `testEmbeddingsHandedToTheInterceptorsPlugin`,
    `testUnifiedChatEndpointHandedToTheInterceptorsPlugin`, `testResponsesCreateHandedToTheInterceptorsPlugin`,
    `testResponsesItemOperationHandedToTheInterceptorsPlugin`, `testMessagesHandedToTheInterceptorsPlugin`,
    `testTokenCountingNotInterceptedByThePlugin`;
  - "Interceptor plugin answer": `testGuardAnswersByItself` (`X-Test-Status: 400`),
    `testStreamedAnswerFromTheInterceptorsPlugin`, `testInterceptorsKeyDeletedWhenItsPassEnds` (an HTTP request with the
    `API-KEY` of `TestOriginPluginProvider.REQUESTS`);
  - "Interceptor plugin failure": `testInterceptorsPluginEntryMissing`, `testInterceptorsPluginCannotBeCreated` (`failCreate`),
    `testInterceptorsPluginCallFails` (`X-Test-Fail: call`), `testInterceptorsPluginAnswersNull` (`X-Test-Fail: null`);
  - "Client gone from an interceptor plugin" and "Interceptor plugin failing after its client left":
    `testClientDisconnectsMidStreamFromAnInterceptorsPlugin` (`X-Test-Hold`), `testInterceptorsKeyDeletedAfterItsClientLeft`
    (`X-Test-Await-Cancel`: the plugin is told, then the key as above);
  - deployment-interfaces-config "Route rules for a plugin interceptor": `testChatOnlyPluginInterceptorOnTheResponsesApi`,
    `testTranslatedAnthropicEntryWithPluginIsSkipped`.

  Verify the request, answer and client-gone tests fail before 2.2 (today's hop answers `502`).
- [x] 2.2 In `BaseInterceptorController.sendRequest`, pass `DeploymentEndpointUtil.resolvePlugin(context.getDeployment(),
  interfaceType(), context.getConfig().getTranslators())` to `createProxyRequest(uri, plugin)` and drop the
  `PLUGIN_URL_PREFIX` failure and its comment (design D1); delete `BaseDeploymentPostController.createProxyRequest(String)`,
  which has no caller left. In `EmbeddedProxyRequest.onAnswer`, take the client-gone
  branch only when the pass is not an interceptor's, and fix its comment (design D6); verify
  `testInterceptorsKeyDeletedAfterItsClientLeft` fails before this line and passes after. Verify 2.1 passes.
- [x] 2.3 Turn `EmbeddedCallApiTest.testInterceptorNamingTranslatorWithPlugin` into deployment-origin "Interceptor
  naming a translator with a plugin": the plugin receives `POST /openai/deployments/i-tr/chat/completions`, and the
  client gets its answer with `200`.
- [x] 2.4 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.InterceptorPluginApiTest" --tests "com.epam.aidial.core.server.EmbeddedCallApiTest" --tests "com.epam.aidial.core.server.EmbeddedOriginApiTest" --tests "com.epam.aidial.core.server.EmbeddedDecisionApiTest" --tests "com.epam.aidial.core.server.controller.ChatCompletionInterceptorControllerTest" --tests "com.epam.aidial.core.server.controller.ResponsesInterceptorControllerTest" --tests "com.epam.aidial.core.server.MessagesInterceptorApiTest"`.

## 3. The chain through a plugin interceptor

- [x] 3.1 Tests in `InterceptorPluginApiTest`, one per scenario of deployment-origin "Chain continued from an interceptor
  plugin", "Interceptor plugin's call on deployments-POST" and "Calls of an interceptor plugin": `testLastInterceptorGoesOn`, `testNextInterceptorEachOnce` (two
  interceptors on one plugin entry, `X-Test-Call-Again`; `pi2`'s request has `body` as well as `bodyTree`, design D4), `testLastInterceptorCallsTheChainsDeploymentByName`,
  `testChainsDeploymentCalledByNameWhileInterceptorsRemain` (`X-Test-Call-Again`; `pi2`'s path never in
  `TestOriginPluginProvider.REQUESTS`), `testChatCompletionsAndResponsesCallsGoOnByPosition`
  (`X-Test-Call-Model: other`), `testMessagesCallGoesOn`, `testItemOperationGoesOn` (`X-Test-Call-Method: GET`),
  `testHttpInterceptorBeforePluginInterceptor` and `testPluginInterceptorBeforeAnHttpInterceptor` (the HTTP
  interceptor on `TestWebServer`, calling Core back as `MessagesInterceptorApiTest.mapInterceptor` does and passing the
  `X-Test-*` headers it received on), `testInterceptorsPluginCallsAnotherDeployment`,
  `testLimitsAndRowsAsBehindAnHttpInterceptor` (limits through `GET /v1/deployments/m/limits`, rows read as
  `EmbeddedCallApiTest.testChildRow` reads them), `testBackgroundCreateThroughPluginInterceptor`,
  `testCallToDeploymentBehindTheSameInterceptor` (`X-Test-Call-Again`), `testCallAfterTheInterceptorsPassEnded` (a call
  through `TestOriginPluginProvider.HOSTS`), `testClientGoneWhileAnInterceptorsCallStreams` (`X-Test-Call` to `app2`
  with `X-Test-Hold`) and `testUserInfoThroughAnInterceptorsHost` (`X-Test-Call-Method: GET`).
- [x] 3.2 These scenarios rest on code read, not run (design D2). Where one fails, a fix confined to the in-process call
  path (`VertxHostDelegate`, `EmbeddedProxyRequest`, `EmbeddedServerRequest`) may be made, with design.md D2 or the Code
  map corrected in place and the drift reported for review.md "Drift from design.md". A fix that would change a
  controller serving HTTP call backs (`DeploymentPostController`, `ChatCompletionsController`, `ResponsesController`,
  `ResponseItemController`, `anthropic/MessagesBaseController`) stops the task: revise the spec delta and design D2
  (opsx:update) and bring it back for review first. Verify every test of 3.1 passes.
- [x] 3.3 Run `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.InterceptorPluginApiTest" --tests "com.epam.aidial.core.server.EmbeddedCallApiTest" --tests "com.epam.aidial.core.server.MessagesInterceptorApiTest" --tests "com.epam.aidial.core.server.ResponsesApiTest"`.

## 4. Docs

- [x] 4.1 `docs/dynamic-settings/interceptors.md`: replace the note "A plugin is **not** supported for interceptors"
  with a section "Interceptors served by a plugin": where the plugin url goes (`baseUrl`, an interface `base_url`, a
  translator's `baseUrl`), what the plugin receives, how it goes on (`/openai/deployments/interceptor/<action>`, and the
  other APIs as an HTTP interceptor does; not the chain's deployment by name on deployments-POST, deployment-origin
  "Chain's deployment called by name while interceptors remain"), that it may answer by itself, that a background
  Responses create it passes on fails and the headers Core sets for an origin are dropped from its calls (design D5),
  the failure answers, no analytics row, the depth limit of 32, and the rollout order (design Migration Plan). Verify
  each rule it states against the spec deltas.
- [x] 4.2 `docs/dynamic-settings/plugins.md`: the preview note says a plugin answers a deployment interface or an
  interceptor, with request and response filters later; "Origin plugins" names interceptors and links interceptors.md;
  the bullet "Not for interceptors" under "Translating for a deployment" goes; `targets()` under "Building a plugin"
  lists `INTERCEPTOR` among the five default targets and says an interceptor may name any entry (design D3). Verify no sentence of the file
  still says an interceptor is always called over HTTP.
- [x] 4.3 `aidial-core-plugin-api`: Javadoc of `Plugin` (it answers an interceptor's requests too) and
  `HostDelegate.call` (an interceptor's plugin goes on along the chain with its calls, which carry the interceptor's
  key); `PluginTarget` gains `INTERCEPTOR`, last (design D3), and `ConfigPluginApiTest.testProviderWithoutMetadataListed`
  expects it among the default targets. Verify `./gradlew :aidial-core-plugin-api:build`.
- [x] 4.4 Run `./gradlew checkstyleMain checkstyleTest`; no test class is touched in this group.

## 5. Measurement and integration

- [ ] 5.1 Same-day A/B on the perf environment, on an image built with `--build-arg SAMPLE_PLUGINS=true`: a model behind
  one pass-through HTTP interceptor against the same model behind the `forward` sample with settings
  `{"deployment": "interceptor"}` as its interceptor, after checking that a chat completion through the sample reaches
  the model. Record Core CPU per request and the p50 and p99 latency in review.md against design "Effect per request"
  (deferred: needs the perf environment and an image with the sample plugin).
- [x] 5.2 Run `./gradlew checkstyleMain checkstyleTest`, the test classes of groups 1 to 3 with `--tests`, and
  `npx -y @fission-ai/openspec@1.14.3 validate interceptor-origin-plugin --strict`.

## Workflow follow-up

- Write review.md in the change folder, then `npx -y @fission-ai/openspec@1.14.3 archive interceptor-origin-plugin -y`
  and `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- The follow-up change: the smaller filter contract of issue #2262 (a plugin that rewrites the request or the answer
  inside one pass, with no child pass).
