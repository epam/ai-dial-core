# Design

## Context

`POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens` share one dispatch: parse the body,
resolve the deployment from its `model`, ask the router when it is one, then forward to the origin. Today only
`/anthropic/v1/messages` runs interceptors in that dispatch. It sends the request to the first interceptor that serves
`anthropicMessages`, with a per-request key holding the chain. The interceptor calls Core back on the same path, and
the body's `model` decides whether the call goes on along the chain. On `count_tokens` the switch is off, so the
request goes straight to the origin and an interceptor's key is read only for permissions and accounting. The
interceptor pass already builds its URL from the ingress path and picks `postAnthropicMessagesCountTokens` for a
path ending in `/count_tokens`.

After the change, `count_tokens` takes the same steps as `/anthropic/v1/messages`:

```mermaid
sequenceDiagram
    participant C as Client
    participant Core
    participant I as Interceptor i1
    participant O as Origin of m
    C->>Core: POST /anthropic/v1/messages/count_tokens (model m)
    Core->>I: POST i1 url + /anthropic/v1/messages/count_tokens, key with chain [i1]
    I->>Core: POST /anthropic/v1/messages/count_tokens with that key
    Core->>O: POST m url + /anthropic/v1/messages/count_tokens
    O-->>Core: count
    Core-->>I: count
    I-->>Core: count, possibly changed
    Core-->>C: count
```

## Decisions

### D1. Every interceptor that serves `anthropicMessages` runs on `count_tokens`; there is no per-interceptor switch
The `anthropicMessages` interface covers both paths: a deployment that declares it serves both. An interceptor that
declares it stands in front of such a deployment, and a guard that sees only one path lets content reach the provider
through the other. #2431 is unreleased, so no deployed interceptor depends on the skip. An interceptor that has no
work to do on a count can send it on unchanged.

**Rejected: a new boolean on the interceptor to opt into `count_tokens`** - one more config field, and a guard that
forgets to set it leaks without anyone noticing, which is the gap this change closes.
**Rejected: opt in by declaring `overridePaths.postAnthropicMessagesCountTokens`** - it turns a routing field into a
switch, and an interceptor that serves the default path would have to declare that path to be called.
**Rejected: keep D5 of 2026-12-02-anthropic-messages-interceptors** - the prompt keeps reaching the provider on every
count without passing the guard.

### D2. The chain belongs to the interface, not the path: a key made on one path goes on along the chain on the other
The key records the chain's interface (`initialDeploymentApi`), not its path, and both paths share it. An interceptor
that counts the tokens of the request it guards, with its own key, gets a count that passes the guards behind it, as
the request it sends on will. Nothing needs a new key field.

**Rejected: store the path in the key and start the chain over on the other path** - a new key field, and the count
would run the calling interceptor again: it would receive its own request back.
**Rejected: send a call on the other path straight to the deployment** - the count would skip the guards behind the
caller and differ from what the request it sends on meets.

### D3. A count leaves out the message fields Anthropic's token count does not take; every other default reaches it
Once an interceptor's `defaults` reach a count, a guard that defaults `max_tokens` or `temperature` would make the
provider refuse every count. The deployment's own `defaults` already reach a count today, with the same problem. Core
leaves out the fields the Anthropic API reference lists for a message and not for the token count, from both. Any
other default is still added, an upstream-specific one included, so the count matches what the message sends.

**Rejected: add only the fields the token count takes** - an upstream-specific default, which the count of that
upstream may need, would be dropped, and the list would need a new entry for each beta field Anthropic adds.
**Rejected: add no defaults to a count** - a guard's `system` default would be counted on the message and not on the
count, so the two drift apart, which is the second gap this change closes.
**Rejected: a separate `defaults` for counts** - a new config field for what a fixed list covers.

## Differences from today

| What | Today | After | Requirement |
|------|-------|-------|-------------|
| `count_tokens` for a deployment with an interceptor that serves `anthropicMessages` | sent to the origin | sent to the interceptor first, at its URL + `/anthropic/v1/messages/count_tokens` | Interceptors on Anthropic messages and token counting |
| The same with a plugin interceptor | sent to the origin | the plugin receives `POST /anthropic/v1/messages/count_tokens` | Interceptor plugin on every route that runs interceptors |
| An interceptor's `overridePaths.postAnthropicMessagesCountTokens` | accepted, never used | the path of its count request | Interceptors on Anthropic messages and token counting |
| `defaults` and `defaultHeaders` on a count body | the deployment's, applied at the origin pass | the first interceptor's `anthropicMessages` ones, then the deployment's, applied at the first interceptor pass, as on `/anthropic/v1/messages` | Interceptors on Anthropic messages and token counting |
| The count's analytics row | `execution_path` `["m"]` | `["i1", "m"]` | One analytics row per Core pass |
| A model with `accessibleByPerRequestKey: false` behind an Anthropic interceptor | the count answers `200` | the interceptor's call back is refused `403`, as on `/anthropic/v1/messages` | Deployment closed to per-request keys |
| Skipped interceptors | nothing logged on a count | an INFO line for each one on every count, for example a chat-only global interceptor | Skipped interceptors are logged |
| Router candidate failing on a count after its interceptors took the request | the next candidate is tried | no fallback | Candidate walk (router-deployment) |
| `count_tokens` with an Anthropic interceptor's key and body `model` naming the chain's deployment | the origin, the rest of the chain skipped | the key's next interceptor, or the origin after the last | Interceptor call back on the Anthropic Messages route |
| `count_tokens` with a chat or Responses interceptor's key | the origin | the deployment's Anthropic chain from its first interceptor | Key of another chain on the Anthropic Messages route |
| `count_tokens` for a router whose candidate has Anthropic interceptors | the candidate's origin | the candidate's interceptors that did not run in front of the router, then its origin | Interceptor call back on the Anthropic Messages route |
| A generation default (`max_tokens`, `temperature`, ...) in the deployment's `anthropicMessages.defaults`, on a count body | added | left out; every other default is added as before | Defaults on a token count |

## Effect per request

| | Today | After |
|---|---|---|
| `count_tokens`, deployment with `n` Anthropic interceptors | one pass. It parses and serializes the body once. In Redis: the token-stats span update (a locked GET and SET), the per-request key's SET, and its DEL when the pass ends | `n + 1` passes, as on `/anthropic/v1/messages`. Each interceptor pass adds two parses of the whole body (its own and the call back's), and one serialization only when its chain changed the body. It also adds a span update, a key SET (with a GET of the caller's key when that key is per-request), a key DEL, and the call back's key GET. For a private application it adds an access check (`AutoShareDeploymentFn`) |
| `count_tokens`, deployment with no Anthropic interceptors | one pass | the same pass, plus resolving the chain from the in-memory config |
| Every other route | | unchanged |

The integration tests count the requests the mock origin and interceptors receive, which measures the passes. The Redis
round trips and parses per pass are read from the code (Code map).

## Risks / Trade-offs

- [An interceptor that serves `anthropicMessages` answers only `/anthropic/v1/messages`] → its count requests fail with
  what it answers, which Claude Code sees. The interceptor docs will say (task 1.6) that an Anthropic interceptor
  serves both paths, and that one with nothing to check on a count sends it on unchanged.
- [Each count now costs a round trip per interceptor, and Claude Code counts often] → this is the cost of guarding the
  count. An interceptor keeps it small by sending counts on at once.
- [An interceptor's `anthropicMessages.defaults` now reach count bodies; a field the provider's count endpoint does not
  accept would fail every count] → on a count Core leaves out the message fields the Anthropic API reference lists for
  a message and not for the token count, such as `max_tokens`, from the interceptor's defaults and the deployment's
  alike. Any other default reaches the count as before, an upstream-specific one included.

## Migration Plan

None for released config: #2431 is in no release. An Anthropic interceptor written against development must answer
`POST <base_url>/anthropic/v1/messages/count_tokens`, at least by calling Core back on that path with its key and the
body it received.

## Code map

- `MessagesBaseController.java:isIntercepted`: the switch, `false` here and `true` in `MessagesController.java`.
  Remove it and the conditions it guards in `MessagesBaseController.java:dispatch`, `serveCandidate` and
  `setupDeployment`, so both routes take the interceptor branches.
- `MessagesBaseController.java:isChainContinuation`: compares the key's `initialDeploymentApi` with
  `anthropicMessages`, not the path (D2); unchanged. On a continuation `BaseDeploymentPostController.java:resolveInterceptors`
  returns the key's interceptor list, so after the last interceptor the origin row of a router's candidate finds its
  parent.
- `AnalyticsLogContext.java:getParentDeployment`: matches that list against the end of `execution_path` to find the
  origin row's `parent_deployment`.
- `MessagesBaseController.java:handleInterceptor` → `MessagesInterceptorController.java`: `buildUri` from
  `DeploymentEndpointUtil.java:resolveRequestUri` with the ingress path, whose `findRequestPathMapping` already picks
  `POST_ANTHROPIC_MESSAGES_COUNT_TOKENS`. Unchanged.
- `ApplyDefaultDeploymentSettingsFn.java:apply`, `shouldApply`: the interceptor's defaults and headers, and the
  deployment's, applied at the first interceptor pass and skipped at the origin pass. `applyDefaults` leaves the
  generation fields out of a count body (D3).
- `BaseInterceptorController.java:handleRequestBody`, `handleProxyResponse`: mints the key, sends, and relays the
  answer as it streams; a plugin interceptor through `DeploymentEndpointUtil.java:resolvePlugin`. Unchanged.
- `VertxHostDelegate.java:call`: a plugin's call back on `count_tokens` is not one of its create routes, so it goes to
  Core as a plain request with its bytes ("Core's API through the host"). Unchanged.
- `ApiKeyData.java:pathOf`: the row's `execution_path`, which now holds the interceptors.
- `RouterDecisionFlow.java:handOffToInterceptors`: a chosen candidate's chain, already called from `serveCandidate`;
  it closes the decision, which ends fallback.
- `BaseDeploymentPostController.java:resolveInterceptors`, `DeploymentService.java:getInterceptors`: the chain for
  `anthropicMessages`.
- `MessagesCountTokensController.java:processResponse`: no limits, one analytics row. Unchanged. Javadoc that calls
  the route not intercepted: `MessagesBaseController.java:dispatch` ("only when the key's chain runs on this route")
  and the `MessagesInterceptorController` class ("The pass of POST /anthropic/v1/messages"). The
  `MessagesCountTokensController` class and `MessagesBaseController.java:buildEnhancementFunctions` say nothing about
  interceptors; their Javadoc now names the interceptors and the deployment's pass.
- Tests: `MessagesInterceptorApiTest.java:countTokensIsNotIntercepted` (becomes the intercepted case).
  `MessagesInterceptorApiTest.java:mapInterceptor` maps only `/<name>/anthropic/v1/messages`, calls Core back there,
  and marks the answer by rewriting `"stop_reason"`, which a count body lacks; it needs the count path and a marker that
  fits a count. `MessagesInterceptorApiTest.java:routerCandidateRunsOnlyTheInterceptorsTheRouterDidNotRun` is the
  model for the router case. `InterceptorPluginApiTest.java:testTokenCountingNotInterceptedByThePlugin` becomes the
  plugin case. `InterceptorPluginApiTest.java:answerAsOrigin` already answers `count_tokens`. Config:
  `server/src/test/resources/dial-config/messages-interceptors.json`. `ResourceBaseTest.java` takes the one `readKey`
  (a stored per-request key), in place of the private copies in `AliasApiTest`, `AliasPublicApiTest`,
  `DelegatedLinkApiTest` and `RouterDecisionApiTest`.
- Docs: `docs/dynamic-settings/interceptors.md`, "Interceptors on the Anthropic Messages API", the `overridePaths`
  keys for interceptors and the plugin section's list of call-back paths; `docs/dynamic-settings/models.md`, the
  `anthropicMessages.defaults` paragraph; the `@ApiResponse` of `MessagesCountTokensController.java`, which generates
  the count_tokens entry of `docs/open_api_core.yaml`.
