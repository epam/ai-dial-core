## What shipped
- `/anthropic/v1/messages/count_tokens` now runs the deployment's Anthropic interceptors, as `/anthropic/v1/messages` does. The `isIntercepted` switch is gone from `dispatch`, `serveCandidate` and `setupDeployment`. Interceptor override paths, defaults, chains, router candidates and plugin interceptors all apply to count_tokens. `docs/dynamic-settings/interceptors.md` no longer says count_tokens skips interceptors.
- On a chain continuation `dispatch` keeps the key's interceptor list, so on both paths a router candidate's origin row behind a global interceptor names the router as `parent_deployment`, with no WARN. app-to-model-accounting "Deployment closed to per-request keys" now lists count_tokens, which such a deployment refuses `403` behind an interceptor.

## Verification
- Passed: checkstyleMain and checkstyleTest; MessagesInterceptorApiTest, InterceptorPluginApiTest, MessagesApiTest, AliasApiTest, AliasPublicApiTest, AliasInProcessApiTest, DelegatedLinkApiTest, RouterDecisionApiTest, OverridePathsApiTest, ResourceDependencyApiTest, EmbeddedOriginApiTest, MessagesSpendLimitApiTest, MessagesCacheWiringTest, DeploymentEndpointUtilTest; `openspec validate intercept-anthropic-count-tokens --strict`. BudgetSpendCapsApiTest failed only in testApiKeyCallerReportsItsBoundBudget, with an InvalidPathException (Illegal char <:>) on a blob path. That failure is the known Windows filesystem-path problem in the test's own setup, and that test does not call count_tokens.
- Cost claim: the code matches design.md "Effect per request". With n interceptors a count takes n + 1 passes, and the chain is resolved on the task executor from in-memory config.

## Drift from design.md
- The Code map entry for `processResponse` was corrected: only `dispatch` and the `MessagesInterceptorController` class Javadoc called the route not intercepted.
- "Effect per request" said each interceptor pass serializes the body twice; it serializes it at most once, only when its chain changed the body. Corrected in place.

## Not done
- Follow-up: chat completions, Responses and embeddings lost `parent_deployment` the same way. That is fixed in #2457, in the shared `BaseDeploymentPostController.resolveInterceptors`, which also covers both Anthropic paths; once both are merged, the `dispatch` line here is redundant and can go.
- CI must still run the full suite.
