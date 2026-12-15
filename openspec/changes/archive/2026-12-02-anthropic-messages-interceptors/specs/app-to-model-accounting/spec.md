## ADDED Requirements

### Requirement: Interceptor call back on the Anthropic Messages route
On `POST /anthropic/v1/messages`, a call made with an interceptor's key SHALL go on along the chain when its body
`model` names the key's `initialDeployment`: to the next interceptor that runs on the route, and after the last to that
deployment. A call whose body `model` names another deployment SHALL be a call to that deployment.

#### Scenario: Next interceptor on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1", "i2"]`, both declare `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received (`interceptorIndex: 0`) and body `model: m`
- **THEN** Core forwards to `i2` with a key carrying `interceptorIndex: 1`, `interceptors: ["i1", "i2"]` and
  `initialDeployment: "m"`

#### Scenario: Interceptor calling another deployment on the Anthropic Messages route
- **WHEN** deployment `m` has interceptors `["i1"]`, `i1` declares `interfaces.anthropicMessages`, and `i1` sends
  `POST /anthropic/v1/messages` with the key it received and body `model: guard`
- **THEN** Core forwards the request to `guard`'s origin, and `m`'s origin receives nothing from that call
