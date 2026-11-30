# Spec Delta

## ADDED Requirements

### Requirement: Granted candidates
A router's `decision` object SHALL accept an optional `grants`, a list of deployment names (see Entries of grants).
For a config deployment or stored alias that `grants` names Core SHALL NOT check whether the caller may call it:
neither its `userRoles`, nor what an alias without `userRoles` takes from its target, nor
`features.accessibleByPerRequestKey`, whoever called the router and whatever made the router choose it. A candidate
that `grants` does not name SHALL be checked as before.

#### Scenario: Hidden model served
- **WHEN** `routers.r-grant` declares `mode: decision` and `decision: {"grants": ["hidden-model"]}`, `hidden-model` has
  `userRoles: []`, the router answers `{"candidates": ["hidden-model"]}`, and a caller who may call `r-grant` sends
  `POST /openai/deployments/r-grant/chat/completions`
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
  answers `503`, and the caller's roles do not admit `private-model`, which `grants` does not name
- **THEN** nothing is sent to `private-model`: it is skipped with reason `forbidden`

#### Scenario: Granted alias without userRoles
- **WHEN** `grants` names `open-as-target`, an alias without `userRoles` that targets `hidden-model`, and the router
  answers `{"candidates": ["open-as-target"]}`
- **THEN** `hidden-model` serves the request, and the same caller gets `403` from `open-as-target` directly

#### Scenario: Candidate the router does not grant
- **WHEN** `r-grant` answers `{"candidates": ["private-model"]}`, `private-model` is not in its `grants` and the
  caller's roles do not admit it
- **THEN** the candidate is skipped with reason `forbidden`, as for a router without `grants`

#### Scenario: Hidden alias over a hidden model
- **WHEN** `grants` names `hidden-alias`, which has `userRoles: []` and targets `hidden-model`, and the router answers
  `{"candidates": ["hidden-alias"]}`
- **THEN** `hidden-model` serves the request, the key it receives has `executionPath`
  `["r-grant", "hidden-alias", "hidden-model"]`, and the same caller gets `403` from `hidden-alias` directly

#### Scenario: Only the first name of a chain is open
- **WHEN** the alias `front` with `userRoles: ["default-user"]` targets `routers/r-hidden`, `r-hidden` has
  `userRoles: []` and `grants: ["hidden-alias"]` and answers `{"candidates": ["hidden-alias"]}`, and a caller with
  `default-user` sends a chat completion to `front`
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

### Requirement: Entries of grants
An entry of `grants` SHALL grant the config deployment or the stored alias it names, by the name a verdict gives a
candidate. An entry that names another resource SHALL grant nothing. Core SHALL reject a blank or `null` entry with
`decision.grants holds deployment names`, and SHALL NOT check that a named deployment exists.

#### Scenario: Blank entry rejected
- **WHEN** the config declares `routers.r1` with `mode: decision` and `decision: {"grants": ["m1", " "]}`, or
  `decision: {"grants": ["m1", null]}`
- **THEN** the config is rejected with a message containing `decision.grants holds deployment names`

#### Scenario: Unknown name accepted
- **WHEN** the config declares `routers.r1` with `mode: decision` and `decision: {"grants": ["no-such-model"]}`
- **THEN** the config loads

#### Scenario: Resource the caller cannot read
- **WHEN** `grants` names the url of an application in another user's bucket, and the router answers that url as its
  only candidate
- **THEN** the candidate is skipped with reason `forbidden`

#### Scenario: Resource the caller can read
- **WHEN** `grants` names the url of a public application that declares `features.accessibleByPerRequestKey: false`,
  the router answers that url as its only candidate, and a caller sends a chat completion to `front`
- **THEN** the candidate is skipped with reason `forbidden`, as when `grants` does not name it

### Requirement: Grant of a candidate in the per-request key
The per-request key Core sends to a granted candidate's origin, or to its interceptors, SHALL hold the right to call
the candidate, as deployment-aliases "Grant of the target in the per-request key" states it for an alias's target:
its url in `grantedDeployment`, with `READ` on it. The grant SHALL go on to calls back for the candidate and to no
other deployment. A granted alias's key for its target pass SHALL hold the target's grant instead. A decide request
key SHALL hold no candidate's grant.

#### Scenario: Grant in the key of a granted model
- **WHEN** `r-grant` grants and chooses the config model `hidden-model`
- **THEN** the per-request key the model's origin receives has `grantedDeployment` `models/platform/hidden-model` and
  `perRequestSharedResources` `{"models/platform/hidden-model": {"permissions": ["READ"]}}`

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
  `503`, and the caller may call `gpt-4`, which `grants` does not name
- **THEN** `gpt-4` serves the request, and the per-request key it receives has no `grantedDeployment`

#### Scenario: Decide request key holds no candidate's grant
- **WHEN** the router, on receiving the decide request, or a second one after a granted candidate failed, calls
  `hidden-model`, which its `grants` names, with the decide request's `API-KEY`, and the caller's roles do not admit
  `hidden-model`
- **THEN** Core answers that call `403`

### Requirement: Limits of a granted candidate
A granted candidate's limits SHALL be those of the caller's roles in the `userRoles` of the alias the router was
called through, or those of all the caller's roles when the router was called directly or through an alias without
`userRoles`. A granted alias SHALL pass the same roles on to its target: the keys Core mints while a granted
candidate is served SHALL carry that alias's name as `aliasName`, or none.

#### Scenario: Roles of the alias in front of the router
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `hidden-model` that is used up, `front`, which admits `default-user` only, and `front-both`, which admits both roles,
  target `routers/r-hidden`, and `r-hidden` grants and chooses `hidden-model`
- **THEN** a call of `front` answers `200` and a call of `front-both` answers `429`

#### Scenario: Roles passed on by a granted alias
- **WHEN** the same caller calls `front` and `front-both`, and `r-hidden` grants and chooses `hidden-alias`, which
  targets `hidden-model`
- **THEN** the call of `front` answers `200` and the call of `front-both` answers `429`, and the key `hidden-model`
  receives has `aliasName` `front` or `front-both`, the alias that was called

#### Scenario: Router called directly
- **WHEN** the same caller calls `r-grant` directly, and `r-grant` grants and chooses `hidden-model`, which has
  `userRoles: []`
- **THEN** the answer is `429`: the limit of `limited-user` counts, as all the caller's roles do

#### Scenario: Alias without userRoles in front of the router
- **WHEN** `plain-front`, which has no `userRoles`, targets `routers/r-grant`, the same caller calls it, and `r-grant`
  grants and chooses `hidden-alias`, which targets `hidden-model`
- **THEN** the answer is `429`, and the key `hidden-model` receives has `grantedDeployment`
  `models/platform/hidden-model` and no `aliasName`

#### Scenario: Model behind an alias without userRoles
- **WHEN** the same caller calls `plain-front`, and `r-grant` grants and chooses `hidden-model`
- **THEN** the answer is `429`

#### Scenario: Router called by an application behind an alias
- **WHEN** `relay-alias`, which admits `default-user` only, targets the application `relay-app`, the same caller calls
  `relay-alias`, `relay-app` calls `r-grant` with its per-request key, and `r-grant` grants and chooses `hidden-model`
- **THEN** that call answers `429`: the alias the application was reached through is not the one the router was
  called through

### Requirement: Stored response of a granted candidate
Core SHALL serve the requests for a stored response (read, cancel, delete) that a granted candidate created in the
router's pass to a caller who may call the alias or router the response was created through, as long as that
router's `grants` names the candidate. A response created behind the candidate's own interceptors SHALL NOT be opened
by this rule. A request this rule does not open SHALL be checked as before, and the response's other rules SHALL
apply unchanged.

#### Scenario: Response of a candidate the router does not grant
- **WHEN** a client creates a response with `"store": true` through `r-grant`, which chooses `gpt-4`, a model the
  caller may call and `grants` does not name, and then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200`, as before

#### Scenario: Read back
- **WHEN** a client creates a response through `r-grant` with `"store": true`, `r-grant` grants and chooses
  `hidden-model`, and the client then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200` with the stored response

#### Scenario: Read back through the chain
- **WHEN** a client creates a response through `front` with `"store": true`, `r-hidden` grants and chooses
  `hidden-alias`, which targets `hidden-model`, and the client then sends `GET /openai/v1/responses/{id}`
- **THEN** Core answers `200` with `"model": "front"`

#### Scenario: Read back behind a global interceptor
- **WHEN** the config declares `globalInterceptors: ["i1"]`, a client creates a response through a router that grants
  and chooses a hidden model, and then sends `GET /openai/v1/responses/{id}`
- **THEN** the call `i1` makes back to Core for the `GET` is accepted and the client's answer is `200`

#### Scenario: Background response through the chain
- **WHEN** a client sends `POST /openai/v1/responses` with `"model": "front"` and `"background": true`, `r-hidden`
  grants and chooses `hidden-alias`, and the client then polls `GET /openai/v1/responses/{id}`
- **THEN** the create answers `200`, each poll answers `200` with the job's status, and Core's own polls of the job
  are not refused: when the job ends, the `hidden-model` row carries the job's usage

#### Scenario: Candidate no longer granted
- **WHEN** `r-plt` is stored under `/v1/routers/platform/` with `grants: ["hidden-model"]`, a client creates a
  response through it with `"store": true`, an admin stores `r-plt` again without `hidden-model` in `grants`, and the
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

### Requirement: Decision router settings
Core SHALL read a router's optional `decision` object with `body` (default `false`), `timeoutMs` (default 5000, must be
positive), `maxDecisions` (see Decision limit) and `grants` (see Granted candidates), and SHALL reject it on a router
not in decision mode (`decision requires mode 'decision'`). On a router in decision mode Core SHALL reject a translated interface (`A router in mode
'decision' serves no interface through a translator`) and SHALL accept one served by a plugin url.

#### Scenario: Decision settings without decision mode rejected
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `decision: {"maxDecisions": 2}` and no `mode`
- **THEN** the config is rejected with a message containing `decision requires mode 'decision'`

#### Scenario: Grants without decision mode rejected
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `decision: {"grants": ["m1"]}` and no `mode`
- **THEN** the config is rejected with a message containing `decision requires mode 'decision'`

#### Scenario: Translated interface on a decision router rejected
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `mode: decision` and
  `interfaces.anthropicMessages: {"mode": "translator", "translator": {"out": "openaiChatCompletions", "baseUrl": "http://t"}}`
- **THEN** the config is rejected with a message containing `A router in mode 'decision' serves no interface through a
  translator`

#### Scenario: Embedded interface on a decision router accepted
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, `mode: decision` and
  `interfaces.anthropicMessages: {"base_url": "dial-plugin://p1"}`
- **THEN** the config loads, and `GET /v1/routers/r1` answers `200`

