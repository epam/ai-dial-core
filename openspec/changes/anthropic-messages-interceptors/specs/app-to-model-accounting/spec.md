## MODIFIED Requirements

### Requirement: Interceptor state in the key
When Core forwards to an interceptor, the key it mints SHALL carry the deployment's interceptor list as
`interceptors`, the position of the called interceptor as `interceptorIndex` and the deployment the client called as
`initialDeployment`, so the interceptor's call to `POST /openai/deployments/interceptor/...`, or to
`POST /anthropic/v1/messages` with a body `model` naming the initial deployment, reaches the next interceptor and,
after the last, the initial deployment. On the Anthropic Messages route the list holds only the interceptors that run
there, and a call with such a key whose body `model` names another deployment SHALL be a call to that deployment.

#### Scenario: Next interceptor
- **WHEN** deployment `m` has interceptors `["i1", "i2"]` and `i1` sends
  `POST /openai/deployments/interceptor/chat/completions` with the key it received (`interceptorIndex: 0`)
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call
