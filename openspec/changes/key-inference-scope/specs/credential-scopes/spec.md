# Spec Delta

## Purpose

How an API key is narrowed to a part of the HTTP API by its `scopes`: the field and its allowed values, the
rules for writing it, and the gate that refuses a key's own calls to routes outside its scopes.

## ADDED Requirements

### Requirement: Scopes field on a key
An API key SHALL accept an optional `scopes` field, a list of strings. A key read SHALL return `scopes` when the key
has them and SHALL leave the field out when it has none. A key without `scopes` SHALL be unrestricted: it reaches
every route its roles allow, as it does today.

#### Scenario: Read a scoped key
- **WHEN** an admin sends `PUT /v1/keys/platform/ci-key` with a valid key and `"scopes": ["inference"]`, then
  `GET /v1/keys/platform/ci-key`
- **THEN** the read returns `"scopes": ["inference"]`

#### Scenario: Key from the file config without scopes
- **WHEN** a file key without `scopes` sends `GET /v1/files/<its bucket>/` and `PUT /v1/files/<its bucket>/a.txt`
- **THEN** Core answers both as it does for that key today

### Requirement: Scope values
The only valid scope SHALL be `inference`. A key `PUT` whose `scopes` is an empty list or holds any other value
SHALL get `400` with `Content-Type: application/json`, `error.code` `invalid_scopes` and `error.message`
`scopes must be a non-empty list of: inference`, and SHALL write nothing. A `Key` manifest entry with such
`scopes` SHALL fail with the same message in `/v1/admin/apply` and in `/v1/admin/validate`.

#### Scenario: Empty list
- **WHEN** an admin sends `PUT /v1/keys/platform/k1` with a valid key and `"scopes": []`
- **THEN** Core answers `400` with `error.code` `invalid_scopes`, and `GET /v1/keys/platform/k1` answers `404`

#### Scenario: Unknown value
- **WHEN** an admin sends `PUT /v1/keys/platform/k1` with a valid key and `"scopes": ["inference", "files.read"]`
- **THEN** Core answers `400` with `error.code` `invalid_scopes` and writes nothing

#### Scenario: Manifest with an unknown value
- **WHEN** an admin posts a `Key` manifest for `k2` with `"scopes": ["admin"]` to `/v1/admin/validate`, then to
  `/v1/admin/apply`
- **THEN** the entry fails in both answers with the message `scopes must be a non-empty list of: inference`, and
  `k2` is not created

### Requirement: New keys default to the inference scope
When a key `PUT` creates the key (no key is stored at its path) and the body has no `scopes` field, Core SHALL
store `"scopes": ["inference"]`. The same SHALL hold for a `Key` manifest in `/v1/admin/apply` that creates a key.

#### Scenario: Create without scopes
- **WHEN** an admin sends `PUT /v1/keys/platform/new-key` with a valid key and no `scopes`, then
  `GET /v1/keys/platform/new-key`
- **THEN** the read returns `"scopes": ["inference"]`

#### Scenario: Apply creates a key without scopes
- **WHEN** an admin applies a `Key` manifest for `applied-key` with no `scopes` and no such key is stored
- **THEN** `GET /v1/keys/platform/applied-key` returns `"scopes": ["inference"]`

### Requirement: Scopes kept on update
When a key `PUT` or a `Key` manifest in `/v1/admin/apply` replaces a stored key and has no `scopes` field, Core
SHALL keep the stored `scopes`, or keep the key without them when it had none. An explicit `"scopes": null`, on a
create or an update, SHALL store the key without `scopes`.

#### Scenario: Update of a scoped key without the field
- **WHEN** key `k3` is stored with `"scopes": ["inference"]` and an admin sends `PUT /v1/keys/platform/k3` with a new
  `project` and no `scopes`
- **THEN** `GET /v1/keys/platform/k3` still returns `"scopes": ["inference"]`

#### Scenario: Update of an unrestricted key without the field
- **WHEN** key `legacy` is stored without `scopes` and an admin sends `PUT /v1/keys/platform/legacy` with a new `key`
  and no `scopes`
- **THEN** `GET /v1/keys/platform/legacy` returns no `scopes`, and the new secret can still write a file

#### Scenario: Admin creates an unrestricted key
- **WHEN** an admin sends `PUT /v1/keys/platform/s2s` with a valid key and `"scopes": null`
- **THEN** `GET /v1/keys/platform/s2s` returns no `scopes`

### Requirement: Unrestricted key only by an admin
Only a caller with the DIAL admin role SHALL be able to create a key without `scopes`. Any other caller's key write
SHALL get `403`, whatever its body.

#### Scenario: Non-admin asks for an unrestricted key
- **WHEN** a user without the admin role sends `PUT /v1/keys/platform/mine` with a valid key and `"scopes": null`
- **THEN** Core answers `403` and `GET /v1/keys/platform/mine` by an admin answers `404`

### Requirement: Scopes of file keys
A file key SHALL take `scopes` as the file sets it, with no default. Core SHALL reject a file config in which a key
has an empty or unknown `scopes` value, as it rejects one with a malformed key id. The file migration SHALL write
each key's `scopes` exactly as the file holds it.

#### Scenario: File key with an unknown scope
- **WHEN** Core loads a file config whose key has `"scopes": ["files.read"]`
- **THEN** the load fails with a message naming `scopes`, and the key does not authenticate

#### Scenario: Migration keeps an absent value
- **WHEN** a file key without `scopes` is migrated with `POST /v1/admin/config/file/migrate`
- **THEN** `GET /v1/keys/platform/<its name>` returns no `scopes`

### Requirement: Scope gate on root calls
When a request is authenticated by an API key that is not a per-request key, the key has `scopes`, and the route
Core selects for the request is outside the routes its scopes admit, Core SHALL answer `403` with `error.code`
`credential_inference_only`. It SHALL do so before any handler runs, so no origin is called and no limit is read,
in every `spendingLimits.mode`.

#### Scenario: Scoped key reads a file
- **WHEN** an `inference`-scoped key sends `GET /v1/files/<its bucket>/a.txt`, with `spendingLimits.mode` `off`,
  then `shadow`, then `enforce`
- **THEN** each answer is `403` with `error.code` `credential_inference_only`

#### Scenario: Outside routes
- **WHEN** an `inference`-scoped key sends `PUT /v1/files/<its bucket>/a.txt`, `GET /v1/prompts/<its bucket>/p`,
  `POST /v1/ops/publication/list`, `POST /v1/ops/resource/share/list`, `GET /v1/keys/platform/x`,
  `GET /v1/user/info`, `PUT /v1/user/budgets/default` and `GET /openai/toolsets`
- **THEN** each answer is `403` with `error.code` `credential_inference_only`

#### Scenario: Unrestricted key unaffected
- **WHEN** a key without `scopes` sends `GET /v1/files/<its bucket>/a.txt` for a stored file
- **THEN** Core answers `200` with the file

### Requirement: Scope refusal body
The gate's `403` SHALL have `Content-Type: application/json` and the body
`{"error": {"message": "This key may only call inference endpoints", "type": "permission_error", "code": "credential_inference_only"}}`
on every route, the Anthropic and Responses routes included.

#### Scenario: Refusal on an outside route
- **WHEN** an `inference`-scoped key sends `GET /v1/bucket`
- **THEN** Core answers `403` with `Content-Type: application/json` and exactly that body

### Requirement: Routes the inference scope admits
The `inference` scope SHALL admit: `POST` deployment calls (`/openai/deployments/{id}/(completions|chat/completions|embeddings)`,
`/openai/v1/chat/completions`, Responses create, get, delete and cancel, `/anthropic/v1/messages` and its
count_tokens, the decision APIs); deployment features; application routes and MCP; requests no built-in route
matches; the listings; and the caller's own spend views.

#### Scenario: Deployment calls
- **WHEN** an `inference`-scoped key sends `POST /openai/deployments/<model>/chat/completions`,
  `POST /openai/deployments/<model>/embeddings`, `POST /openai/v1/responses`, `POST /anthropic/v1/messages` and
  `POST /openai/v1/decisions`, each for a deployment its roles allow
- **THEN** Core forwards each to the origin as it does for an unrestricted key

#### Scenario: An application call
- **WHEN** an `inference`-scoped key sends `POST /openai/deployments/<application>/chat/completions`
- **THEN** Core forwards the call to the application

#### Scenario: Features, routes and MCP
- **WHEN** an `inference`-scoped key sends `POST /v1/deployments/<model>/tokenize`,
  `POST /v1/deployments/<model>/truncate_prompt`, `GET /v1/deployments/<model>/configuration`, `POST /v1/<app>/rate`,
  `POST /v1/deployments/<app>/route/v1/search`, `POST /v1/deployments/<app>/mcp` and a path that only a config route
  matches
- **THEN** no answer has `error.code` `credential_inference_only`

#### Scenario: Listings
- **WHEN** an `inference`-scoped key sends `GET` on `/openai/deployments`, `/openai/deployments/<id>`,
  `/openai/models`, `/openai/models/<id>`, `/openai/applications`, `/openai/applications/<id>`,
  `/anthropic/v1/models`, `/anthropic/v1/models/<id>`, `/v1/deployments`, `/v1/deployments/<id>`,
  `/v1/deployment-names`, `/v1/routers` and `/v1/routers/<id>`
- **THEN** each answers as it does for an unrestricted key

#### Scenario: Own spend views
- **WHEN** an `inference`-scoped key sends `GET` on `/v1/user/budgets`, `/v1/user/budgets/default`,
  `/v1/user/limits`, `/v1/user/usage`, `/v1/deployments/<model>/limits`, `/v1/deployments/<model>/usage` and
  `/anthropic/api/oauth/usage`
- **THEN** no answer has `error.code` `credential_inference_only`

#### Scenario: Unknown path
- **WHEN** an `inference`-scoped key sends `GET /unexpected` and no config route matches it
- **THEN** Core answers `404` with body `Route is not found`, as it does for an unrestricted key

### Requirement: Key without the inference scope
A key whose `scopes` does not hold `inference` (an empty list, or only values this Core does not know) SHALL get the
gate's `403` on every route.

#### Scenario: Stored key with a scope from a later version
- **WHEN** a key blob is stored with `"scopes": ["files.read"]` and that key sends
  `POST /openai/deployments/<model>/chat/completions`
- **THEN** Core answers `403` with `error.code` `credential_inference_only` and does not call the origin

### Requirement: Calls with a per-request key are not gated
Core SHALL NOT apply the scope gate to a request authenticated by a per-request key, even when the chain was
started by a scoped key.

#### Scenario: Application reads an attached file
- **WHEN** an `inference`-scoped key calls an application with a chat completion that attaches a file of the key's
  bucket, and the application uses its per-request key to send `GET` for that file
- **THEN** Core answers the application's `GET` with `200` and the file

### Requirement: Per-request key record without scopes
The per-request key record that Core writes to Redis for a call by a scoped key SHALL NOT carry `scopes` in its
copy of the root key.

#### Scenario: Record of a scoped key's call
- **WHEN** an `inference`-scoped key calls an application and the application receives its per-request key
- **THEN** the Redis record of that per-request key has `originalKey` without a `scopes` field
