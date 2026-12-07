## What shipped
Chat completions, embeddings and the Responses API skip the interceptors that do not declare the interface Core calls
them on, as the Anthropic Messages route does. An interceptor with `endpoint` and no Responses entry no longer fails
Responses requests with `500`; they reach the deployment without it. An interceptor whose translator is not registered
still declares its interface, and its pass answers `503`, where the missing URL ended in `500`. Core logs each skipped
interceptor at INFO with the deployment and the interface. The interceptor docs state the rule and the line, list
`responsesEndpoint`, and now list `interfaces.openaiResponses`, which Core already served for interceptors while the
docs said it was dropped, with its `overridePaths` keys.

## Verification
Checkstyle main/test passed. `responsesRequestSkipsInterceptorsWithoutResponsesInterface` failed before the fix with
`500` for the chat-only interceptor and passes after it. `testSkippedInterceptorIsLogged` failed before the line was
added and passes after it; the `MessagesInterceptorApiTest` run writes the line for each skip.
`testInterceptorWithUnregisteredTranslatorStaysOnItsRoute` failed on the first version of this change, which dropped
such an interceptor, and passes after it; `chatCompletionFailsAtAnInterceptorWhoseTranslatorIsNotRegistered` asserts
`503`. `ChatCompletionInterceptorControllerTest.handle_bodyReadFailure_respondsUnprocessableEntity` now gives its
interceptor an endpoint, which the `503` check needs before the body is read.

`MessagesInterceptorApiTest`, `DeploymentServiceTest`, the chat, Responses, response item and interceptor controller
tests, `DeploymentPostControllerTest`, `EmbeddedCallApiTest`, `ProxyTest`, `ToolSetApiTest`, `RouterDecisionApiTest`,
`ResponsesApiTest`, `ApplyDefaultDeploymentSettingsFnTest` and `BudgetEnforcerTest` passed on the final code, and
earlier `EmbeddedOriginApiTest`, `DeploymentApiTest`, `ErrorRowsApiTest`, `MessagesApiTest` and
`MessagesSpendLimitApiTest`. `BudgetSpendCapsApiTest`, whose `icpt` interceptor declares `interfaces.openaiResponses`,
passes except `testApiKeyCallerReportsItsBoundBudget`, which fails on this Windows machine on a `:` in a blob path.
`ApplicationDeploymentApiTest`, `PublicationApiTest` and `CustomApplicationApiTest.testApplicationListing` fail on this
Windows machine on locked blob files and a `:` in a blob path, the first two the same way on `development` without
this change; none routes a request through an interceptor.
`AliasApiTest.chatCompletionToToolsetAliasAnswersAsForToolset` fails as it does on `development`. OpenSpec change
and spec validation passed.

Two local code reviews ran. The first found that the first version bypassed a guard whose translator is not
registered; D1 now keeps it. The second found that such a guard then failed through a null URI with `500`; its pass
now answers `503`. They also found that a chain continued on another API skips the interceptors the client's route
skipped, and that a pass-through entry with no URL is skipped; both are stated in the design's risks and the docs.

## Drift from design.md
None.

## Not done
A configuration check for interceptors a route skips, or for entries with no URL. Continuing a chain on another API
per hop, so that an interceptor converting between APIs reaches the interceptors of the API it calls back on.
