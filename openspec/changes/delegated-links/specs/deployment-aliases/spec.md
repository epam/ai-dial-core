# Spec Delta

## MODIFIED Requirements

### Requirement: Limits of a call through an alias
The limits of the target pass of an alias call SHALL be those of the caller's roles that are in the alias's
`userRoles`. For an alias without `userRoles` they SHALL be those a direct call of the target has: the caller's roles
in the target's `userRoles`, or all the caller's roles when the target has none. When the caller has none of the
roles so found, as behind a delegated link, the limits SHALL be those resource-dependencies "Limits of a granted
deployment" states.

#### Scenario: Limit of a role the alias does not admit
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `gpt-4-internal`, and `plain-alias-v1`, which targets `gpt-4-internal`, admits `default-user` only
- **THEN** the limit of `limited-user` does not apply: a call of `plain-alias-v1` after the limit is used up answers
  `200`

### Requirement: Alias name in the per-request key
The per-request key of the target pass SHALL record the name of the alias as `aliasName`. A key that the grant of the
target goes on to, for an interceptor in front of the target or a call back for it, SHALL carry the same `aliasName`; a
key that does not get the grant SHALL have none. The name SHALL grant nothing itself: it names the alias whose
roles "Limits of a call through an alias" reads, as that alias is when the target pass runs.

#### Scenario: Alias name in the key
- **WHEN** a caller calls `assistant`, which targets `gpt-4-internal`
- **THEN** the per-request key the model receives has `aliasName` `assistant`

#### Scenario: Limits of a stored alias
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `gpt-4-internal`, and the stored aliases `aliases/public/both-v1` and `aliases/public/plain-v1` target it, `both-v1`
  admitting both roles and `plain-v1` `default-user` only
- **THEN** after the limit is used up a call of `both-v1` answers `429` and a call of `plain-v1` answers `200`

#### Scenario: No alias name past a router's decision
- **WHEN** an alias targets a router, and the router chooses `gpt-4`, which it does not grant
- **THEN** the per-request key `gpt-4` receives has no grant and no `aliasName`

#### Scenario: Alias name behind a delegated link
- **WHEN** `front` targets `routers/r-hidden`, and `r-hidden` grants and chooses `hidden-alias`, which has
  `userRoles: []` and targets `hidden-model`
- **THEN** the per-request key `hidden-model` receives has `READ` on `models/platform/hidden-model` and `aliasName`
  `hidden-alias`, as after a call of `hidden-alias` by a caller it admits

### Requirement: Alias to a router
A call of an alias whose target is a router SHALL be served as a call of that router by the same caller is, in the
target pass: the router decides in decision mode, or receives the request in the other modes. The alias SHALL grant
the caller the right to call the router only; a deployment the router chooses SHALL be served by the router's own
grant (router-deployment "Granted candidates" and "Limits of a granted candidate"), or else checked against the
caller's own rights.

#### Scenario: Decision through an alias
- **WHEN** `strong` targets `routers/r1`, `r1` is in decision mode and answers `{"candidates": ["gpt-4"]}`, and a
  caller who may call `strong` and `gpt-4` but not `r1` sends a chat completion to `strong`
- **THEN** the answer is `200` with the answer of `gpt-4`, and the same caller gets `403` from `r1` directly

#### Scenario: Chosen deployment the caller may not call
- **WHEN** the same call is made by a caller who may call `strong` but not `gpt-4`, `gpt-4` is the only candidate and
  `r1` does not grant it
- **THEN** the candidate is skipped with reason `forbidden`, as on a direct call of `r1`

#### Scenario: Chosen deployment the router grants
- **WHEN** `front` targets `routers/r-hidden`, `r-hidden` grants `hidden-model` and answers
  `{"candidates": ["hidden-model"]}`, and a caller who may call `front` but not `hidden-model` sends a chat completion
  to `front`
- **THEN** the answer is `200` with the answer of `hidden-model`

#### Scenario: Messages through an alias
- **WHEN** a client sends `POST /anthropic/v1/messages` with `"model": "strong"` and `r1` answers
  `{"candidates": ["claude"]}`
- **THEN** `claude` receives the request and the client receives its answer

### Requirement: Calling an alias
Core SHALL let a caller who may use the alias call it, whatever the caller's rights on the target, SHALL answer `403`
to other callers, and SHALL forward a request of the endpoints in "Endpoints of an alias" to the target and relay its
answer. Calling through an alias SHALL NOT give the caller rights to read the target. The exceptions to the `403`
are an alias reached through a delegated link and Core's own request for a stored response (see router-deployment
and resource-dependencies).

#### Scenario: Caller without rights on the target
- **WHEN** `gpt-4-internal` has `userRoles: ["power-user"]`, `assistant` targets it with `userRoles: ["default-user"]`, and a caller with only `default-user` sends a chat completion to `assistant`
- **THEN** the answer is `200` with the model's answer, and the same caller gets `403` from `gpt-4-internal` directly

#### Scenario: Resource target
- **WHEN** an alias targets an application in another user's bucket, and a caller with the alias's role calls it
- **THEN** the answer is `200`, and the caller gets `403` reading the application

#### Scenario: Target changed
- **WHEN** the config changes the target of `assistant` to another model
- **THEN** the next call of `assistant` reaches the new model

#### Scenario: Caller without the alias's role
- **WHEN** a caller whose roles are not in the alias's `userRoles` calls it
- **THEN** the answer is `403`

### Requirement: Who may call a stored alias
Core SHALL let a caller use a stored alias when one of the caller's roles is in the alias's `userRoles`, or, when the
alias has none, when the caller may use its target, exactly as for an alias of the config file, and SHALL answer
`403` to other callers. The same SHALL decide whether listings show the alias and whether its single-item endpoints
answer. The exceptions to the `403` are those "Calling an alias" names.

#### Scenario: Caller with a role of the alias
- **WHEN** `pub-v1` is stored with `userRoles: ["default-user"]` and target `models/gpt-4-internal`
- **THEN** a caller with `default-user` calls `aliases/public/pub-v1` with `200`, and a caller with only `power-user` gets `403`

#### Scenario: Listings follow userRoles
- **WHEN** `pub-v1` is stored with `userRoles: ["default-user"]`
- **THEN** `/openai/models` lists `aliases/public/pub-v1` for a caller with `default-user` and not for one with only `power-user`; for the latter `/openai/models/aliases/public/pub-v1`, `/openai/deployments/aliases/public/pub-v1` and `/v1/deployments/aliases/public/pub-v1` answer `403` and `/v1/deployment-names` does not name it

#### Scenario: No userRoles
- **WHEN** `open-v1` is stored without `userRoles`, with target `models/gpt-4-internal`, which has `userRoles: ["power-user"]`
- **THEN** a caller with `power-user` calls `aliases/public/open-v1` with `200` and sees it in `/openai/models`, and a caller with only `default-user` gets `403` and does not see it

### Requirement: Who may use an alias
The callers who may use an alias SHALL be those with one of its `userRoles`. An alias without `userRoles` SHALL take
the target's: the `userRoles` of a config target, or read access to a resource target. Listings and single-item
endpoints SHALL apply the same rule. A delegated link, and Core's own request for a stored response, SHALL reach an
alias beyond this rule, as "Calling an alias" names.

#### Scenario: Alias without userRoles
- **WHEN** an alias without `userRoles` targets `gpt-4-internal`, which has `userRoles: ["power-user"]`
- **THEN** a caller with `power-user` calls the alias and sees it in `/openai/models`, and a caller with only `default-user` gets `403` and does not see it

### Requirement: Granted access is for the target pass only
The right to call the target SHALL be granted only to the target pass of the alias call, to the interceptors in
front of the target, and to calls back for the target itself (such as a translator's). It SHALL NOT let any of them
call another deployment. The one exception is Core's own request for a stored response with the key of a pass of the
alias, which reaches the alias itself (resource-dependencies "Background response behind a delegated link").

#### Scenario: Interceptor in front of the target
- **WHEN** the target of an alias has an interceptor, and a caller without a role on the target calls the alias
- **THEN** the interceptor's call back to Core is accepted and the answer is `200`

#### Scenario: Key handed on by the target
- **WHEN** the target of an alias is an application that calls `gpt-4-internal` with its own per-request key, and the caller has no role on `gpt-4-internal`
- **THEN** that call answers `403`
