# config-store Specification

## Purpose
The dynamic config as a store: how Core loads and hot-reloads the config files, how it merges them with the
entities written through the Configuration API into blob storage (`platform` bucket), which source wins on a name
clash and per field, who may read and write it, and what the CRUD, validate, apply and file-migration endpoints
accept and answer. The meaning of each deployment field is `deployment-interfaces-config`; access to user and
`public` resources outside the config types is `resource-access-control`.

Requirements run in four parts that share one write path, admin role and validation: config files, merge, reload and
the invalid entity policy (Config files to Config health endpoint); the per-entity Configuration API (Config
resource URLs to External services on write); the batch validate and apply endpoints (Manifest batch request to
Apply partial failure); and file config inspection and migration.

## Requirements

### Requirement: Config files
Core SHALL build the file config by deep-merging, in order, the JSON files listed in the static setting
`config.files` (built-in default `[]`), later files overriding earlier keys. Arrays SHALL concatenate unless
`config.jsonMergeStrategy.overwriteArrays` is `true` (default `false`). A path not found on disk SHALL be read
from the classpath.

#### Scenario: Arrays concatenate by default
- **WHEN** `config.files` lists two files that both declare `roles.<r>.userRoles` arrays, and
  `config.jsonMergeStrategy.overwriteArrays` is unset
- **THEN** the loaded role carries the elements of both arrays

#### Scenario: Arrays overwrite on request
- **WHEN** the same two files load with `config.jsonMergeStrategy.overwriteArrays: true`
- **THEN** the loaded role carries only the second file's array

### Requirement: Canonical-shaped file keys rejected
Core SHALL fail the file load when a key under `models`, `interceptors`, `roles`, `keys` or `routes` has the shape
`<that type>/<bucket>/<name>`, with a message naming the key and "canonical-ID shape". Any other file key containing
`/` under `models`, `applications`, `interceptors`, `translators`, `plugins`, `roles`, `routes` or `toolsets` SHALL
be dropped with a warning and not recorded as an invalid entity.

#### Scenario: Canonical-shaped model key
- **WHEN** a config file declares `models: {"models/platform/gpt": {...}}`
- **THEN** the load fails with an error containing `models/platform/gpt` and `canonical-ID shape`

#### Scenario: Slash-keyed model dropped
- **WHEN** a config file declares models `bad/model` and `valid-model`
- **THEN** the merged config contains `valid-model`, not `bad/model`, and `GET /v1/admin/health/config` lists no
  skipped entity for it

#### Scenario: Slash-keyed plugin dropped
- **WHEN** a config file declares plugins `bad/plugin` and `valid-plugin`, both of a loaded plugin id
- **THEN** `GET /v1/admin/config/file/plugins` lists `valid-plugin` and not `bad/plugin`, and
  `GET /v1/admin/health/config` lists no skipped entity for it

### Requirement: Periodic reload keeps the last good config
Core SHALL re-read the config files every `config.reload` ms (default `60000`) and then rebuild the merged config
from the files and the blobs. A periodic re-read that fails to open, parse or validate the files SHALL keep the
last good config and log a warning.

#### Scenario: Broken file on periodic reload
- **WHEN** a config file is edited to invalid JSON while Core runs
- **THEN** after the next reload period Core still serves the deployments of the last good config

### Requirement: Startup fails on a rejected config
Core SHALL fail to start when the initial file load fails, or when `config.onInvalidEntity` is `abort` and the
initial merged rebuild finds a semantic violation.

#### Scenario: Duplicate deployment id at startup
- **WHEN** the file config declares a model and an application both named `x` and `config.onInvalidEntity` is `abort`
- **THEN** Core does not start

### Requirement: Admin reload endpoint
Core SHALL serve `POST /v1/ops/config/reload` to admins: it re-reads the files, rebuilds the merged config
synchronously and answers `200` with the merged config as JSON. Unlike the rest of this capability, it SHALL decide
admin by the resource admin rule of resource-access-control, so an empty `access.admin.rules` lets every caller
without a per-request key reload. A non-admin SHALL get `403` `User must be admin`; a failed file load or rebuild
SHALL answer `500` and keep the previous config.

#### Scenario: Reload picks up a new blob
- **WHEN** a model blob `test-model-v1` is written straight to the `platform` bucket and an admin sends
  `POST /v1/ops/config/reload`
- **THEN** Core answers `200` with a body containing `"models"`, and the merged model `test-model-v1` is the blob's

#### Scenario: Non-admin reload
- **WHEN** a caller without the admin role sends `POST /v1/ops/config/reload`
- **THEN** Core answers `403` with body `User must be admin`

### Requirement: Merged sources
Core SHALL serve the union of the file config and the blobs of the `platform` bucket for `models`, `interceptors`,
`translators`, `routers`, `plugins`, `roles`, `keys`, `routes`, `schemas`, `catalog_schemas`, `applications`,
`toolsets`, `policies` and `policy_assignments`, plus the `settings/platform/global` overlay. `public`-bucket
applications and toolsets SHALL NOT enter the merged config.

#### Scenario: Blob model is a deployment
- **WHEN** an admin sends `PUT /v1/models/platform/m1` with `{"type":"chat","endpoint":"http://host/chat"}`
- **THEN** `m1` resolves as a deployment for the next request, next to the file-defined models

#### Scenario: Blob plugin next to the file plugins
- **WHEN** the file declares plugin `file-plugin` and an admin sends `PUT /v1/plugins/platform/p1` with a valid
  declaration, then `POST /v1/ops/config/reload`
- **THEN** the reload answers `200` with a `plugins` object holding both `file-plugin` and `p1`

#### Scenario: Blob router survives a reload
- **WHEN** an admin sends `PUT /v1/routers/platform/r-blob` with a valid router and then `POST /v1/ops/config/reload`
- **THEN** `r-blob` still resolves as a deployment, and `GET /v1/routers/platform/r-blob` answers `200`

### Requirement: Blob wins on a name clash
A blob entity SHALL replace, as a whole, the file entity of the same type with the same short name (models,
interceptors, translators, routers, plugins, roles, applications, toolsets) or, for schemas, the same `$id`; no field
of the file entity SHALL survive. Requests and references resolve those types by that name, so the rebuild puts the
blob entity at the file entity's map key and replaces it there.

#### Scenario: Blob model shadows the file model
- **WHEN** the file defines model `test-model-v1` and a blob `models/platform/test-model-v1` declares
  `endpoint: http://localhost:7001/openai/deployments/migrated/chat/completions`, and the config reloads
- **THEN** deployment `test-model-v1` resolves to the blob entity with that endpoint, and `GET /openai/models` lists
  `test-model-v1` once

#### Scenario: Blob schema shadows the file schema by $id
- **WHEN** a blob `schemas/platform/blob-schema-1` declares the `$id` of a file-defined application type schema
- **THEN** the merged schema for that `$id` is the blob's, and no key `schemas/platform/blob-schema-1` exists

#### Scenario: Blob plugin shadows the file plugin
- **WHEN** the file declares plugin `file-plugin` with `settings.greeting: "hi"` and a blob
  `plugins/platform/file-plugin` declares `settings.greeting: "hello"`, and the config reloads
- **THEN** `POST /v1/ops/config/reload` answers a `plugins.file-plugin` whose `settings.greeting` is `hello`, once

#### Scenario: Blob router shadows the file router
- **WHEN** the file defines router `r1` with `userRoles: ["analysts"]` and an admin writes
  `routers/platform/r1` with `userRoles: ["default"]`, `baseUrl` and `interfaces.openaiChatCompletions: {}` only,
  and the config reloads
- **THEN** `GET /v1/routers` lists `r1` once for a caller with role `default` and not for one with role `analysts`
  only

### Requirement: Keys and routes never shadowed
Keys and routes are not resolved by name (a key by its secret `key` value, a route by its `paths`), so a file entry of
those types SHALL keep its file key (the key secret, the route name) and a blob one SHALL be keyed by canonical id
`<type>/platform/<name>`: both SHALL stay in force side by side, and a blob never shadows a file entry.

#### Scenario: Blob route next to the file route of the same name
- **WHEN** the file declares route `plain` and an admin sends `PUT /v1/routes/platform/plain` with a valid route
- **THEN** the merged config holds both routes, under keys `plain` and `routes/platform/plain`

### Requirement: Settings overlay
When the blob `settings/platform/global` exists and parses, Core SHALL take `globalInterceptors`,
`retriableErrorCodes`, `rateLimitSchedule`, `spendingLimits` and `analytics` from it, a missing field reading as empty
(`rateLimitSchedule` defaulting to timezone `UTC`, `spendingLimits` to mode `off` and default cost object `ORG`,
`analytics` to `securedSubject: []`, as does `"analytics": null`), instead of from the file. Deleting the blob SHALL
restore the file values.

#### Scenario: Empty settings blob
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{}`
- **THEN** `GET /v1/settings/platform/global` answers `globalInterceptors: []`, `retriableErrorCodes: []`,
  `rateLimitSchedule.timezone: "UTC"`, `spendingLimits` with `mode: "off"` and `defaultCostObject: "ORG"`, and
  `analytics.securedSubject: []`

#### Scenario: Null analytics
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{"analytics": null}`
- **THEN** Core answers `200` and `GET /v1/settings/platform/global` answers `analytics.securedSubject: []`

#### Scenario: Delete reverts to the file
- **WHEN** an admin sends `DELETE /v1/settings/platform/global` after a `PUT`
- **THEN** Core answers `204`, `GET /v1/settings/platform/global` answers `404`, and the effective settings are the
  file's

#### Scenario: Spending limits from the blob
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with
  `{"spendingLimits": {"mode": "shadow", "defaultCostObject": "PERSONAL"}}`
- **THEN** `GET /v1/settings/platform/global` answers `spendingLimits` with `mode: "shadow"` and
  `defaultCostObject: "PERSONAL"`

#### Scenario: Blob replaces the file's spending limits
- **WHEN** the file sets `spendingLimits.mode` to `shadow` and the settings blob sets `enforce`
- **THEN** the effective mode is `enforce`, on a config rebuild and on a replica event for the blob

#### Scenario: Delete restores the file's spending limits
- **WHEN** the file sets `spendingLimits.mode` to `shadow`, the settings blob sets `enforce`, and the blob is deleted
- **THEN** the effective mode is `shadow`

#### Scenario: Secured subject from the blob
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with
  `{"analytics": {"securedSubject": [{"source": "user_name", "function": "EQUAL", "targets": ["test-user"]}]}}`
- **THEN** `GET /v1/settings/platform/global` answers `analytics.securedSubject` with that one rule

### Requirement: Write visible on return
Core SHALL apply a successful Configuration API write or delete to the merged config before answering, so the
next request on that pod sees it; other pods SHALL apply it on the resource event, and every pod SHALL converge on
the next full rebuild.

#### Scenario: New key authenticates at once
- **WHEN** an admin sends `PUT /v1/keys/platform/test-key-auth` with `{"key":"secret-auth-roundtrip","project":"projA","roles":["admin"]}`
  and Core answers `200`
- **THEN** `GET /v1/bucket` with `Api-key: secret-auth-roundtrip` answers `200`

### Requirement: Invalid entity policy
On a rebuild, Core SHALL skip a blob that fails to parse or decrypt and record it as an invalid entity, in every
mode: `config.onInvalidEntity` does not apply to it. A semantic violation (duplicate deployment id, rebuild invariant)
SHALL, under `config.onInvalidEntity: abort` (default), fail the rebuild and keep the previous config; under `skip` it
SHALL drop that entity alone and record it. A dangling reference is not one: Dangling interceptor reference and
plugin-registry give its outcome.

#### Scenario: Malformed blob skipped under abort
- **WHEN** the blob `models/platform/broken-blob-model` holds `{ this is not json ` and the config reloads with
  `config.onInvalidEntity` unset
- **THEN** the reload answers `200`, the other entities load, and the broken model is recorded as invalid

#### Scenario: Invalid router recorded under skip
- **WHEN** the blob `routers/platform/r-bad` declares `interceptors: ["i1"]` (written to storage directly, not
  through the Configuration API) and the config reloads with `config.onInvalidEntity: skip`
- **THEN** the other entities load, `r-bad` is not a deployment, `GET /v1/admin/health/config` lists
  `routers/platform/r-bad` among the skipped entities, and `GET /v1/routers/platform/r-bad` answers `200` with
  `status: "invalid"`

### Requirement: Dangling interceptor reference
A model interceptor that does not resolve (a dangling reference) SHALL be checked on every write and on every rebuild,
whatever `config.onInvalidEntity`. A checked model SHALL be dropped alone and recorded as an invalid entity, and stay
so until every reference resolves; it never fails the rebuild. A write SHALL answer `422`, or be accepted and recorded
when it carries `softValidation=true` (Soft validation). Creating the interceptor SHALL bring the model back within
seconds.

#### Scenario: Strict write
- **WHEN** whatever `config.onInvalidEntity`, an admin sends `PUT /v1/models/platform/m` with
  `interceptors: ["unknown-interceptor"]` and no `softValidation` parameter
- **THEN** Core answers `422` with warning `interceptors[0]` and writes nothing; the same `PUT` with
  `?softValidation=false` answers the same

#### Scenario: Soft write under skip
- **WHEN** `config.onInvalidEntity: skip` and an admin sends
  `PUT /v1/models/platform/soft-cr-invalid?softValidation=true` with `interceptors: ["unknown-interceptor"]`
- **THEN** Core answers `200` with an `ETag`, the model is not a deployment, its GET answers `status: "invalid"` with
  warning `interceptors[0]`, and `GET /v1/admin/health/config` answers `status: "degraded"`

#### Scenario: Soft write under abort
- **WHEN** `config.onInvalidEntity: abort` and an admin sends the same `PUT` with `?softValidation=true`
- **THEN** Core answers `200` with an `ETag`, the model is not a deployment, its GET answers `status: "invalid"` with
  warning `interceptors[0]`, and `GET /v1/admin/health/config` answers `status: "degraded"`

#### Scenario: Soft write survives a rebuild
- **WHEN** the model of the previous scenario is recorded, whatever `config.onInvalidEntity`, and an admin sends
  `POST /v1/ops/config/reload`
- **THEN** the reload answers `200`, the model is still not a deployment, and its GET still answers
  `status: "invalid"` with warning `interceptors[0]`

#### Scenario: Rebuild under skip
- **WHEN** `config.onInvalidEntity: skip`, a blob model references interceptor `unknown-interceptor`, and the config
  reloads
- **THEN** the reload answers `200`, the other entities load, the model is not a deployment, its GET answers
  `status: "invalid"` with warning `interceptors[0]`, and the health endpoint lists `models/platform/<name>` as skipped

#### Scenario: Rebuild under abort
- **WHEN** `config.onInvalidEntity: abort`, a blob model references interceptor `unknown-interceptor`, and the config
  reloads
- **THEN** the reload answers `200`, the other entities load, the model is not a deployment, its GET answers
  `status: "invalid"` with warning `interceptors[0]`, and the health endpoint lists `models/platform/<name>` as skipped

#### Scenario: File model under abort
- **WHEN** `config.onInvalidEntity: abort` and the file config declares a model that references a missing interceptor
- **THEN** Core starts, the other models are served, the model is not listed by `GET /openai/models`, and the health
  endpoint lists `models/platform/<name>` as skipped

#### Scenario: Other violations still abort
- **WHEN** `config.onInvalidEntity: abort`, a blob model with a dangling interceptor reference also sets
  `pricing.cacheRead` with a `pricing.unit` other than `token`, and an admin sends `POST /v1/ops/config/reload`
- **THEN** Core answers `500` and keeps the previous config

#### Scenario: Apply under abort with soft writes
- **WHEN** `config.onInvalidEntity: abort` and an admin sends `POST /v1/admin/apply?softValidation=true` with
  `precheck: false` and a `Model` referencing a missing interceptor
- **THEN** Core answers `200` with that result `APPLIED_INVALID`, the model is not a deployment, and its GET answers
  `status: "invalid"`

#### Scenario: Validate with soft writes
- **WHEN** whatever `config.onInvalidEntity`, an admin sends `POST /v1/admin/validate?softValidation=true` with a
  `Model` referencing a missing interceptor
- **THEN** Core answers `200` with that result `VALID`, and the model is not written

#### Scenario: Interceptor delete under abort
- **WHEN** `config.onInvalidEntity: abort`, interceptor `i1` and a model `m` that references it exist, and an admin
  sends `DELETE /v1/interceptors/platform/i1`
- **THEN** Core answers `204`, `m` is not a deployment, and its GET answers `status: "invalid"` with warning
  `interceptors[0]`

#### Scenario: Interceptor created later
- **WHEN** whatever `config.onInvalidEntity`, model `m` was written with `softValidation=true` for the missing
  interceptor `i2`, and an admin sends `PUT /v1/interceptors/platform/i2` with a valid interceptor
- **THEN** within a few seconds, with no reload request, `m` is a deployment again, its GET answers `status: "valid"`,
  `GET /openai/models` lists it under its short name `m`, and the health endpoint answers `status: "ok"`

#### Scenario: Interceptor deleted and created again
- **WHEN** `m` was recorded as invalid by the `DELETE` of its interceptor `i1`, and an admin sends
  `PUT /v1/interceptors/platform/i1` with a valid interceptor
- **THEN** within a few seconds, with no reload request, `m` is a deployment again and its GET answers
  `status: "valid"`

### Requirement: Invalid entity on read
For a recorded invalid entity, per-entity GET SHALL answer `200` with the stored payload's fields minus every
encrypted field, `name` (the simple name), `status: "invalid"` and `validationWarnings` as
`[{"field": ..., "message": ...}]`. A record SHALL clear on the first rebuild that accepts the entity.

#### Scenario: Malformed blob read
- **WHEN** an admin sends `GET /v1/models/platform/broken-get-model` for a blob holding `not json at all`
- **THEN** Core answers `200` with `name: "broken-get-model"`, `status: "invalid"` and a non-empty
  `validationWarnings` array, and no `source` field

#### Scenario: Fixed blob clears
- **WHEN** the same blob is replaced by a valid model and the config reloads
- **THEN** the GET answers `status: "valid"` and the health endpoint answers `status: "ok"` with `skipped: []`

### Requirement: Config health endpoint
Core SHALL serve `GET /v1/admin/health/config` to admins only, answering `200`
`{"status": "ok"|"degraded", "skipped": [{"id": "<canonical id>", "reason": "<reason>"}]}`, `degraded` whenever an
invalid entity is recorded; a non-admin SHALL get `403`. `id` SHALL always be the canonical id
`<type>/platform/<name>`, also for a file entity, which has no blob at that id.

#### Scenario: Degraded on a parse failure
- **WHEN** the blob `models/platform/broken-health-model` holds `garbage` and the config reloads
- **THEN** the endpoint answers `status: "degraded"` with a `skipped` entry `id: "models/platform/broken-health-model"`
  whose `reason` contains `parse`

### Requirement: Config resource URLs
Core SHALL serve config entities at the config entity URLs request-routing maps to the config entity API
(`/v1/{type}/{bucket}/{name}` and `/v1/metadata/{type}/{bucket}/{path}`, `name` percent-decoded). A `(type, bucket)`
pair outside the binding (every config type binds only `platform`) SHALL answer `404` with no body, before
authorization.

#### Scenario: Unbound bucket
- **WHEN** any caller sends `GET /v1/keys/public/foo`
- **THEN** Core answers `404` with an empty body

### Requirement: Admin role for config
Core SHALL require the admin role for every method on the `platform` bucket of the Configuration API, the metadata
listing, `/v1/admin/*` and the file migration: the caller is admin as resource-access-control defines it (matches
`access.admin.rules`, not a per-request key). A denial SHALL answer `403` `Forbidden`.

#### Scenario: Non-admin write
- **WHEN** a caller without the `admin` role sends `PUT /v1/interceptors/platform/x` with a valid body
- **THEN** Core answers `403` and writes nothing

### Requirement: Empty admin rules deny all
Failing closed where the resource rule would match everyone, an empty `access.admin.rules` SHALL deny everyone the
admin surfaces above; leaving the field out keeps the built-in default (resource-access-control).

#### Scenario: Fail closed on empty rules
- **WHEN** `access.admin.rules` is `[]` and a caller with role `admin` sends `GET /v1/models/platform/m` or
  `POST /v1/admin/apply`
- **THEN** Core answers `403`

### Requirement: Per-entity GET is blob-only
`GET /v1/{type}/platform/{name}` SHALL answer from the stored blob only: `200` with the entity JSON plus
`name: "<name>"` and `status: "valid"` and an `ETag` header, `404` when no blob exists (including file-only
entities) or `name` is empty. An `If-None-Match` matching the blob's ETag SHALL answer `304` with no body.

#### Scenario: File entity not addressable
- **WHEN** an admin sends `GET /v1/models/platform/test-model-v1` and `test-model-v1` exists only in the file
- **THEN** Core answers `404`

#### Scenario: Conditional GET
- **WHEN** an admin sends `GET /v1/models/platform/cond-304` with `If-None-Match` set to the ETag the creating
  `PUT` returned
- **THEN** Core answers `304` with an empty body; with `If-None-Match: "stale-etag"` it answers `200` with the full
  body

### Requirement: Secrets masked on read
No Configuration API read SHALL return a secret: key `key`, upstream and interface `key` and `secretExtraData` are
omitted; for applications and toolsets `auth_settings.client_secret` and `code_verifier` are removed and an admin
gets `client_secret_hint` instead.

#### Scenario: Route secret not returned
- **WHEN** a route with `upstreams: [{"endpoint": "...", "key": "route-secret-1"}]` is applied
- **THEN** `GET /v1/routes/platform/<name>` has no upstream `key`

### Requirement: Secrets encrypted at rest
Secrets SHALL be stored in the blob encrypted, never as plaintext: key `key` and upstream and interface `key` and
`secretExtraData` as `ENC[...]`; application and toolset `auth_settings.client_secret` and `code_verifier` as bare
base64 ciphertext, without the `ENC[` prefix.

#### Scenario: Route secret at rest
- **WHEN** a route with `upstreams: [{"endpoint": "...", "key": "route-secret-1"}]` is applied
- **THEN** the stored blob contains `ENC[` and not `route-secret-1`, and the merged route holds `route-secret-1`

### Requirement: PUT upsert and conditional headers
`PUT /v1/{type}/platform/{name}` SHALL create or replace the entity and answer `200` `{"name": "<name>"}` with an
`ETag` header. `If-None-Match: *` SHALL answer `412` when the blob exists; `If-Match: <etag>` SHALL answer `412`
when it differs from the stored ETag; a `412` SHALL write nothing.

#### Scenario: Create-only gate
- **WHEN** an admin sends `PUT /v1/models/platform/cond-exists` with `If-None-Match: *` twice
- **THEN** the first answers `200`, the second `412`

#### Scenario: Compare-and-swap
- **WHEN** an admin sends `PUT /v1/models/platform/cond-cas-ok` with `If-Match` equal to the current ETag and a new
  endpoint
- **THEN** Core answers `200` with a different `ETag`; with `If-Match: "wrong-etag"` it answers `412`

### Requirement: Write request rejected with 400
A config `PUT` SHALL answer `400` and write nothing when the body is empty (`Request body must not be empty`), is not
JSON (`Invalid JSON at line <l>, column <c>`, never echoing the body), is not a JSON object, or does not bind to the
entity type, and a `PUT` or `DELETE` SHALL answer `400` when `name` is empty, ends with `/` or does not match
`^[A-Za-z0-9._%:@\[\]()-]+$` (toolsets: `^[A-Za-z0-9-_]+$`).

#### Scenario: Empty body rejected
- **WHEN** an admin sends `PUT /v1/interceptors/platform/test-interceptor-keep` with an empty body
- **THEN** Core answers `400` and the stored interceptor is unchanged

### Requirement: Omitted secret preserved
On a `PUT` that replaces an existing model, key or route, a secret field that is absent or `null` in the body SHALL
keep the stored value; any string SHALL be taken as the new secret. When a secret that would be kept cannot be
decrypted, Core SHALL answer `400` naming the field and the upstream, and write nothing.

#### Scenario: Key update without the secret
- **WHEN** key `test-key-preserve` holds secret `secret-preserve` and an admin sends `PUT` with
  `{"project": "projB", "roles": ["admin"]}`
- **THEN** Core answers `200` and `Api-key: secret-preserve` still authenticates

#### Scenario: Model update that would keep an unreadable key
- **WHEN** a model with two upstreams is stored and the `key` of `upstreams[0]` cannot be decrypted, and an admin sends
  `PUT` with a changed `display_name` and no `key` on either upstream
- **THEN** Core answers `400` with a message naming `upstreams[0].key`, the model's ETag is unchanged, and `GET` on the
  model still returns the old `display_name`

#### Scenario: New key replaces an unreadable one
- **WHEN** the same model is sent with a `key` on `upstreams[0]` and none on `upstreams[1]`, whose stored key can be
  decrypted
- **THEN** Core answers `200`, and both upstreams authenticate with their keys: the new one and the stored one

#### Scenario: Key update that would keep an unreadable secret
- **WHEN** the secret of key `test-key-unreadable` cannot be decrypted and an admin sends `PUT` without `key`
- **THEN** Core answers `400` naming `key`, and a `PUT` with a new `key` then answers `200` and `Api-key: <new>`
  authenticates

### Requirement: Key secrets
A key `PUT` SHALL answer `400` when the merged `key` is blank, `project` is blank or no `role`/`roles` is set, and
`409`, without echoing the secret, when another key (blob or file) already uses a changed secret. A secret change SHALL revoke the old secret; a key `DELETE` SHALL revoke the
deleted secret before answering `204`.

#### Scenario: Duplicate secret
- **WHEN** key `test-key-dup-a` uses `secret-dup-409` and an admin sends `PUT /v1/keys/platform/test-key-dup-b` with
  the same `key`
- **THEN** Core answers `409` with a body not containing `secret-dup-409`, and `test-key-dup-b` answers `404`

#### Scenario: Rotation revokes the old secret
- **WHEN** an admin re-`PUT`s `test-key-rotate` changing `key` from `secret-rotate-old` to `secret-rotate-new`
- **THEN** `Api-key: secret-rotate-old` gets `401` and `Api-key: secret-rotate-new` gets `200`

### Requirement: Deployment id uniqueness on write
A `PUT` of a model, interceptor, router, application or toolset SHALL answer `409`
`Deployment ID '<name>' is already used by a different entity` when a deployment of another of those types already
has that name in the merged config.

#### Scenario: Model name taken by an application
- **WHEN** the merged config has application `x` and an admin sends `PUT /v1/models/platform/x`
- **THEN** Core answers `409` and writes nothing

#### Scenario: Router name taken by a model
- **WHEN** the merged config has model `gpt-4` and an admin sends `PUT /v1/routers/platform/gpt-4`
- **THEN** Core answers `409` and writes nothing

#### Scenario: Model name taken by a router
- **WHEN** the merged config has router `r1` and an admin sends `PUT /v1/models/platform/r1`
- **THEN** Core answers `409` and writes nothing

### Requirement: Schema id on write
A `schemas` or `catalog_schemas` `PUT` SHALL answer `400` when the body has no non-blank `$id`, and `409` when it
changes the `$id` of an existing blob or uses a `$id` another schema of that type already has.

#### Scenario: $id change rejected
- **WHEN** schema blob `s1` has `$id` `https://a/x` and an admin sends `PUT /v1/schemas/platform/s1` with `$id`
  `https://a/y`
- **THEN** Core answers `409`

### Requirement: Write rejected with 422
A config `PUT` SHALL answer `422` `{"validationWarnings": [{"field": ..., "message": ...}]}` and write nothing when a
model breaks a rebuild invariant (pricing, interfaces, translator refs, catalog properties) or, unless
`softValidation=true`, references an interceptor absent from the merged config; when a router breaks a write rule of
router-deployment; when a translator or an `overridePaths` entry is invalid, always; and when a plugin declaration
fails as plugin-registry defines.

#### Scenario: Unknown interceptor
- **WHEN** an admin sends `PUT /v1/models/platform/cr-unknown` with `interceptors: ["unknown-interceptor"]` and no
  such interceptor exists
- **THEN** Core answers `422` with one warning, `field: "interceptors[0]"`, whose `message` contains
  `unknown-interceptor`, and `GET` on the model answers `404`

#### Scenario: Two unknown interceptors
- **WHEN** the model references two missing interceptors
- **THEN** the warnings are `interceptors[0]` and `interceptors[1]`

#### Scenario: Plugin with rejected settings
- **WHEN** an admin sends `PUT /v1/plugins/platform/p1` with settings its loaded provider rejects
- **THEN** Core answers `422` with a warning whose `field` starts with `settings`, and `GET` on the plugin answers
  `404`

#### Scenario: Router with interceptors rejected on write
- **WHEN** an admin sends `PUT /v1/routers/platform/r-bad` with `{"baseUrl": "http://localhost:4848", "interfaces":
  {"openaiChatCompletions": {}}, "interceptors": ["i1"]}`
- **THEN** Core answers `422` with one warning on `interceptors` whose message contains `A router declares no
  interceptors`, and `GET /v1/routers/platform/r-bad` answers `404`

#### Scenario: Router with a translator mismatch rejected on write
- **WHEN** an admin sends `PUT /v1/routers/platform/r-bad` with `{"baseUrl": "http://localhost:4848", "interfaces":
  {"openaiChatCompletions": {}, "anthropicMessages": {"translator": {"out": "openaiChatCompletions", "baseUrl":
  "http://t"}}}}`
- **THEN** Core answers `422` with a body containing `requires mode 'translator'`

#### Scenario: Typed router properties rejected on write
- **WHEN** an admin sends a typed router whose `applicationProperties` break its schema with `?softValidation=true`
- **THEN** Core answers `422` and writes nothing

### Requirement: Soft validation
A config `PUT`, `/v1/admin/validate` and `/v1/admin/apply` SHALL take the query parameter `softValidation`, `true` or
`false` (default `false`); another value SHALL answer `400` and write nothing. With `true`, a write whose only failure
is a dangling reference (a model's interceptor, a plugin's type) SHALL be written and answer `200`; validate admits it
as `VALID`. Rebuild invariants SHALL still answer `422`. The setting `config.write.softValidation` SHALL have no
effect.

#### Scenario: Soft mode still rejects invariants
- **WHEN** an admin sends `PUT /v1/models/platform/m?softValidation=true` with `interfaces:
  {"openaiChatCompletions": {}}` and no `base_url`
- **THEN** Core answers `422` with a body containing `interfaces.openaiChatCompletions` and `declares no base_url`,
  and nothing is written

#### Scenario: Value that is not a boolean
- **WHEN** an admin sends `PUT /v1/models/platform/m?softValidation=yes` with a valid model
- **THEN** Core answers `400` and `GET /v1/models/platform/m` answers `404`

#### Scenario: Removed setting has no effect
- **WHEN** the settings file sets `config.write.softValidation: true` and an admin sends
  `PUT /v1/models/platform/m` with `interceptors: ["unknown-interceptor"]` and no `softValidation` parameter
- **THEN** Core answers `422` and writes nothing

#### Scenario: Validate admits what apply records
- **WHEN** an admin sends the same body, a `Model` referencing a missing interceptor, with `softValidation=true` to
  `POST /v1/admin/validate` and then to `POST /v1/admin/apply` with `precheck: true`
- **THEN** validate answers `200` with `VALID`, and apply answers `200` with `APPLIED_INVALID`

### Requirement: Route upstream key on write
A route upstream whose `authType` is not `API_KEY` SHALL have a `key`. A route `PUT`, and a `Route` entry of
`/v1/admin/validate` or `/v1/admin/apply`, that breaks this SHALL be refused and write nothing. A `PUT` that replaces a
stored route and omits the key keeps the stored one (see Omitted secret preserved) and passes, unless the stored key
cannot be decrypted, which answers `400`.

#### Scenario: Bearer route without a key
- **WHEN** an admin sends `PUT /v1/routes/platform/bearer-nokey` with `If-None-Match: *` and
  `upstreams: [{"endpoint": "http://localhost:7001", "authType": "BEARER"}]`
- **THEN** Core answers `422` with one warning, `field: "upstreams[0].authType"`, whose `message` contains
  `requires a key`, and `GET` on the route answers `404`; the same `PUT` with a `key` added then answers `200`

#### Scenario: Custom header route without a key
- **WHEN** the upstream declares `authType: {"type": "CUSTOM_HEADER", "headerName": "X-Api-Token"}` and no `key`
- **THEN** Core answers `422` with the same warning field

#### Scenario: Update without the key
- **WHEN** a route with a `BEARER` upstream and a `key` is stored and an admin sends a `PUT` for it that omits the `key`
- **THEN** Core answers `200` and `GET` on the route answers `200`

#### Scenario: Update without the key when the stored key is unreadable
- **WHEN** the stored `key` of that route cannot be decrypted and an admin sends a `PUT` for it that omits the `key`
- **THEN** Core answers `400` naming `upstreams[0].key` and the stored route is unchanged

#### Scenario: Validate
- **WHEN** an admin validates a `Route` with a `BEARER` upstream and no `key`, with `"precheck": false`
- **THEN** Core answers `200` with `valid: 0`, `failed: 1`, that result `FAILED` with an `error` containing
  `requires a key`, and the route is not written

#### Scenario: Apply
- **WHEN** an admin applies with `"precheck": false` a valid `Interceptor` and a `Route` with a `BEARER` upstream and
  no `key`
- **THEN** Core answers `200` with `applied: 1`, `failed: 1`, the route result `FAILED`, the interceptor answers `200`
  on `GET` and the route answers `404`

### Requirement: POST and DELETE on entity URLs
`POST` on a config entity URL SHALL, once the caller is authorized, answer `405` with body `Not implemented` and
`Allow: GET, PUT, DELETE`; an unauthorized `POST` gets `403`. `DELETE` SHALL answer `204` after removing the blob,
`404` when no blob exists and `412` on an `If-Match` mismatch; `DELETE /v1/settings/platform/global` SHALL answer
`204` whether or not the blob exists.

#### Scenario: POST on a model URL
- **WHEN** an admin sends `POST /v1/models/platform/any-name`
- **THEN** Core answers `405` with body `Not implemented` and `Allow` listing `GET`, `PUT` and `DELETE`

#### Scenario: POST on a policy
- **WHEN** an admin sends `POST /v1/policies/platform/post`
- **THEN** Core answers `405` with `Allow: GET, PUT, DELETE`

#### Scenario: POST by a non-admin
- **WHEN** a caller without the admin role sends `POST /v1/models/platform/any-name`
- **THEN** Core answers `403`

#### Scenario: Delete a missing role
- **WHEN** an admin sends `DELETE /v1/roles/platform/none`
- **THEN** Core answers `404`

### Requirement: Settings singleton URL
`/v1/settings/platform/global` SHALL be the only settings entity: another name SHALL answer `404` on `GET`, `PUT` and
`DELETE`, and `POST` SHALL answer `405`.
`GET` SHALL answer `404` while no settings blob exists, else `200` with the five fields, `name: "global"` and
`status: "valid"`. A `PUT` SHALL drop unknown fields and answer `400` on an invalid `rateLimitSchedule`,
`spendingLimits` or `analytics` (see "Secured subject validation"), writing nothing.

#### Scenario: Unknown field dropped
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{"globalInterceptors": ["q"], "extraField": "ignored"}`
- **THEN** Core answers `200` and the GET has one global interceptor and no `extraField`

#### Scenario: Unknown spending limit mode
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{"spendingLimits": {"mode": "strict"}}`
- **THEN** Core answers `400`

#### Scenario: Invalid default cost object
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{"spendingLimits": {"defaultCostObject": "a/b"}}`
- **THEN** Core answers `400`

### Requirement: Secured subject validation
A settings `PUT` SHALL treat `analytics.securedSubject` as invalid when it is `null`, or when a rule has no `source` or
`function`, has empty targets for a function other than `TRUE` and `FALSE`, or has a `REGEX` target that doesn't
compile. An empty list SHALL be valid.

#### Scenario: Secured subject rule with an invalid pattern
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with
  `{"analytics": {"securedSubject": [{"source": "user_name", "function": "REGEX", "targets": ["("]}]}}`
- **THEN** Core answers `400`

#### Scenario: Secured subject rule without a source
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with
  `{"analytics": {"securedSubject": [{"function": "EQUAL", "targets": ["test-user"]}]}}`
- **THEN** Core answers `400`

#### Scenario: Null secured subject
- **WHEN** an admin sends `PUT /v1/settings/platform/global` with `{"analytics": {"securedSubject": null}}`
- **THEN** Core answers `400`

### Requirement: Metadata listing
`GET /v1/metadata/{type}/platform/{path}` SHALL list the stored blobs only, as the Resource API folder metadata
(`nodeType`, `items` with `name`, `resourceType` like `MODEL`, `bucket`, `nextToken` when more pages exist), honoring
`token`, `limit` (default `100`, `0`..`1000`) and `recursive` (default `false`). A bad query SHALL answer `400` and a
missing folder `404`.

#### Scenario: File entries not listed
- **WHEN** an admin sends `GET /v1/metadata/models/platform/` while `test-model-v1` exists only in the file
- **THEN** no item is named `test-model-v1`

#### Scenario: Limit out of range
- **WHEN** an admin sends `GET /v1/metadata/models/platform/?limit=1001`
- **THEN** Core answers `400`

### Requirement: Metadata listing is GET only
On a metadata URL with a bound `(type, bucket)` pair, `POST`, `PUT` and `DELETE` SHALL answer `405` with body
`Not implemented` and `Allow: GET` before authorization, and type `settings` SHALL answer the same `405` to an
authorized `GET`. `HEAD` and `PATCH` are not routed to the metadata API and fall through to the config routes
(request-routing).

#### Scenario: PUT on model metadata
- **WHEN** a caller without the admin role sends `PUT /v1/metadata/models/platform/`
- **THEN** Core answers `405` with `Allow: GET`

#### Scenario: Settings metadata
- **WHEN** an admin sends `GET /v1/metadata/settings/platform/`
- **THEN** Core answers `405` with `Allow: GET`

### Requirement: Admin-managed application and toolset fields
For an application's `app_identity`, `allow_user_external_services` and `analyticsSecured`, and a toolset's
`analyticsSecured`, a config-API `PUT` to `platform` and an admin apply SHALL take the body value (absent clears it);
an admin `PUT` to `public` SHALL take the fields present and keep the absent ones. A move by a DIAL admin SHALL keep the
source's `analyticsSecured`. Every other write SHALL keep the stored values on update and drop them on create.

#### Scenario: Omitted fields survive an admin edit
- **WHEN** an admin applied app `applications/public/gov-edit-app` with `app_identity` and
  `allow_user_external_services: true`, then sends `PUT /v1/applications/public/gov-edit-app` without either field
- **THEN** both values are unchanged

#### Scenario: User-bucket write drops them
- **WHEN** a user creates an application in their own bucket with `app_identity` and `allow_user_external_services`
- **THEN** a GET of it contains neither field

#### Scenario: User sets analyticsSecured on their own application
- **WHEN** a user creates application `applications/<own bucket>/my-app` with `analyticsSecured: true`, and a caller
  that is not secured calls it
- **THEN** a GET of it has no `analytics_secured` (the field is left out when `false`), and its analytics row has its
  `request.body`

#### Scenario: User sets analyticsSecured on their own toolset
- **WHEN** a user creates toolset `toolsets/<own bucket>/my-tools` with `analyticsSecured: true`
- **THEN** a GET of it has no `analytics_secured`

#### Scenario: Admin sets analyticsSecured on a public toolset
- **WHEN** an admin sends `PUT /v1/toolsets/public/conf-tools` with `analyticsSecured: true`
- **THEN** a GET of it has `analytics_secured: true`

#### Scenario: User edit keeps an admin's flag
- **WHEN** an admin set `analyticsSecured: true` on `applications/public/conf-app`, and a user allowed to write it
  sends `PUT /v1/applications/public/conf-app` with `analyticsSecured: false`
- **THEN** a GET of it has `analytics_secured: true`

#### Scenario: Admin move keeps analyticsSecured
- **WHEN** an admin set `analyticsSecured: true` on `applications/public/conf-app` and moves it to
  `applications/public/conf-app-v2` with `POST /v1/ops/resource/move`
- **THEN** a GET of `applications/public/conf-app-v2` has `analytics_secured: true`

#### Scenario: Non-admin move drops analyticsSecured
- **WHEN** an admin set `analyticsSecured: true` on toolset `toolsets/public/conf-tools`, and a user allowed to write
  it moves it within the shared space
- **THEN** a GET of the moved toolset has no `analytics_secured`

### Requirement: External services on write
A Resource-API application `PUT` that omits `external_services` SHALL keep the stored services. When the body has the
field, and on every config-API `PUT` and admin apply, the map SHALL be the desired state: services it drops SHALL be
removed with their application-level credentials. A service that omits `client_secret` while its stored secret cannot
be decrypted SHALL be refused with `400` naming it.

#### Scenario: Partial update keeps services
- **WHEN** an application has `external_services.myapi` and its owner `PUT`s a body without `external_services`
- **THEN** `myapi` is still present afterwards

#### Scenario: Application write that would keep an unreadable service secret
- **WHEN** the stored `client_secret` of `external_services.myapi` cannot be decrypted and its owner `PUT`s the
  application with `myapi` and no `client_secret`
- **THEN** Core answers `400` with a message naming `myapi`, and the stored application is unchanged

### Requirement: Manifest batch request
`POST /v1/admin/validate` and `POST /v1/admin/apply` SHALL take `{"precheck": <bool, default true>, "manifests":
[{"kind", "name", "spec"}]}`. Invalid JSON, a missing `manifests`, a null `kind` (`manifests[<i>].kind must be a
string`) or kind `Bundle` SHALL answer `400`; a non-admin `403`. An unknown kind SHALL fail that entry with
`Unknown kind: <kind>`.

#### Scenario: Missing manifests
- **WHEN** an admin sends `POST /v1/admin/validate` with `{}`
- **THEN** Core answers `400`

#### Scenario: Empty batch
- **WHEN** an admin sends `POST /v1/admin/validate` with `{"manifests": []}`
- **THEN** Core answers `200` `{"valid": 0, "failed": 0, "results": []}`

### Requirement: Manifest names
A manifest `name` SHALL be `<segment>/<bucket>/<name>` with segment `settings`, `schemas`, `catalog_schemas`,
`plugins`, `interceptors`, `translators`, `routers`, `roles`, `keys`, `routes`, `models`, `toolsets`, `applications`,
`packages`, `policies` or `policy_assignments` matching `kind`; bucket `platform`, or `public` for `Application` and `ToolSet`;
one segment matching the entity-name pattern (policies may add one folder). `Settings` SHALL be
`settings/platform/global`.

#### Scenario: Wrong bucket
- **WHEN** a manifest has `kind: "Model"` and `name: "models/public/m"`
- **THEN** that entry fails with `'name' bucket segment must be 'platform', got 'public'`

#### Scenario: Plugin manifest
- **WHEN** a manifest has `kind: "Plugin"` and `name: "plugins/platform/p1"` with a valid `spec`
- **THEN** that entry is accepted

#### Scenario: Router manifest in the public bucket
- **WHEN** a manifest has `kind: "Router"` and `name: "routers/public/r"`
- **THEN** that entry fails with `'name' bucket segment must be 'platform', got 'public'`

#### Scenario: Package manifest with a folder
- **WHEN** a manifest has `kind: "Package"` and `name: "packages/platform/team/p"`
- **THEN** that entry fails and nothing is written

### Requirement: Batch dependency order
Core SHALL process a batch in kind order `Settings`, `Schema`/`CatalogSchema`, `Plugin`, `Translator`,
`Interceptor`, `Router`, `Role`, `Route`, `Model`, `ToolSet`, `Application`, `Package`, `Policy`, `Key`,
`PolicyAssignment`
(input order within a kind), report results in that order, and resolve each entry's references against the merged
config plus the batch's earlier accepted entries.

#### Scenario: Model before its interceptor in the input
- **WHEN** a batch lists a `Model` referencing interceptor `i1` before the `Interceptor` `interceptors/platform/i1`
- **THEN** both entries are accepted

#### Scenario: Plugin reported before the translator
- **WHEN** a batch lists a `Translator` before a `Plugin`
- **THEN** the results list the `Plugin` entry first

#### Scenario: Router applied with its in-batch translator
- **WHEN** an admin applies, in this input order, a `Model`, then a `Router` `routers/platform/r-batch` with
  `{"baseUrl": "http://localhost:4848", "interfaces": {"openaiChatCompletions": {}, "anthropicMessages": {"mode":
  "translator", "translator": "t-batch"}}}`, then the `Translator` `translators/platform/t-batch` converting
  `anthropicMessages` to `openaiChatCompletions`
- **THEN** Core answers `200` with all `APPLIED`, results ordered translator, router, model, and
  `GET /v1/routers/platform/r-batch` answers `200`

#### Scenario: Policy before its package in the input
- **WHEN** a batch lists a `Policy` with `object` `"@engineering"` before the `Package` `packages/platform/engineering`
- **THEN** both entries are accepted and the results list the `Package` entry first

#### Scenario: Key before the policy it is bound to in the input
- **WHEN** a batch lists a `Key` with `"budget": {"policy": "IMF/apps", "costObject": "IMF"}` before the `Policy`
  `policies/platform/IMF/apps`
- **THEN** both entries are `APPLIED`, and the results list the `Policy` entry first

### Requirement: Validate endpoint
`/v1/admin/validate` SHALL write nothing and answer `{"valid": <n>, "failed": <n>, "results": [{"entityId", "status",
"error"}]}` with status `VALID` or `FAILED`, predicting the answer of `/v1/admin/apply` to the same body. With
`precheck` true and any failure it SHALL answer `422` with every `VALID` entry turned `SKIPPED`, as apply with
`precheck` does; otherwise `200`. `valid` counts `VALID` entries only, so a `SKIPPED` entry counts in neither.

#### Scenario: Dangling reference with precheck
- **WHEN** an admin validates one `Model` referencing a missing interceptor
- **THEN** Core answers `422` with `valid: 0`, `failed: 1`, that result `FAILED`, and the model is not written

#### Scenario: Dangling reference without precheck
- **WHEN** the same body carries `"precheck": false`
- **THEN** Core answers `200` with `valid: 0`, `failed: 1`, status `FAILED`, and the model is not written

#### Scenario: Router manifest with a legacy endpoint fails
- **WHEN** an admin validates one `Router` manifest `routers/platform/r-bad` whose spec has `endpoint:
  http://router/chat` and `interfaces.openaiChatCompletions: {}`
- **THEN** that result is `FAILED` with an error containing `A router declares interfaces, not endpoint`, and
  `POST /v1/admin/apply` with the same body and `"precheck": false` answers the same result and writes nothing

#### Scenario: Model manifest named after a file router fails
- **WHEN** an admin validates one `Model` manifest `models/platform/r1` while the file defines router `r1`
- **THEN** that result is `FAILED` with error `Deployment ID 'r1' is already used by a different entity`

### Requirement: Apply with precheck
`/v1/admin/apply` with `precheck` true SHALL validate the whole batch first; on any failure it SHALL write nothing and
answer `422` `{"applied": 0, "failed": <n>, "results": [...]}` with failures `FAILED` (with `error`) and the rest
`SKIPPED`. Otherwise it SHALL write the entries and answer `200` with the result of each write.

#### Scenario: Mixed batch rejected atomically
- **WHEN** an admin applies a valid `Interceptor` and a `Model` referencing a missing interceptor
- **THEN** Core answers `422` with one `FAILED` and one `SKIPPED`, and neither entity answers `200` on GET

#### Scenario: All kinds applied
- **WHEN** an admin applies an `Interceptor`, a `Model` referencing it and `Settings` `settings/platform/global`
- **THEN** Core answers `200` with `applied: 3`, `failed: 0`, all `APPLIED`, and both entities answer `200` on GET

### Requirement: Apply partial failure
With `precheck: false`, `/v1/admin/apply` SHALL write each accepted entry and skip each failing one, answering `200`
with `applied` counting `APPLIED` and `APPLIED_INVALID` and `failed` counting `FAILED`. With `softValidation=true` a
model whose only failure is an unresolved interceptor reference, and a plugin whose only failure is an unknown type,
SHALL be written as `APPLIED_INVALID`.

#### Scenario: One good, one bad
- **WHEN** an admin applies with `"precheck": false` a valid model and a model referencing interceptor `does-not-exist`
- **THEN** Core answers `200` with `applied: 1`, `failed: 1`; the good model answers `200` on GET and the bad `404`

#### Scenario: One good, one dangling, with the parameter
- **WHEN** an admin applies with `"precheck": false` and `softValidation=true` a valid model and a model referencing
  interceptor `does-not-exist`
- **THEN** Core answers `200` with `applied: 2`, `failed: 0`, the second result `APPLIED_INVALID`

### Requirement: File config inspection
Core SHALL serve `GET /v1/admin/config/file/{type}[/{name}]` from the file config alone, to admins:
`{"items": [{"name": ...}]}` for a type, the entity with `name` and `status: "valid"` for a name, `404` for a missing
name. Type `keys` SHALL answer `403` with body `Access to file-sourced keys via this surface is disabled` for every
caller.

#### Scenario: Keys hidden
- **WHEN** an admin sends `GET /v1/admin/config/file/keys/proxyKey1`
- **THEN** Core answers `403`

### Requirement: File config inspection is GET only
On `/v1/admin/config/file/{type}[/{name}]`, `POST`, `PUT` and `DELETE` SHALL answer `405` with body `Not implemented`
and `Allow: GET` before any authorization check; `HEAD` and `PATCH` fall through to the config routes
(request-routing).

#### Scenario: DELETE on file config
- **WHEN** a caller without the admin role sends `DELETE /v1/admin/config/file/models/test-model-v1`
- **THEN** Core answers `405` with `Allow: GET`

### Requirement: File migration
`POST /v1/admin/config/file/migrate` with `{"types": [...] | ["all"] (default all), "dryRun": <bool, default false>}`
SHALL copy each file entity of those types (`routers` included) missing from the `platform` bucket into a blob
through the apply path, answering `200` `{"results": [{"kind", "resourceUrl", "key", "status", "reason"}]}`. An
unsupported type SHALL answer `400`; a non-admin `403`. The file is not changed.

#### Scenario: Models migrated, then skipped
- **WHEN** an admin sends `{"types": ["models"]}` twice
- **THEN** the first answer has `resourceUrl: "models/platform/test-model-v1"`, `key: "test-model-v1"`, `status:
  "migrated"`; the second has every status `skipped` with reason `already in blob`

#### Scenario: Unsupported type
- **WHEN** an admin sends `{"types": ["not-a-real-type"]}`
- **THEN** Core answers `400`

#### Scenario: File router migrated
- **WHEN** the file defines router `r1` and an admin sends `{"types": ["routers"]}`
- **THEN** the answer has `resourceUrl: "routers/platform/r1"`, `kind: "Router"`, `status: "migrated"`, and
  `GET /v1/routers/platform/r1` answers `200`

### Requirement: Migration dry run
With `dryRun: true` the migration SHALL write nothing and report `would_migrate`, `would_skip` or `would_fail`
instead of `migrated`, `skipped` or `failed`.

#### Scenario: Dry run of roles
- **WHEN** an admin sends `{"types": ["roles"], "dryRun": true}`
- **THEN** the result for `roles/platform/default` is `would_migrate` and `GET /v1/roles/platform/default` answers
  `404`

### Requirement: Key migration naming
Core SHALL migrate a file key to blob name `<name>` when the key has `"id": "keys/platform/<name>"`, else to
`<project lowercased>-<first 12 hex of sha256(secret)>`, or the hash alone when the project does not match the
entity-name pattern, skip it when a blob key already holds that secret, fail it when another secret holds that name,
and never report the secret: key results carry no `key`.

#### Scenario: Migrated key authenticates
- **WHEN** an admin migrates `{"types": ["keys"]}` with file key `proxyKey1` of project `EPM-RTC-GPT`
- **THEN** the result is `migrated` with `resourceUrl: "keys/platform/epm-rtc-gpt-<hash>"` and no `key` field, the
  blob GET answers `project: "EPM-RTC-GPT"`, and `Api-key: proxyKey1` still authenticates

#### Scenario: Migrated key keeps its id
- **WHEN** an admin migrates `{"types": ["keys"]}` with file key `proxyKey1` that has `"id": "keys/platform/imf-app"`
- **THEN** the result is `migrated` with `resourceUrl: "keys/platform/imf-app"`, and the blob key has the file key's
  `budget`

### Requirement: Schema migration naming
Core SHALL migrate a file schema (`schemas` or `catalog_schemas`) to the blob name taken from the last path segment of
its `$id` (the host when the path is empty), skip it when a blob already holds that `$id`, and fail it, with no
`resourceUrl`, when that name does not match the entity-name pattern or equals, ignoring case, another file schema's
or another blob's name. Core SHALL NOT rename a schema to avoid a collision.

#### Scenario: Schema named by its $id
- **WHEN** an admin migrates `{"types": ["schemas"]}` with a file schema whose `$id` is
  `https://mydial.somewhere.com/custom_application_schemas/schema_endpoint`
- **THEN** the result is `migrated` with `resourceUrl: "schemas/platform/schema_endpoint"` and the `$id` as `key`,
  `GET /v1/schemas/platform/schema_endpoint` answers `200`, and a second run reports `skipped` with the same
  `resourceUrl`

#### Scenario: Unusable schema name
- **WHEN** the file schema's `$id` ends in `bad~schema~name`
- **THEN** the result is `failed` with the `$id` as `key` and no `resourceUrl`

### Requirement: Router managed in place
A router written or deleted through the Configuration API SHALL be visible on return as a deployment: after a
`PUT` the router answers requests and is listed by `GET /v1/routers` for a caller its `userRoles` allow; after a
`DELETE` it answers `404` on both.

#### Scenario: Blob router serves at once
- **WHEN** an admin sends `PUT /v1/routers/platform/r-blob` with `{"baseUrl": "http://localhost:4848",
  "userRoles": ["analysts"], "interfaces": {"openaiChatCompletions": {}}}` and Core answers `200`
- **THEN** `GET /v1/routers` by a caller with role `analysts` lists `r-blob`, and
  `POST /openai/deployments/r-blob/chat/completions` by that caller is forwarded to the router

#### Scenario: Deleted router gone at once
- **WHEN** an admin sends `DELETE /v1/routers/platform/r-blob` and Core answers `204`
- **THEN** `GET /v1/routers/r-blob` answers `404`

#### Scenario: Rejected write leaves nothing behind
- **WHEN** an admin's `PUT /v1/routers/platform/r-bad` is answered `422` and the admin retries a valid body with
  `If-None-Match: *`
- **THEN** Core answers `200`

### Requirement: Invalid entity read omits auth-settings secrets
A per-entity GET of a recorded invalid toolset or application SHALL NOT return `client_secret`, `code_verifier` or
`client_secret_hint` from the toolset's `auth_settings` or from the `auth_settings` of each of the application's
`external_services`, and SHALL NOT add a `client_secret_hint` of its own, because the stored value may not decrypt.
This comes on top of the fields "Invalid entity on read" already omits.

#### Scenario: Toolset secret that does not decrypt
- **WHEN** the blob `toolsets/platform/bad-secret-toolset` holds `auth_settings` with `authentication_type: OAUTH`,
  `client_id`, and a `client_secret` and `code_verifier` that the running key cannot decrypt, the config reloads, and
  an admin sends `GET /v1/toolsets/platform/bad-secret-toolset`
- **THEN** Core answers `200` with `status: "invalid"`, `auth_settings.client_id` still present, and no
  `client_secret`, `code_verifier` or `client_secret_hint`; the body contains neither stored ciphertext

#### Scenario: Application external service secret that does not decrypt
- **WHEN** the blob `applications/platform/bad-secret-app` holds `external_services.github.auth_settings` with a
  `client_secret` that the running key cannot decrypt, the config reloads, and an admin sends
  `GET /v1/applications/platform/bad-secret-app`
- **THEN** Core answers `200` with `status: "invalid"`, `external_services.github.display_name` still present, and no
  `client_secret`, `code_verifier` or `client_secret_hint` under `external_services.github.auth_settings`; the body
  does not contain the stored ciphertext

### Requirement: Policy display name
Core SHALL accept an optional string `displayName` on a policy in per-policy PUT and admin manifests. Policy reads SHALL retain a supplied string. Omission or null SHALL leave the policy unnamed;
an empty or whitespace-only string SHALL remain valid. The name SHALL NOT change the policy path or its grants.

#### Scenario: Policy name survives a write and reload
- **WHEN** an admin PUTs a valid policy with `displayName: "Engineering Pro"` and reloads the configuration
- **THEN** GET of the same policy returns that display name and the original policy id

#### Scenario: Policy name applied in a manifest
- **WHEN** an admin validates and applies a valid Policy manifest with `displayName: "Engineering Pro"`
- **THEN** validation and apply succeed and GET of the policy returns that display name

#### Scenario: Unnamed policies remain valid
- **WHEN** an admin writes a valid policy with the name absent, null, empty or whitespace-only
- **THEN** the write succeeds and the policy keeps the same id and grants

### Requirement: External service write with an unreadable secret
An external-service write SHALL succeed when the stored `client_secret` cannot be decrypted and the body supplies a new
`client_secret`; a service also succeeds when it changes `authentication_type` or, in an application `PUT`, is
dropped. An omitted `client_secret` SHALL answer `400` naming the service. A write to one service SHALL NOT
read or change another service's stored secret.

#### Scenario: New secret replaces an unreadable one
- **WHEN** the stored `client_secret` of service `myapi` cannot be decrypted and its owner sends the service `PUT` with a
  new `client_secret`
- **THEN** Core answers `200` and a `GET` of the service now carries a `client_secret_hint`, which it did not before

#### Scenario: Omitted secret
- **WHEN** the same service is sent without `client_secret`
- **THEN** Core answers `400` with a message naming `myapi` and the stored service is unchanged

#### Scenario: Another service of the application is written
- **WHEN** an application has services `bad`, whose secret cannot be decrypted, and `good`, and the owner sends the
  service `PUT` for `good` with a new `client_secret`
- **THEN** Core answers `200`, `good` carries a `client_secret_hint` of the new secret, and `bad` is stored as it was

#### Scenario: Application write drops the unreadable service
- **WHEN** the application `PUT` carries `external_services` without `bad`
- **THEN** Core answers `200` and `bad` is gone

#### Scenario: User-authored service
- **WHEN** the stored secret of a user-authored service cannot be decrypted and its owner sends the `PUT` without
  `client_secret`, and then with a new one
- **THEN** Core answers `400`, and then `200`

### Requirement: Toolset write with an unreadable secret
A toolset `PUT` (Resource API, config API or admin apply) SHALL succeed when the stored `client_secret` cannot be
decrypted and the body supplies `client_secret`, and SHALL then issue a new PKCE code challenge and verifier. A body
without it, where the write would keep the stored one, SHALL answer `400` naming the toolset.

#### Scenario: New secret replaces an unreadable one
- **WHEN** the stored `client_secret` and `code_verifier` of an OAuth toolset cannot be decrypted and its owner sends
  `PUT` with a new `client_secret`
- **THEN** Core answers `200`, a `GET` carries a `client_secret_hint`, and a later sign-in completes its token
  exchange with a `code_verifier` that matches the `code_challenge` of its authorization request

#### Scenario: Omitted secret
- **WHEN** the same toolset is sent without `client_secret`
- **THEN** Core answers `400` with a message that names the toolset and asks for a new `client_secret`, and the
  toolset's ETag is unchanged

#### Scenario: Authentication type changes
- **WHEN** the body changes `authentication_type` from `OAUTH` to `API_KEY` and supplies the API key
- **THEN** Core answers `200`

#### Scenario: Admin apply
- **WHEN** `/v1/admin/apply` carries a toolset manifest without `client_secret` for a stored toolset whose secret
  cannot be decrypted
- **THEN** that entry is `FAILED` with the same message and the toolset is not written

### Requirement: Toolset repair with an unreadable secret
Toolset repair SHALL succeed for an eligible toolset, one that is OAuth and dynamically registered, whose stored
`client_secret` or `code_verifier` cannot be decrypted. It SHALL replace both with the new registration's values.

#### Scenario: Repair after the key is lost
- **WHEN** the stored `client_secret` and `code_verifier` of a dynamically registered toolset cannot be decrypted and
  its owner calls `/v1/ops/toolset/<bucket>/<path>/repair`
- **THEN** Core answers `200`, the toolset carries the new `client_id`, a `GET` carries a `client_secret_hint`, and its
  credentials are cleared as on any repair

### Requirement: Canonical key id
Every project key SHALL have at most one id, `keys/platform/<name>`, with `<name>` following the entity name rules.
A blob key's id SHALL be its path, and a key `PUT` whose body sets another `id` SHALL answer `400`. A file-config
key's id SHALL be its optional `id` field. A file load SHALL fail when an `id` has another shape or two file keys
share one. Key reads SHALL NOT return `id`.

#### Scenario: Blob key body with another id
- **WHEN** an admin sends `PUT /v1/keys/platform/imf-app` with a valid key and `"id": "keys/platform/other"`
- **THEN** Core answers `400` and writes nothing

#### Scenario: File key with an id
- **WHEN** a config file declares key `proxyKey1` with `"id": "keys/platform/imf-app"`, project `IMF` and role
  `basic`
- **THEN** the load succeeds and `Api-key: proxyKey1` authenticates as before

#### Scenario: Malformed id
- **WHEN** a config file declares a key with `"id": "imf-app"` or `"id": "keys/platform/a/b"`
- **THEN** the load fails with an error naming the id, and at startup Core does not start

#### Scenario: Two file keys with one id
- **WHEN** a config file declares keys `k1` and `k2`, both with `"id": "keys/platform/imf-app"`
- **THEN** the load fails with an error naming `keys/platform/imf-app`

#### Scenario: File key without an id
- **WHEN** a config file declares a key without `id`
- **THEN** the load succeeds and the key authenticates as before

### Requirement: Key id taken by a file key
A key `PUT /v1/keys/platform/<name>` SHALL answer `409` and write nothing when a file-config key has the id
`keys/platform/<name>`; the file migration of that same key is not refused. When a rebuild finds a blob key and a
file key with the same id, the blob key SHALL keep the id, the file key SHALL have none, and Core SHALL log a warning
naming the id.

#### Scenario: PUT over a file key's id
- **WHEN** a file key has `"id": "keys/platform/imf-app"` and an admin sends `PUT /v1/keys/platform/imf-app` with a
  valid key
- **THEN** Core answers `409` and `GET /v1/keys/platform/imf-app` answers `404`

#### Scenario: File edited onto a blob key's id
- **WHEN** blob key `keys/platform/imf-app` exists and a config file is edited to give a key `"id": "keys/platform/imf-app"`
- **THEN** after the next reload the blob key keeps the id and its binding, the file key is unbound, and a warning
  names `keys/platform/imf-app`

### Requirement: Assignment display name
Core SHALL accept an optional string `displayName` on a policy assignment in per-assignment PUT and admin manifests,
retain a supplied string on reads, and leave the assignment unnamed on omission or null. An empty or whitespace-only
string SHALL remain valid. The name SHALL NOT change the assignment path or its grants. A non-string value SHALL
get 400.

#### Scenario: Assignment name survives a write and reload
- **WHEN** an admin PUTs a valid assignment with `displayName: "Alice's budget"` and reloads the configuration
- **THEN** GET of the assignment returns that name and the same path

#### Scenario: Assignment name in a manifest
- **WHEN** an admin validates and applies a `PolicyAssignment` manifest with a `displayName`
- **THEN** validation and apply succeed and GET returns the name

#### Scenario: Not a string
- **WHEN** an admin PUTs an assignment with `displayName: 5`
- **THEN** Core answers 400 and writes nothing

### Requirement: Apply and migration record the caller as audit author
`/v1/admin/apply` and `/v1/admin/config/file/migrate` SHALL record the display name of the calling admin as the audit
author of each entity they create, as a Configuration API `PUT` does, so that `GET /v1/metadata/{type}/platform/{name}`
reports it as `author`. An entity that already exists keeps the audit author it has.

#### Scenario: Applied entity
- **WHEN** an admin applies a `Model` manifest `models/platform/m1` and sends `GET /v1/metadata/models/platform/m1`
- **THEN** the answer has `author` equal to the admin's display name

#### Scenario: Migrated entity
- **WHEN** an admin migrates a model that exists only in the file config with
  `POST /v1/admin/config/file/migrate` and sends `GET /v1/metadata/models/platform/<name>` for it
- **THEN** the answer has `author` equal to the admin's display name

#### Scenario: Existing entity keeps its audit author
- **WHEN** `models/platform/m2` is stored with the audit author `first-admin`, an admin applies a manifest for it, and
  sends `GET /v1/metadata/models/platform/m2`
- **THEN** the answer still has `author` `first-admin`

### Requirement: API key owner contact
An API key SHALL accept an optional `owner` string as contact information and return it unchanged on reads.

#### Scenario: Create and read a contact
- **WHEN** an admin sends `PUT /v1/keys/platform/team-key` with a valid key and `owner: "contact@example.com"`
- **THEN** Core answers `200`, and `GET /v1/keys/platform/team-key` returns `owner: "contact@example.com"`
