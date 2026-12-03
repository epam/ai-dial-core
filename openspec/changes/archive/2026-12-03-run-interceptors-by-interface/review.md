## What shipped
Chat completions, embeddings and the Responses API run only the interceptors that have a URL for the interface Core
calls them on, and skip the others, as the Anthropic Messages route does. An interceptor with `endpoint` and no
`responsesEndpoint` no longer fails Responses requests with `500`; they reach the deployment without it. Core
logs each skipped interceptor at INFO with the deployment and the interface. The interceptor docs state the rule and the
line, and list `responsesEndpoint`.

## Verification
Checkstyle main/test passed. `responsesRequestSkipsInterceptorsWithoutResponsesUrl` failed before the fix with `500` for
the chat-only interceptor and passes after it. `testSkippedInterceptorIsLogged` failed before the line was added and
passes after it; the `MessagesInterceptorApiTest` run writes the line for each skip. `MessagesInterceptorApiTest`, `DeploymentServiceTest`, `ResponsesApiTest`,
`RouterDecisionApiTest`, `EmbeddedCallApiTest`, `EmbeddedOriginApiTest`, `ErrorRowsApiTest`, `DeploymentApiTest`,
`MessagesApiTest` and the chat, Responses and interceptor controller tests passed. `ApplicationDeploymentApiTest`,
`PublicationApiTest`, `CustomApplicationApiTest.testApplicationListing` and `BudgetSpendCapsApiTest` fail on this
Windows machine on locked blob files and a `:` in a blob path, the first two the same way on `development` without
this change; none routes a request through an interceptor.
`AliasApiTest.chatCompletionToToolsetAliasAnswersAsForToolset` fails as it does on `development`. OpenSpec change
validation passed.

## Drift from design.md
None.

## Not done
A configuration check for interceptors a route skips.
