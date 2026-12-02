# Spec Delta

## ADDED Requirements

### Requirement: Granted candidates
A router grants a deployment when its `resourceDependencies` holds a delegated link to it (see Delegated links of a
router). For a candidate the router grants Core SHALL NOT check whether the caller may call it: neither its
`userRoles`, nor what an alias without `userRoles` takes from its target, nor `features.accessibleByPerRequestKey`,
whoever called the router and whatever made the router choose it. A candidate the router does not grant SHALL be
checked as before.

#### Scenario: Hidden model served
- **WHEN** `routers.r-grant` declares `mode: decision` and `resourceDependencies: [{"kind": "dial.resourceLink",
  "linkId": "l1", "target": {"url": "models/platform/hidden-model"}, "delegate": true, "access": ["read"]}]`,
  `hidden-model` has `userRoles: []`, the router answers `{"candidates": ["hidden-model"]}`, and a caller who may call
  `r-grant` sends `POST /openai/deployments/r-grant/chat/completions`
- **THEN** `hidden-model` serves the request, and the same caller gets `403` from `hidden-model` directly

#### Scenario: Model named in the body
- **WHEN** the same caller sends `POST /openai/v1/chat/completions` with `"model": "r-grant"`
- **THEN** `hidden-model` serves the request

#### Scenario: Embeddings
- **WHEN** `r-grant` serves `openaiEmbeddings` and grants `hidden-embed`, an embedding model with `userRoles: []`, the
  router answers `{"candidates": ["hidden-embed"]}`, and the caller sends `POST /openai/deployments/r-grant/embeddings`
- **THEN** `hidden-embed` serves the request

#### Scenario: Fallback past a granted candidate
- **WHEN** `r-grant` answers `{"candidates": ["hidden-model", "private-model"]}`, the upstream of `hidden-model`
  answers `503`, and the caller's roles do not admit `private-model`, which the router does not grant
- **THEN** nothing is sent to `private-model`: it is skipped with reason `forbidden`

#### Scenario: Granted alias without userRoles
- **WHEN** `r-grant` has a delegated link to `aliases/platform/open-as-target`, an alias without `userRoles` that
  targets `hidden-model`, and answers `{"candidates": ["open-as-target"]}`
- **THEN** `hidden-model` serves the request, and the same caller gets `403` from `open-as-target` directly

#### Scenario: Candidate the router does not grant
- **WHEN** `r-grant` answers `{"candidates": ["private-model"]}`, it has no delegated link to `private-model` and the
  caller's roles do not admit it
- **THEN** the candidate is skipped with reason `forbidden`, as for a router without delegated links

#### Scenario: Hidden alias over a hidden model
- **WHEN** `r-grant` has a delegated link to `aliases/platform/hidden-alias`, which has `userRoles: []` and targets
  `hidden-model`, and answers `{"candidates": ["hidden-alias"]}`
- **THEN** `hidden-model` serves the request, the key it receives has `executionPath`
  `["r-grant", "hidden-alias", "hidden-model"]`, and the same caller gets `403` from `hidden-alias` directly

#### Scenario: Stored alias
- **WHEN** `r-grant` has a delegated link to `aliases/public/hidden-v1`, a stored alias with `userRoles: []` that
  targets `hidden-model`, and answers `{"candidates": ["aliases/public/hidden-v1"]}`
- **THEN** `hidden-model` serves the request, and the same caller gets `403` from `aliases/public/hidden-v1` directly

#### Scenario: Only the first name of a chain is open
- **WHEN** the alias `front` with `userRoles: ["default-user"]` targets `routers/r-hidden`, `r-hidden` has
  `userRoles: []` and a delegated link to `aliases/platform/hidden-alias` and answers
  `{"candidates": ["hidden-alias"]}`, and a caller with `default-user` sends a chat completion to `front`
- **THEN** the answer is `200` with the answer of `hidden-model`, the key the model receives has `executionPath`
  `["front", "r-hidden", "hidden-alias", "hidden-model"]`, and the same caller gets `403` from `r-hidden`,
  `hidden-alias` and `hidden-model` directly

#### Scenario: Candidate closed to per-request keys
- **WHEN** `closed-model` declares `features.accessibleByPerRequestKey: false`, `r-hidden` grants it and answers
  `{"candidates": ["closed-model"]}`, and a caller sends a chat completion to `front`
- **THEN** `closed-model` serves the request

#### Scenario: Choice the caller steered
- **WHEN** `r-hidden` grants `hidden-model` and `hidden-b`, and answers `{"candidates": ["hidden-b"]}` to a decide
  request that carries `X-Pick: b`, a header the caller sent to `front`
- **THEN** `hidden-b` serves the request: Core does not ask why the router chose a candidate it grants

#### Scenario: Token count through the chain
- **WHEN** a client sends `POST /anthropic/v1/messages/count_tokens` with `"model": "front"`, and `r-hidden` grants and
  chooses `hidden-alias`, whose target serves the Messages interface
- **THEN** the answer is `200` with the count of the target's origin

### Requirement: Delegated links of a router
A router MAY declare `resourceDependencies` (`resource_dependencies`): entries of the resource-dependencies shape
with `delegate: true`, `read` as the only access, no `required`, and as `target.url` the encoded url of a config
deployment (`<models|applications|routers|aliases>/platform/<name>`) or a stored alias (`aliases/public/<name>`).
Core SHALL reject, with `Invalid resource dependencies`, a router with another entry or over 100 entries, and SHALL
NOT check that a target exists.

#### Scenario: Entry that is not a delegated link
- **WHEN** the config declares `routers.r1` with `mode: decision` and an entry of `resourceDependencies` without
  `delegate`, with `delegate: false`, with `access: ["read", "write"]`, with `required: true`, without `linkId`, with
  a `linkId` another entry has, with a `kind` other than `dial.resourceLink`, or a `null` entry, or with 101
  delegated links
- **THEN** each config is rejected with a message containing `Invalid resource dependencies`

#### Scenario: Target a router may not link
- **WHEN** an entry targets `toolsets/platform/search`, `applications/public/app`, `aliases/platform/` or
  `files/public/f`
- **THEN** each config is rejected with a message containing `Invalid resource dependencies`

#### Scenario: Link of a decision router to a router
- **WHEN** the config declares `routers.r1` with `mode: decision` and a delegated link to `routers/platform/r2`, and
  `r1` answers `{"candidates": ["r2"]}`
- **THEN** the config loads, and Core answers `502` and sends nothing to `r2`, as without the link

#### Scenario: Unknown target accepted
- **WHEN** an entry targets `models/platform/no-such-model`
- **THEN** the config loads

#### Scenario: Links of a proxy router
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, a delegated link and no `mode`
- **THEN** the config loads

#### Scenario: Platform router
- **WHEN** an admin sends `PUT /v1/routers/platform/r-plt` with `mode: decision` and `resource_dependencies` that hold
  a delegated link to `models/platform/hidden-model`
- **THEN** Core answers `200`, `GET /v1/routers/platform/r-plt` returns the entry, and `r-plt` grants `hidden-model`
  on the next call

### Requirement: Delegated links of a proxy router
The delegated links of a router in proxy mode SHALL grant the calls the router makes back to Core with the
per-request key it received, as resource-dependencies "Call through a delegated link" states. The links of a router
in decision mode SHALL grant its candidates only: no key Core issued to that router SHALL get anything from them.

#### Scenario: Proxy router calls a hidden model
- **WHEN** `r-proxy` is a router in proxy mode with a delegated link to `models/platform/hidden-model`, a caller who
  may call `r-proxy` sends it a chat completion, and `r-proxy` sends
  `POST /openai/deployments/hidden-model/chat/completions` with the key it received
- **THEN** that call answers `200`, and the same caller gets `403` from `hidden-model` directly

#### Scenario: Proxy router calls a deployment it has no link to
- **WHEN** `r-proxy` calls `private-model`, which it has no link to and the caller's roles do not admit, with the key
  it received
- **THEN** that call answers `403`, as today

### Requirement: Grant of a candidate in the per-request key
The per-request key Core sends to a granted candidate's origin, or to its interceptors, SHALL hold the right to call
the candidate as the key of an alias's target holds it, `READ` on its url in `perRequestSharedResources`, and SHALL
name no alias. The grant SHALL go on to calls back for the candidate and to no other deployment. A granted alias's
key for its target pass SHALL hold the target's grant and the alias's name. A decide request key SHALL hold no
candidate's grant.

#### Scenario: Grant in the key of a granted model
- **WHEN** `r-grant` grants and chooses the config model `hidden-model`
- **THEN** the per-request key the model's origin receives has `perRequestSharedResources`
  `{"models/platform/hidden-model": {"permissions": ["READ"]}}`

#### Scenario: Granted candidate of a router behind an alias
- **WHEN** `front` targets `routers/r-hidden`, and `r-hidden` grants and chooses `hidden-model`
- **THEN** the per-request key `hidden-model` receives has `READ` on `models/platform/hidden-model`, `rootDeployment`
  `front` and no `aliasName`

#### Scenario: Interceptor in front of a granted candidate
- **WHEN** `hidden-int` has `userRoles: []` and `interceptors: ["i2"]`, and a router grants and chooses it
- **THEN** the call `i2` makes back to Core is accepted and the client's answer is `200`

#### Scenario: Translator call back of a granted candidate
- **WHEN** `hidden-translated` has `userRoles: []` and serves `anthropicMessages` through a translator, and `r-grant`
  grants and chooses it for a `POST /anthropic/v1/messages` request
- **THEN** the call the translator makes back to Core for `hidden-translated` is accepted and the client's answer is
  `200`

#### Scenario: Key handed on by a granted candidate
- **WHEN** `r-grant` grants the application `relay-app` and `hidden-model` and chooses `relay-app`, and `relay-app`
  calls `hidden-model` with its per-request key
- **THEN** that call answers `403`

#### Scenario: Fallback to a candidate the router does not grant
- **WHEN** `r-grant` answers `{"candidates": ["hidden-model", "gpt-4"]}`, the upstream of `hidden-model` answers
  `503`, and the caller may call `gpt-4`, which the router does not grant
- **THEN** `gpt-4` serves the request, and the per-request key it receives holds no `READ` on a deployment's url

#### Scenario: Decide request key holds no candidate's grant
- **WHEN** the router, on receiving the decide request, or a second one after a granted candidate failed, calls
  `hidden-model`, which it grants, with the decide request's `API-KEY`, and the caller's roles do not admit
  `hidden-model`
- **THEN** Core answers that call `403`

### Requirement: Limits of a granted candidate
A granted candidate's limits SHALL be those resource-dependencies "Limits of a granted deployment" states: by its
own `userRoles` when they admit the caller, and otherwise by the `userRoles` of the deployment the client called in
the request that started the chain. The target of a granted alias that does not admit the caller SHALL take the
same roles.

#### Scenario: Roles of the alias the client called
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `hidden-model` that is used up, `front`, which admits `default-user` only, and `front-both`, which admits both roles,
  target `routers/r-hidden`, and `r-hidden` grants and chooses `hidden-model`
- **THEN** a call of `front` answers `200` and a call of `front-both` answers `429`

#### Scenario: Target of a granted alias
- **WHEN** the same caller calls `front` and `front-both`, and `r-hidden` grants and chooses `hidden-alias`, which
  has `userRoles: []` and targets `hidden-model`
- **THEN** the call of `front` answers `200` and the call of `front-both` answers `429`, and the key `hidden-model`
  receives has `rootDeployment` `front` or `front-both`, the alias that was called

#### Scenario: Router without userRoles called directly
- **WHEN** the same caller calls `r-grant`, which has no `userRoles`, directly, and `r-grant` grants and chooses
  `hidden-model`, which has `userRoles: []`
- **THEN** the answer is `429`: the limit of `limited-user` counts, as all the caller's roles do

#### Scenario: Router with userRoles called directly
- **WHEN** the same caller calls `r-default`, a router that admits `default-user` only, directly, and `r-default`
  grants and chooses `hidden-model`
- **THEN** the answer is `200`: the roles are those `r-default` admits

#### Scenario: Alias without userRoles in front of the router
- **WHEN** `plain-front`, which has no `userRoles`, targets `routers/r-grant`, which has none either, the same caller
  calls it, and `r-grant` grants and chooses `hidden-alias`, which targets `hidden-model`
- **THEN** the answer is `429`: all the caller's roles count

#### Scenario: Model behind an alias without userRoles
- **WHEN** the same caller calls `plain-front`, and `r-grant` grants and chooses `hidden-model`
- **THEN** the answer is `429`

#### Scenario: Router called by an application behind an alias
- **WHEN** `relay-alias`, which admits `default-user` only, targets the application `relay-app`, the same caller calls
  `relay-alias`, `relay-app` calls `r-grant` with its per-request key, and `r-grant` grants and chooses `hidden-model`
- **THEN** that call answers `200`: the roles are those of `relay-alias`, the name the client called

#### Scenario: Alias called by an application the client called directly
- **WHEN** the same caller calls `relay-app`, which has no `userRoles`, directly, `relay-app` calls `front` with its
  per-request key, and `r-hidden` grants and chooses `hidden-model`
- **THEN** that call answers `429`: the roles are those of `relay-app`, the name the client called, not those of
  `front`

### Requirement: Stored response of a granted candidate
Core SHALL serve a request for a stored response (read, cancel, delete) that a granted candidate created in the
router's pass when a call of the alias or router it was created through would pass for that request, by the
caller's roles or a delegated link, and the router still grants the candidate. It SHALL NOT open a response created
behind the candidate's own interceptors. A request it does not open SHALL be checked as before, and the response's
other rules SHALL apply unchanged.

#### Scenario: Response of a candidate the router does not grant
- **WHEN** a client creates a response with `"store": true` through `r-grant`, which chooses `gpt-4`, a model the
  caller may call and the router does not grant, and then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200`, as before

#### Scenario: Read back
- **WHEN** a client creates a response through `r-grant` with `"store": true`, `r-grant` grants and chooses
  `hidden-model`, and the client then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200` with the stored response

#### Scenario: Read back through the chain
- **WHEN** a client creates a response through `front` with `"store": true`, `r-hidden` grants and chooses
  `hidden-alias`, which targets `hidden-model`, and the client then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200` with `"model": "front"`

#### Scenario: Read back by an application through its link to an alias over the router
- **WHEN** `linked-app` has a delegated link to `aliases/platform/tier-front`, which has `userRoles: []` and targets
  `routers/r-linked`, creates a response through `tier-front` with `"store": true`, `r-linked` grants and chooses
  `hidden-model`, and `linked-app` then sends `GET /openai/v1/responses/{id}`, both with the key it received
- **THEN** both answer `200`, and the answer to the `GET` has `"model": "tier-front"`

#### Scenario: Read back by an application through its link to the router
- **WHEN** `router-app` has a delegated link to `routers/platform/r-linked` and to nothing else, creates a response
  through `r-linked` with `"store": true`, `r-linked` grants and chooses `hidden-model`, and `router-app` then
  sends `GET /openai/v1/responses/{id}`, both with the key it received
- **THEN** both answer `200`, and the answer to the `GET` has `"model": "r-linked"`

#### Scenario: Decide request key does not open a stored response
- **WHEN** `router-app` created a response through `r-linked` as above, then calls `r-linked` again, and the router,
  on receiving the decide request, sends `GET /openai/v1/responses/{id}` for that response with the decide
  request's `API-KEY`
- **THEN** Core answers that request `403`: the key holds the grant of `r-linked`, and the caller may not call
  `r-linked`

#### Scenario: Read back behind a global interceptor
- **WHEN** the config declares `globalInterceptors: ["i1"]`, a client creates a response through a router that grants
  and chooses a hidden model, and then sends `GET /openai/v1/responses/{id}`
- **THEN** the call `i1` makes back to Core for the `GET` is accepted and the client's answer is `200`

#### Scenario: Background response through the chain
- **WHEN** a client sends `POST /openai/v1/responses` with `"model": "front"` and `"background": true`, `r-hidden`
  grants and chooses `hidden-alias`, and the client then polls `GET /openai/v1/responses/{id}`
- **THEN** the create answers `200`, each poll answers `200` with the job's status, and none of Core's own polls is
  refused: when the job ends, the `hidden-model` row carries the job's usage, and the rows of `front` and
  `hidden-alias` and the router row of `r-hidden` are written with the job's result, not as rows of a job Core gave
  up on

#### Scenario: Candidate no longer granted
- **WHEN** `r-plt` is stored under `/v1/routers/platform/` with a delegated link to `models/platform/hidden-model`, a
  client creates a response through it with `"store": true`, an admin stores `r-plt` again without that link, and the
  client sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `403`

#### Scenario: Candidate behind its own interceptors
- **WHEN** a client creates a response with `"store": true` through a router that grants and chooses `hidden-int`,
  which has `interceptors: ["i2"]`, and then sends `GET /openai/v1/responses/{id}`
- **THEN** the create answers `200` and the `GET` answers `403`

## MODIFIED Requirements

### Requirement: Chosen deployment served as if called directly
Core SHALL serve a candidate as if the client had called it: the caller's roles and per-request-key access to it
unless it is granted, consent, its limits checked against the caller, one per-request key, one token-stats span, the
enhancement chain and the forward of deployment-origin. On `/openai/v1/chat/completions`, `/openai/v1/responses` and
`/anthropic/v1/messages` Core SHALL set the body `model` to the candidate's name before the chain. A candidate that
is a router SHALL be rejected.

#### Scenario: Deployments-POST served by the chosen model
- **WHEN** the router answers `{"candidates": ["gpt-4"]}` to a decide request for `POST /openai/deployments/r1/chat/completions`
  and `gpt-4` has `overrideName: gpt-4-real`
- **THEN** the model's origin receives `POST .../openai/deployments/gpt-4-real/chat/completions` with a per-request
  `API-KEY` and `X-DIAL-OVERRIDE-NAME: gpt-4-real`, and the client receives its answer

#### Scenario: Messages body model rewritten
- **WHEN** a client sends `POST /anthropic/v1/messages` with `{"model": "r1", ...}` and the router answers `{"candidates": ["claude"]}`
- **THEN** the model's origin receives a body whose `model` is `claude` (or `claude`'s `overrideName` when it has one)
  and `X-DIAL-DEPLOYMENT-ID: claude`

#### Scenario: Chosen model's limits checked against the caller
- **WHEN** the caller's role declares `limits.gpt-4.requestHour: 1`, the caller has already used it this hour,
  and the router answers `{"candidates": ["gpt-4"]}`
- **THEN** Core answers `429` and sends nothing to `gpt-4`

#### Scenario: Candidate is a router
- **WHEN** the router answers `{"candidates": ["r2"]}` and `r2` is a router
- **THEN** Core answers `502` and sends nothing to `r2`

#### Scenario: Embeddings decided and served
- **WHEN** `r1` serves `openaiEmbeddings` in decision mode, a client sends `POST /openai/deployments/r1/embeddings`
  and the router answers `{"candidates": ["ada"]}`
- **THEN** `ada`'s origin receives `POST .../openai/deployments/ada/embeddings` and the client receives its answer

