## MODIFIED Requirements

### Requirement: Router config entry
Core SHALL read `routers` in the dynamic config (files or the `platform` bucket) as a map of deployments keyed by
name, each accepting the common deployment fields (`baseUrl`, `interfaces`, `userRoles`, display and feature
fields, `defaults`, `defaultHeaders`, `overridePaths`, `forwardAuthToken`, `overrideName`) and SHALL reject, on load
and on a Configuration API write, one with a field of another kind (`upstreams`, `limits`) or with `interceptors`,
`endpoint` or `responsesEndpoint`.

#### Scenario: Router loads with interfaces
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `userRoles: ["analysts"]` and
  `interfaces: {"openaiChatCompletions": {}, "anthropicMessages": {}}`
- **THEN** the config loads and `r1` resolves as a deployment for `POST /openai/deployments/r1/chat/completions`

#### Scenario: Router with upstreams rejected
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router` and `upstreams: [{"endpoint": "http://x"}]`
- **THEN** the config is rejected

#### Scenario: Router with interceptors rejected
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `interfaces.openaiChatCompletions: {}` and
  `interceptors: ["i1"]`
- **THEN** the config is rejected with a message containing `A router declares no interceptors`

#### Scenario: Router with a legacy endpoint rejected
- **WHEN** the config declares `routers.r1` with `endpoint: http://router/chat` and `interfaces.openaiChatCompletions: {}`
- **THEN** the config is rejected with a message containing `A router declares interfaces, not endpoint`

#### Scenario: Router with upstreams rejected on write
- **WHEN** an admin sends `PUT /v1/routers/platform/r-bad` with `{"baseUrl": "http://router", "upstreams":
  [{"endpoint": "http://x"}]}`
- **THEN** Core answers `400` and writes nothing

#### Scenario: Blob router read back
- **WHEN** an admin sends `PUT /v1/routers/platform/r-blob` with `{"baseUrl": "http://router", "userRoles":
  ["analysts"], "interfaces": {"openaiChatCompletions": {}}}`
- **THEN** Core answers `200` `{"name": "r-blob"}` with an `ETag`, and `GET /v1/routers/platform/r-blob` answers
  `200` with those fields plus `name: "r-blob"` and `status: "valid"`

## ADDED Requirements

### Requirement: Router pricing
A router SHALL accept an optional `pricing` with the shape of a model's (`unit`, `prompt`, `completion`, `cacheRead`,
`cacheWrite`; each rate flat or a decision tree), SHALL leave it out of the stored JSON when unset, and SHALL reject,
on load and on a Configuration API write, a `pricing` that a model would be rejected for.

#### Scenario: Priced router loads
- **WHEN** the config declares `routers.r-priced` with `baseUrl: http://router`, `interfaces.openaiChatCompletions: {}`
  and `pricing: {"unit": "token", "prompt": "0.00001", "completion": "0.00003"}`
- **THEN** the config loads and `r-priced` resolves as a deployment

#### Scenario: Blob router price read back
- **WHEN** an admin sends `PUT /v1/routers/platform/r-priced` with `baseUrl`, `interfaces.openaiChatCompletions: {}`
  and `pricing: {"unit": "token", "prompt": "0.00001", "cacheRead": "0.000001"}`
- **THEN** Core answers `200`, and `GET /v1/routers/platform/r-priced` answers `200` with that `pricing`

#### Scenario: Unpriced router stored without the key
- **WHEN** an admin sends `PUT /v1/routers/platform/r-plain` with `baseUrl` and `interfaces.openaiChatCompletions: {}`
- **THEN** the stored blob has no `pricing` key

#### Scenario: Cache rate without token unit rejected on write
- **WHEN** an admin sends `PUT /v1/routers/platform/r-bad` with `baseUrl`, `interfaces.openaiChatCompletions: {}` and
  `pricing: {"unit": "char_without_whitespace", "prompt": "0.1", "cacheRead": "0.01"}`
- **THEN** Core answers `422` with a warning on `pricing` containing `require pricing.unit = "token"`, and
  `GET /v1/routers/platform/r-bad` answers `404`

#### Scenario: File router with a price a model may not have
- **WHEN** the config declares `routers.r-bad` with `baseUrl: http://router`, `interfaces.openaiChatCompletions: {}`
  and `pricing: {"unit": "char_without_whitespace", "cacheRead": "0.01"}`
- **THEN** the config is rejected with a message containing `Router 'r-bad'` and `require pricing.unit = "token"`

### Requirement: Router price in the listings
A router entry of `GET /v1/routers`, `GET /v1/routers/{id}`, `GET /v1/deployments` and `GET /v1/deployments/{id}`
SHALL carry `pricing` when the router declares one, in the shape a model entry has, and no `pricing` field otherwise.

#### Scenario: Router price listed
- **WHEN** `routers.r-priced` declares `pricing: {"unit": "token", "prompt": "0.00001", "completion": "0.00003"}`
  and a caller the router admits sends `GET /v1/routers/r-priced`, then `GET /v1/deployments/r-priced`
- **THEN** both answers are `200` with `pricing: {"unit": "token", "prompt": "0.00001", "completion": "0.00003"}`

#### Scenario: Router without a price
- **WHEN** `routers.r2` declares no `pricing` and a caller sends `GET /v1/routers/r2`
- **THEN** the answer is `200` and has no `pricing` field

### Requirement: Router pricing not charged
Core SHALL NOT use a router's `pricing` to cost or charge anything. Analytics rows, token-stats spans, cost limits,
budgets and the client's `statistics` SHALL be what they are for the same router without `pricing`: a call through
the router costs what the deployments under it cost.

#### Scenario: Decided request
- **WHEN** `routers.r-priced` declares `mode: decision` and `pricing: {"unit": "token", "prompt": "1", "completion":
  "1"}`, answers `{"candidates": ["gpt-4"]}`, and `gpt-4` serves with a priced usage
- **THEN** the router row's `token_usage.price` equals the `gpt-4` row's `token_usage.price`, and the router row has
  no `deployment_price`

#### Scenario: Proxied request
- **WHEN** `routers.r-priced-proxy` declares `pricing: {"unit": "token", "prompt": "1", "completion": "1"}` and no
  `mode`, and answers a client's chat completion by calling `gpt-4` back with its per-request key
- **THEN** the `r-priced-proxy` row's `token_usage.price` equals the `gpt-4` row's `token_usage.price`, and the
  `r-priced-proxy` row has no `deployment_price`
