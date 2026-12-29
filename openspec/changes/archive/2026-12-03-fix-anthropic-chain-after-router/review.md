## What shipped
Every interceptor key records the interface Core called the interceptor on in `initialDeploymentApi`. The Anthropic
route continues a key's chain, along the key's own list, when that value is `anthropicMessages` and the body names the
chain's deployment, so a router's candidate behind a global interceptor runs each interceptor once. Keys from chat
completions or Responses chains start the Anthropic chain. The interceptor docs describe the rule.

## Verification
Checkstyle main/test passed. `routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun` failed before the fix with
`g`, `i2`, `g`, `i2` and passes after it. `MessagesInterceptorApiTest`, `MessagesApiTest`, `RouterDecisionApiTest`,
`DeploymentApiTest`, `RootDeploymentAnalyticsLogApiTest`, `ResponsesApiTest`, `ChatCompletionInterceptorControllerTest`
and `DeploymentServiceTest` passed. `AliasApiTest.chatCompletionToToolsetAliasAnswersAsForToolset` fails as it does on
`development` without this change. OpenSpec change validation passed.

## Drift from design.md
None.

## Not done
The client's `X-DIAL-APPLICATION-*` and `Authorization` headers on the chat completions and Responses interceptor hops
are a separate change.
