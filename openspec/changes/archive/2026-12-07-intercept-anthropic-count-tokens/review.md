## What shipped
- `/anthropic/v1/messages/count_tokens` now runs the deployment's Anthropic interceptors, as `/anthropic/v1/messages` does. The `isIntercepted` switch is gone from `dispatch`, `serveCandidate` and `setupDeployment`. Interceptor override paths, defaults, chains, router candidates and plugin interceptors all apply to count_tokens. `docs/dynamic-settings/interceptors.md` no longer says count_tokens skips interceptors.
- On a chain continuation `dispatch` keeps the key's interceptor list, so on both paths a router candidate's origin row behind a global interceptor names the router as `parent_deployment`, with no WARN. app-to-model-accounting "Deployment closed to per-request keys" now lists count_tokens, which such a deployment refuses `403` behind an interceptor.

## After code review
- An interceptor that called a router from the middle of its chain got a `500` when the router picked the chain's own deployment: the candidate dropped the key's whole list, the interceptors still to run included, and `handleInterceptor(0)` read the empty list. `resolveInterceptors` now drops only those up to the caller, and with a decision `ProxyContext.hasNextInterceptor` reads the candidate's list, not the key's index. This covers every route that serves a candidate.
- On a count, `ApplyDefaultDeploymentSettingsFn` adds only the top-level fields Anthropic's token count takes, from the interceptor's defaults and the deployment's alike.
- `countTokensIsIntercepted` checks for exactly one analytics row; the chat-key tests check that each Anthropic interceptor receives the path called back on.

## Verification
- Passed: checkstyleMain and checkstyleTest; MessagesInterceptorApiTest, InterceptorPluginApiTest, MessagesApiTest, AliasApiTest, AliasPublicApiTest, AliasInProcessApiTest, DelegatedLinkApiTest, RouterDecisionApiTest, OverridePathsApiTest, ResourceDependencyApiTest, EmbeddedOriginApiTest, MessagesSpendLimitApiTest, MessagesCacheWiringTest, DeploymentEndpointUtilTest; `openspec validate intercept-anthropic-count-tokens --strict`. BudgetSpendCapsApiTest failed only in testApiKeyCallerReportsItsBoundBudget, with an InvalidPathException (Illegal char <:>) on a blob path. That failure is the known Windows filesystem-path problem in the test's own setup, and that test does not call count_tokens.
- Cost claim: the code matches design.md "Effect per request". With n interceptors a count takes n + 1 passes, and the chain is resolved on the task executor from in-memory config.

## Drift from design.md
- The Code map entry for `processResponse` was corrected: only `dispatch` and the `MessagesInterceptorController` class Javadoc called the route not intercepted.
- "Effect per request" said each interceptor pass serializes the body twice; it serializes it at most once, only when its chain changed the body. Corrected in place.

## Not done
- Follow-up: chat completions, Responses and embeddings lost `parent_deployment` the same way. That is fixed in #2457, in the shared `BaseDeploymentPostController.resolveInterceptors`, which also covers both Anthropic paths; once both are merged, the `dispatch` line here is redundant and can go.
- CI must still run the full suite.
