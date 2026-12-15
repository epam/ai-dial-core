## MODIFIED Requirements

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages`, a call made with an interceptor's key SHALL go on along the chain when its body
`model` names the key's `initialDeployment` and the key's ordered interceptor list equals the called deployment's
Anthropic interceptor list: to the next interceptor, and after the last to that deployment. A call whose body
`model` names another deployment SHALL be a call to that deployment.

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, and `i1` sends `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call

## ADDED Requirements

### Requirement: Key of another chain on the Anthropic Messages route
When an interceptor key's ordered list differs from the called deployment's Anthropic interceptor list, Core SHALL
treat the call as a call to the deployment its body `model` names: it SHALL start that deployment's Anthropic chain
at the first interceptor, or call the deployment when the list is empty. The key SHALL still supply the caller's
permissions and accounting identity.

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

### Requirement: Decoded chain target on the Anthropic Messages route
Core SHALL store the target deployment of an Anthropic interceptor chain in decoded form, so the chain of an
application whose URL has escaped characters goes on along the chain like any other.

#### Scenario: Escaped application target continues the chain
- **WHEN** application `applications/public/guarded app`, stored under an escaped URL, has Anthropic interceptors
  `["i1", "i2"]`, and the client calls it directly or a router selects it
- **THEN** both interceptors receive `X-DIAL-DEPLOYMENT-ID: applications/public/guarded app`, their keys store that
  decoded `initialDeployment`, and forwarding callbacks reach `i1`, `i2` and the application once each
