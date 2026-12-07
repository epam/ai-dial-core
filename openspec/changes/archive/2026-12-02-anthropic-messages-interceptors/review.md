# Review

## What shipped

- `POST /anthropic/v1/messages` runs the called deployment's interceptors that declare `interfaces.anthropicMessages`,
  in chat completions order, and skips the others. `count_tokens` runs none.
- The interceptor receives the client's Anthropic body at its `base_url` + `/anthropic/v1/messages`, the client's
  headers, `X-DIAL-DEPLOYMENT-ID` and a per-request key carrying the chain; a streamed answer is relayed.
- On the interceptor's call back to `POST /anthropic/v1/messages`, a body `model` naming the chain's deployment goes
  on along the chain, and another `model` calls that deployment with the same key.
- Chat completions, embeddings and the Responses API, item operations included, skip an interceptor that declares
  `anthropicMessages` and has no URL for their interface.
- Docs: `docs/dynamic-settings/interceptors.md`, section "Interceptors on the Anthropic Messages API", and the
  `interfaces` list of an interceptor.

## Verification

- `./gradlew :server:checkstyleMain :server:checkstyleTest`: pass.
- `./gradlew :server:test` with `MessagesInterceptorApiTest`, `DeploymentServiceTest`, `ChatCompletionsControllerTest`,
  `ResponseItemControllerTest`, `MessagesApiTest`, `MessagesSpendLimitApiTest`, `ResponsesInterceptorControllerTest`,
  `ResponsesControllerTest`, `RouterDecisionApiTest`, `DeploymentApiTest`: pass. `AliasApiTest`: passes except
  `chatCompletionToToolsetAliasAnswersAsForToolset`, which fails the same way on `development` without this change.
- With the route's interceptor dispatch switched off, the `MessagesInterceptorApiTest` tests of an interceptor that runs
  fail.
- `openspec validate anthropic-messages-interceptors --strict`: valid.

## Drift from design.md

- D3 first took the deployment from the interceptor's key alone, as `/openai/v1/chat/completions` does. An interceptor
  could then call no other deployment on this route, so a classifier call reached the deployment it guards. The body
  `model` now decides, as a path does on `/openai/deployments/{id}/...`; D3 records the change.
- D4 was added while applying: a chat completion through an interceptor declaring only `anthropicMessages` answered
  `500`.

## Not done

- `AliasApiTest.chatCompletionToToolsetAliasAnswersAsForToolset` fails on `development` on this machine; not
  investigated.
- No test covers a translated deployment with interceptors on both its Anthropic and chat completions interfaces.
- The full suite runs in CI.
