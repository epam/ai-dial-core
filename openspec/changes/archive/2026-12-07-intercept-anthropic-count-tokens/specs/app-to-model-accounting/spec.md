## MODIFIED Requirements

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages` and its `count_tokens`, a call made with an interceptor's key SHALL go on along the
key's chain, on the path the call names, when its `initialDeploymentApi` is `anthropicMessages` and the body `model`
names its `initialDeployment`: to the key's next interceptor, and after the last to that deployment. This SHALL hold
whichever of the two paths the key was made on. A call whose body `model` names another deployment SHALL be a call to
that deployment.

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, and `i1` sends `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call

#### Scenario: Router candidate after a global interceptor
- **WHEN** the config declares `globalInterceptors: ["g"]`, router `r` chooses `m`, `m` has `interceptors: ["i2"]`,
  `g` and `i2` declare pass-through `interfaces.anthropicMessages` with a URL, each interceptor calls Core back with
  the body it received, and a client sends `POST /anthropic/v1/messages` with body `model: r`
- **THEN** the request reaches `g`, then `i2`, then `m`'s origin, each once

#### Scenario: Token counting goes on along the chain
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, each calls Core back on the path it received with the key and the body it received, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** `i1`, then `i2`, then `m`'s origin receive `POST .../anthropic/v1/messages/count_tokens`, each once, and the
  client gets `m`'s count

#### Scenario: Router candidate on token counting
- **WHEN** the config declares `globalInterceptors: ["g"]`, router `r` chooses `m`, `m` has `interceptors: ["i2"]`,
  `g` and `i2` declare pass-through `interfaces.anthropicMessages` with a URL, each interceptor calls Core back on the
  path it received with the body it received, and a client sends `POST /anthropic/v1/messages/count_tokens` with body
  `model: r`
- **THEN** `g`, then `i2`, then `m`'s origin receive `POST .../anthropic/v1/messages/count_tokens`, each once

#### Scenario: Key made on messages goes on along the chain on token counting
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, a client sends `POST /anthropic/v1/messages` with body `model: m`, and `i1` sends
  `POST /anthropic/v1/messages/count_tokens` with the key it received and body `model: m`
- **THEN** `i2` receives `POST .../anthropic/v1/messages/count_tokens` with a key carrying `interceptorIndex: 1`

### Requirement: Key of another chain on the Anthropic Messages route
On `POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens`, when an interceptor key's
`initialDeploymentApi` is not `anthropicMessages`, Core SHALL treat the call as a call to the deployment its body
`model` names: it SHALL start that deployment's Anthropic chain at the first interceptor, or call the deployment when
the list is empty. The key SHALL still supply the caller's permissions and accounting identity.

#### Scenario: Chat key with remaining interceptors and no Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and no Anthropic interceptors, and `chat-a` calls
  `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** Core calls `m`'s Anthropic origin, and neither chat interceptor receives an Anthropic request

#### Scenario: Chat key with remaining interceptors and a different Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-a`
  calls `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** the call runs `messages-a`, then `messages-b`, then `m`'s Anthropic origin, each once

#### Scenario: Last chat interceptor key starts the Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-b`
  calls `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** the call starts at `messages-a`, then runs `messages-b`, then `m`'s Anthropic origin, each once

#### Scenario: Last chat interceptor key with no Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and no Anthropic interceptors, and `chat-b` calls
  `POST /anthropic/v1/messages` with its key and body `model: m`
- **THEN** Core calls `m`'s Anthropic origin once and starts no interceptor chain

#### Scenario: Chat key on token counting starts the Anthropic chain
- **WHEN** `m` selects `["chat-a", "chat-b"]` for chat and `["messages-a", "messages-b"]` for Anthropic, and `chat-a`
  calls `POST /anthropic/v1/messages/count_tokens` with its key and body `model: m`
- **THEN** the call runs `messages-a`, then `messages-b`, then `m`'s origin on `/anthropic/v1/messages/count_tokens`,
  each once

### Requirement: Deployment closed to per-request keys
Core SHALL answer `403` `Deployment <id> is not accessible by <sourceDeployment>` to a deployments-POST,
`/openai/v1/chat/completions`, `/openai/v1/responses`, `/anthropic/v1/messages` or
`/anthropic/v1/messages/count_tokens` request with a per-request key for a deployment whose features resolved for the
interface have `accessibleByPerRequestKey: false`. The last interceptor's call and a translator's call back carry such
a key, so they are refused; an alias's target pass is not.

#### Scenario: Application call refused
- **WHEN** `gpt-4` declares `features.accessibleByPerRequestKey: false` and `app` calls it with its key
- **THEN** Core answers `403` with body `Deployment gpt-4 is not accessible by app`

#### Scenario: Alias call accepted
- **WHEN** `gpt-4` declares `features.accessibleByPerRequestKey: false` and a caller calls an alias that targets it
- **THEN** Core answers `200` with the model's answer

#### Scenario: Token counting behind an interceptor refused
- **WHEN** model `m` declares `features.accessibleByPerRequestKey: false` and `interceptors: ["i1"]`, `i1` serves
  `anthropicMessages` and calls Core back on the path it received with its key, and a client sends
  `POST /anthropic/v1/messages/count_tokens` with body `model: m`
- **THEN** Core answers `i1`'s call back `403` `Deployment m is not accessible by i1`, and `m`'s origin receives
  nothing
