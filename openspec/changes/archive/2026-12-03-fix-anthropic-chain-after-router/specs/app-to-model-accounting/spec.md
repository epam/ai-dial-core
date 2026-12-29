## MODIFIED Requirements

### Requirement: Interceptor state in the key
When Core forwards to an interceptor, the key it mints SHALL carry the deployment's interceptor list as
`interceptors`, the position of the called interceptor as `interceptorIndex`, the deployment the client called as
`initialDeployment` and the interface Core calls the interceptor on as `initialDeploymentApi`, so the interceptor's
call to `POST /openai/deployments/interceptor/...` reaches the next interceptor and, after the last, the initial
deployment.

#### Scenario: Next interceptor
- **WHEN** deployment `m` has interceptors `["i1", "i2"]` and `i1` sends
  `POST /openai/deployments/interceptor/chat/completions` with the key it received (`interceptorIndex: 0`)
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages`, a call made with an interceptor's key SHALL go on along the key's chain when its
`initialDeploymentApi` is `anthropicMessages` and the body `model` names its `initialDeployment`: to the key's next
interceptor, and after the last to that deployment. A call whose body `model` names another deployment SHALL be a call
to that deployment.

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

### Requirement: Key of another chain on the Anthropic Messages route
When an interceptor key's `initialDeploymentApi` is not `anthropicMessages`, Core SHALL treat the call as a call to
the deployment its body `model` names: it SHALL start that deployment's Anthropic chain at the first interceptor, or
call the deployment when the list is empty. The key SHALL still supply the caller's permissions and accounting
identity.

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
