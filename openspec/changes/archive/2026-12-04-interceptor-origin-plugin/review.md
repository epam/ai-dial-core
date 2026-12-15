# Review

## What shipped

- Config: an interceptor accepts a plugin url (`dial-plugin://<name>[/<path>]`) in its `baseUrl`, an `interfaces.<type>.base_url` and a translator's `baseUrl`, inline or named. The rejection `A plugin is not supported for an interceptor` is gone. A blank plugin name is rejected as on a model; a name with no `plugins` entry is accepted and fails the hop at request time.
- Request: `BaseInterceptorController.sendRequest` resolves the plugin from the in-memory config and hands the hop to it in process on every route that runs interceptors (deployments-POST, `/openai/v1/chat/completions`, Responses create and item operations, Anthropic Messages). The plugin's answer, failures and client-gone handling are relayed as for an HTTP interceptor.
- Chain: the plugin goes on through `HostDelegate.call` with the interceptor's per-request key. Mixed HTTP and plugin chains work in either order, and the existing depth limit of 32 still applies.
- `EmbeddedProxyRequest.onAnswer`: on an interceptor's pass whose client left, the failure now goes to `handleProxyResponseError`, which answers 502 and deletes the per-request key instead of leaving it to expire by TTL (D6).
- The unused overload `BaseDeploymentPostController.createProxyRequest(String)` was removed.
- `aidial-core-plugin-api`: Javadoc, and the `PluginTarget` value `INTERCEPTOR`, added last after PR review (D3), so a provider that keeps the default lists `interceptor` in `GET /v1/admin/plugin-providers`. Docs: `docs/dynamic-settings/interceptors.md`, `docs/dynamic-settings/plugins.md`, `CLAUDE.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: pass, after five test method names were renamed for `AbbreviationAsWordInName`.
- `./gradlew :aidial-core-plugin-api:build`: pass.
- `./gradlew :server:test`: pass for InterceptorPluginApiTest (new), EmbeddedCallApiTest, EmbeddedOriginApiTest, ConfigPostProcessorTest, EmbeddedProxyRequestTest, EmbeddedDecisionApiTest, ChatCompletionInterceptorControllerTest, ResponsesInterceptorControllerTest, MessagesInterceptorApiTest, ResponsesApiTest and ConfigInterceptorTest. The new tests failed against the old code before the change. The client-left key test fails when the `EmbeddedProxyRequest` line is reverted.
- `openspec validate interceptor-origin-plugin --strict` and `validate --all --strict`: valid.
- The low review findings were fixed in the tests only:
  - `testNextInterceptorEachOnce` now checks that `pi2`'s plugin, reached by `pi1`'s call, gets `body` as well as `bodyTree` (D4).
  - Removed from EmbeddedOriginApiTest as duplicates: `testInterceptorPluginNotRegisteredYet`, covered by `testEmbeddedInterceptor` (no `plugins.p1` there), and `testInterceptorWithInlineTranslatorPlugin`, covered by the PUT of `InterceptorPluginApiTest.testTranslatedAnthropicEntryWithPluginIsSkipped`.
  - Merged in InterceptorPluginApiTest: `testInterceptorsPluginToldTheClientIsGone` into `testInterceptorsKeyDeletedAfterItsClientLeft`, and `testInterceptorNamingAnEntryOutsideTheDeclaredTargets` into `testChatCompletionHandedToTheInterceptorsPlugin`, which now checks the plugin's answer.
  - `openRequest` and `callThrough` moved to ResourceBaseTest, used by InterceptorPluginApiTest and EmbeddedCallApiTest.
  - After that: checkstyle pass; InterceptorPluginApiTest 36, EmbeddedOriginApiTest 53, EmbeddedCallApiTest 34 and EmbeddedDecisionApiTest 27 tests pass; `validate interceptor-origin-plugin --strict` valid.
- Cost check: the code matches the "Effect per request" section of design.md. A plugin hop takes 2 Core passes and 0 HTTP requests. The child pass does not parse the body again and serializes it once (D4). Redis sees only the existing write and delete of the per-request key. Each pass gets one token-stats span. The plugin lookup is in memory and runs on the task executor.

## Drift from design.md

- Two spec-delta scenarios in deployment-origin were wrong and were corrected without code changes:
  - "Interceptor's provider does not serve requests" became "Interceptor's plugin cannot be created" (502 `Failed to connect to upstream server`), because test-echo creates a plugin that then fails each request.
  - "Loop through a guard stopped at the depth limit" contradicted its own requirement and became "Call to a deployment behind the same interceptor". The depth limit is still shown by "Chain's deployment called by name while interceptors remain".
- The design.md Code map Tests entry and five test names in tasks.md were updated to match.

## Not done

- Task 5.1, a perf-environment A/B of a pass-through HTTP interceptor against the forward sample as the interceptor, is deferred. It needs the perf environment and an image built with `SAMPLE_PLUGINS=true`.
- The base spec scenario "Embedded origin failure" / "Provider that does not serve requests" predates this change and has the same mistake as the first corrected scenario. It was left as is.
- CI must still run the full test suite.
