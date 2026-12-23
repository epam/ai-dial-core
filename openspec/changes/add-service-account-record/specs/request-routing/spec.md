## MODIFIED Requirements

### Requirement: Config entity routes
Core SHALL route `GET`, `POST`, `PUT` and `DELETE` on `/v1/{type}/{bucket}/{path}` and `/v1/metadata/{type}/{bucket}/{path}`,
`{type}` one of `models`, `interceptors`, `translators`, `routers`, `plugins`, `roles`, `keys`, `routes`, `schemas`,
`catalog_schemas`, `settings`, `policies`, `policy_assignments`, `service_accounts` and `{bucket}` `[a-zA-Z0-9_-]+`, to the config entity
API, methods it does not serve included, so these four never fall through to the config routes; the `405` answers are
config-store's. Core SHALL also route `POST /v1/service_accounts/{bucket}`, with no path and no trailing slash, to the
config entity API, where it creates a service account (service-accounts).

#### Scenario: Model entity
- **WHEN** an authenticated client sends `PUT /v1/models/platform/new%20model`
- **THEN** the config entity API receives type `models`, bucket `platform`, path `new model`

#### Scenario: Plugin entity
- **WHEN** an authenticated client sends `PUT /v1/plugins/platform/p1`
- **THEN** the config entity API receives type `plugins`, bucket `platform`, path `p1`

#### Scenario: Plugin metadata
- **WHEN** an admin sends `GET /v1/metadata/plugins/platform/`
- **THEN** the config entity metadata API answers the stored plugin blobs

#### Scenario: Router entity
- **WHEN** an authenticated client sends `GET /v1/routers/platform/r1`
- **THEN** the config entity API receives type `routers`, bucket `platform`, path `r1`, while `GET /v1/routers/r1`
  (one segment) still reaches the single-router lookup

#### Scenario: Service account entity
- **WHEN** an authenticated client sends `GET /v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001`
- **THEN** the config entity API receives type `service_accounts`, bucket `platform`, path
  `sa-3f2c9e1a-0000-4000-8000-000000000001`

#### Scenario: Service account creation
- **WHEN** an authenticated client sends `POST /v1/service_accounts/platform`
- **THEN** the config entity API receives type `service_accounts`, bucket `platform` and an empty path, and answers
  `403` unless the caller is admin
