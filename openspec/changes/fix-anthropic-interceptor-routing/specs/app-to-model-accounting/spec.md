## MODIFIED Requirements

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages`, a call made with an interceptor's key SHALL go on along the chain only when its body
`model` names the key's `initialDeployment` and the key's ordered interceptor list equals the called deployment's
eligible Anthropic interceptor list: to the next interceptor, and after the last to that deployment. Otherwise Core
SHALL process the request as a normal call to the deployment named by `model`, starting its eligible Anthropic chain
at the first interceptor or calling the deployment when that list is empty. Core SHALL retain the incoming key's
caller permissions and accounting identity. Anthropic chain targets SHALL be stored in decoded form so escaped
application names continue the same chain.

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare pass-through `interfaces.anthropicMessages`
  with a URL, and `i1` sends `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call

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

#### Scenario: Escaped application target continues the chain
- **WHEN** application `applications/public/guarded app`, stored under an escaped URL, has Anthropic interceptors
  `["i1", "i2"]`, and the client calls it directly or a router selects it
- **THEN** both interceptors receive `X-DIAL-DEPLOYMENT-ID: applications/public/guarded app`, their keys store that
  decoded `initialDeployment`, and forwarding callbacks reach `i1`, `i2` and the application once each
