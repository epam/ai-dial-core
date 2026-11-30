# Spec Delta

## ADDED Requirements

### Requirement: Override headers of an alias
An alias of type `model`, `application` or `router`, of the config file or stored, MAY declare `overrideHeaders`. On
chat and legacy completions, embeddings, Responses and Messages requests, with token count, the alias pass SHALL set
each of them on the request it forwards to the target, in place of the client's value and of a default of the same
name. The target pass SHALL treat them as headers the client sent, with the same exclusions. On a `toolset` alias
the config file SHALL ignore them.

#### Scenario: Client value replaced
- **WHEN** `pinned` targets `routers/r1` and has `overrideHeaders: {"X-DIAL-ROUTER-TIER": "strong"}`, and a client
  calls `pinned` with the header `x-dial-router-tier: hi-end` sent twice
- **THEN** the decide request `r1` receives has `X-DIAL-ROUTER-TIER: strong` and no other value of that header

#### Scenario: Header set when the client sent none
- **WHEN** a client calls the same alias without that header
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Override wins over a default of the same name
- **WHEN** `team-alias` targets `models/gpt-4-internal` and has `defaultHeaders: {"X-Team": "a"}` and
  `overrideHeaders: {"X-Team": "b"}`, and a client calls `team-alias` with and without `X-Team: c`
- **THEN** the upstream of `gpt-4-internal` receives `X-Team: b` both times

#### Scenario: Application calling the alias
- **WHEN** an application calls `pinned` with its per-request key and `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Responses request
- **WHEN** `pinned-r3` targets `routers/r3`, which serves `openaiResponses`, and has the same `overrideHeaders`, and
  a client sends `POST /openai/v1/responses` with `"model": "pinned-r3"` and `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request `r3` receives has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Embeddings request
- **WHEN** `r1` serves `openaiEmbeddings`, and a client sends `POST /openai/deployments/pinned/embeddings` with
  `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Token count request
- **WHEN** a client sends `POST /anthropic/v1/messages/count_tokens` with `"model": "pinned"` and
  `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Requests that take no override headers
- **WHEN** `featured-pinned` targets `models/featured-model`, which has a tokenize endpoint, and has
  `overrideHeaders: {"X-Team": "b"}`, and a client posts to `/v1/deployments/featured-pinned/tokenize` with
  `X-Team: c`
- **THEN** the tokenize endpoint receives `X-Team: c`, as it receives no `defaultHeaders` of an alias

#### Scenario: Toolset alias of the config file
- **WHEN** the config file has an alias with target `toolsets/search` and `overrideHeaders: {"X-Team": "a"}`
- **THEN** the config loads, and an MCP call through the alias does not carry `X-Team: a`

#### Scenario: Override of a platform alias
- **WHEN** an admin stores `plt-pinned` under `/v1/aliases/platform/` with target `models/gpt-4-internal` and
  `overrideHeaders: {"X-Team": "b"}`, the config is reloaded, and a client calls `plt-pinned` with `X-Team: c`
- **THEN** the upstream of `gpt-4-internal` receives `X-Team: b`

#### Scenario: Direct call unaffected by an override
- **WHEN** a client calls `pinned`, and then a client who may call `r1` calls it directly with
  `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request of the direct call has `X-DIAL-ROUTER-TIER: hi-end`

#### Scenario: Stored alias keeps its override headers
- **WHEN** an admin stores `pinned-v1` under `/v1/aliases/public/` with target `models/gpt-4-internal` and
  `overrideHeaders: {"X-Team": "b"}`, and a client calls `aliases/public/pinned-v1` with `X-Team: c`
- **THEN** `GET /v1/aliases/public/pinned-v1` answers `overrideHeaders: {"X-Team": "b"}`, and the upstream of
  `gpt-4-internal` receives `X-Team: b`

## MODIFIED Requirements

### Requirement: Default headers of an alias
For an alias of type `model`, `application` or `router`, of the config file or stored through `/v1/aliases/`, the
alias pass SHALL set each header of the alias's `defaultHeaders` that the client did not send, and that its
`overrideHeaders` do not name, on the request it
forwards to the target, as for a deployment's default headers. The target pass SHALL treat them as headers the client
sent.

#### Scenario: Header reaches the decide request
- **WHEN** `strong` targets `routers/r1` and has `defaultHeaders: {"X-DIAL-ROUTER-TIER": "strong"}`, and a client
  calls `strong` without that header
- **THEN** the decide request `r1` receives has `X-DIAL-ROUTER-TIER: strong`

#### Scenario: Client value kept
- **WHEN** a client calls the same alias with `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: hi-end` and no other value of that header

#### Scenario: Header reaches a model target
- **WHEN** `assistant` targets `models/gpt-4-internal` and has `defaultHeaders: {"X-Team": "a"}`, and a client calls
  `assistant` without that header
- **THEN** the upstream of `gpt-4-internal` receives `X-Team: a`

#### Scenario: Direct call unaffected
- **WHEN** a client who may call `r1` calls it directly with `X-DIAL-ROUTER-TIER: hi-end`
- **THEN** the decide request has `X-DIAL-ROUTER-TIER: hi-end`

#### Scenario: Header of a router-type alias
- **WHEN** the alias `tier` without `presentAs` targets `routers/r1` and has
  `defaultHeaders: {"X-DIAL-ROUTER-TIER": "tier"}`, and a client calls `tier` without that header
- **THEN** the decide request `r1` receives has `X-DIAL-ROUTER-TIER: tier`

#### Scenario: Header of a public stored alias
- **WHEN** an admin stores `team-v1` under `/v1/aliases/public/` with target `models/gpt-4-internal` and
  `defaultHeaders: {"X-Team": "b"}`, and a client calls `aliases/public/team-v1` without that header
- **THEN** `GET /v1/aliases/public/team-v1` answers `defaultHeaders: {"X-Team": "b"}`, and the upstream of
  `gpt-4-internal` receives `X-Team: b`

#### Scenario: Header of a platform alias
- **WHEN** an admin stores `plt-team` under `/v1/aliases/platform/` with target `models/gpt-4-internal` and
  `defaultHeaders: {"X-Team": "b"}`, the config is reloaded, and a client calls `plt-team` without that header
- **THEN** `GET /v1/aliases/platform/plt-team` answers `defaultHeaders: {"X-Team": "b"}`, and the upstream of
  `gpt-4-internal` receives `X-Team: b`

### Requirement: Stored alias validated on write
A `PUT` of a stored alias SHALL answer `400` and write nothing when the body has a field other than those a stored
alias keeps, has a `name` other than the name in the path, has no `target.path` or a path of an unsupported form, targets an
alias, has an unknown `presentAs`, has non-empty `defaultHeaders` or `overrideHeaders` on an alias of type `toolset`, or has a type that
does not fit a target that exists (a config deployment or a resource). A target that does not exist SHALL be accepted.

#### Scenario: Invalid bodies
- **WHEN** an admin stores an alias with `userRoles` that is not a list of roles, with `defaultHeaders: ["X-Team"]`, with `overrideHeaders: ["X-Team"]`, with `endpoint`, with target `aliases/assistant`, with `presentAs: toolset` for a model target, with `presentAs: widget`, without `target`, or with `name` `other-v1`
- **THEN** every answer is `400` and `GET` of the alias answers `404`

#### Scenario: Resource target of the wrong kind
- **WHEN** an admin stores an alias with `presentAs: toolset` whose target is an application resource without `mcp`
- **THEN** the answer is `400`

#### Scenario: Default headers on a toolset alias
- **WHEN** an admin stores an alias with target `toolsets/search` and `defaultHeaders: {"X-Team": "a"}`, and then the
  same alias with `defaultHeaders: {}`
- **THEN** the first answers `400` and writes nothing, and the second answers `200` and `GET` of the alias has no
  `defaultHeaders`

#### Scenario: Override headers on a toolset alias
- **WHEN** an admin stores an alias with target `toolsets/search` and `overrideHeaders: {"X-Team": "a"}`, and then the
  same alias with `overrideHeaders: {}`
- **THEN** the first answers `400` and writes nothing, and the second answers `200` and `GET` of the alias has no
  `overrideHeaders`

### Requirement: Content of an alias entry
A listing entry of an alias SHALL carry the alias's name and display fields and the target's features, pricing,
limits, defaults, interfaces, provider and lifecycle dates (`provider`, `deprecation_date`, `end_of_service`), and
SHALL NOT carry the target's path or endpoint, nor any default or override headers. The display name, description, icon, intro
and keywords SHALL fall back to the target's when the alias does not set them; the display version, author, dates
and catalog fields SHALL NOT.

#### Scenario: Model entry
- **WHEN** a caller with `default-user` lists `/openai/models`
- **THEN** the list has `assistant` with `display_name` `Assistant` and the pricing of `gpt-4-internal`, and not `gpt-4-internal`

#### Scenario: Display fields of the target
- **WHEN** an alias sets none of `displayName`, `description`, `iconUrl` and `displayVersion`, and its target model has all of them
- **THEN** `/openai/models` shows the alias with the model's display name, description and icon, and without a display version

#### Scenario: Application shown as a model
- **WHEN** an alias with `presentAs: model` targets an application
- **THEN** `/openai/models/<alias>` answers `200` with `object` `model`

#### Scenario: Provider and lifecycle dates of the target
- **WHEN** an alias targets a model with `provider` `Azure`, `deprecationDate` `2027-06-30` and `endOfService`
  `2027-12-31`
- **THEN** `/openai/models` shows the alias with the same `provider`, `deprecation_date` and `end_of_service`

#### Scenario: Stored alias with default headers listed
- **WHEN** `team-v1` is stored under `/v1/aliases/public/` with `defaultHeaders: {"X-Team": "b"}`, and a caller who
  may use it reads `/openai/models/aliases/public/team-v1`
- **THEN** the answer is `200`, every `interface_configs` entry has empty `default_headers`, and the body has no
  `X-Team`

#### Scenario: Stored alias with override headers listed
- **WHEN** `pinned-v1` is stored under `/v1/aliases/public/` with `overrideHeaders: {"X-Team": "b"}`, and a caller who
  may use it reads `/openai/models/aliases/public/pinned-v1`
- **THEN** the answer is `200` and the body has no `X-Team`

### Requirement: Alias in the config
Core SHALL read aliases from the top-level `aliases` config section, keyed by the alias's name. An alias SHALL
have a `target` with a `path` of the form `models/<name>`, `applications/<name>`, `toolsets/<name>` or
`routers/<name>` for a config deployment, or `applications/<bucket>/<path>` or `toolsets/<bucket>/<path>` for a
resource. It MAY have `presentAs` (`model`, `application`, `toolset` or `router`), `userRoles`, `defaultHeaders`,
`overrideHeaders` and the display fields of a deployment.

#### Scenario: Alias loaded
- **WHEN** the config has an alias `assistant` with target path `models/gpt-4-internal`
- **THEN** the config loads and `assistant` can be called

#### Scenario: Bad target refused
- **WHEN** an alias has no `target.path`, or a path that is not one of these forms
- **THEN** the config file load fails, as for a duplicate deployment name

#### Scenario: Router target loaded
- **WHEN** the config has a router `r1` and an alias `strong` with `presentAs: model` and target path `routers/r1`
- **THEN** the config loads and `strong` can be called

### Requirement: Alias in public storage
Core SHALL serve aliases stored directly under `aliases/public/<name>` and SHALL call them by that url, as public
applications are called: the url is the alias's deployment name in every endpoint, the execution path and listings.
The bare name `<name>` SHALL NOT reach a stored alias. A stored alias SHALL keep only `presentAs`, `target`,
`userRoles`, `defaultHeaders`, `overrideHeaders` (no headers on an alias of type `toolset`) and the display fields.

#### Scenario: Called by its url
- **WHEN** an admin stores `pub-v1` with target `models/gpt-4-internal`, and a caller with no role on `gpt-4-internal` sends a chat completion to `aliases/public/pub-v1`
- **THEN** the answer is `200` with the model's answer, the same caller gets `403` from `gpt-4-internal` directly, and the per-request key the model receives has `executionPath` `["aliases/public/pub-v1", "gpt-4-internal"]`

#### Scenario: Short name
- **WHEN** `pub-v1` is stored and a caller sends a chat completion to `pub-v1`
- **THEN** the answer is `404`; and when a stored alias `assistant` and a config alias `assistant` both exist, a call of `assistant` reaches the config alias's target

#### Scenario: Responses and Messages
- **WHEN** `multi-v1` is stored with target `models/multi-model` and a caller sends `/openai/v1/responses` or `/anthropic/v1/messages` with `model: aliases/public/multi-v1`
- **THEN** the target receives the request with `model` set to `multi-model`

#### Scenario: Toolset by url
- **WHEN** `tools-v1` is stored with `presentAs: toolset` and an MCP application as target, and a caller posts to `/v1/toolset/aliases/public/tools-v1/mcp`
- **THEN** the request reaches the application's MCP endpoint, and `/openai/toolsets` lists `aliases/public/tools-v1`

#### Scenario: Not directly in the public bucket
- **WHEN** a caller calls `aliases/<user bucket>/pub-v1` or `aliases/public/folder/pub-v1`
- **THEN** the answer is `404` and no target receives a request
