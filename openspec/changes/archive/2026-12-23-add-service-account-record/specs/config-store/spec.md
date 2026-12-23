## MODIFIED Requirements

### Requirement: Config resource URLs
Core SHALL serve config entities at the config entity URLs request-routing maps to the config entity API
(`/v1/{type}/{bucket}/{name}` and `/v1/metadata/{type}/{bucket}/{path}`, `name` percent-decoded). A `(type, bucket)`
pair outside the binding SHALL answer `404` with no body, before authorization. Every config type binds only
`platform`, except `keys`, which also binds the bucket of a service account (`sa-<UUID>`, see service-accounts).

#### Scenario: Unbound bucket
- **WHEN** any caller sends `GET /v1/keys/public/foo`
- **THEN** Core answers `404` with an empty body

#### Scenario: Service account bucket is bound for keys only
- **WHEN** any caller sends `GET /v1/models/sa-3f2c9e1a-0000-4000-8000-000000000001/foo`
- **THEN** Core answers `404` with an empty body

#### Scenario: Service account bucket of a key
- **WHEN** a caller without the `admin` role sends `GET /v1/keys/sa-3f2c9e1a-0000-4000-8000-000000000001/foo`
- **THEN** Core answers `403`, not `404`

### Requirement: Admin role for config
Core SHALL require the admin role for every method on the `platform` bucket of the Configuration API, on the bucket of
a service account in the key API, the metadata listing, `/v1/admin/*` and the file migration: the caller is admin as
resource-access-control defines it (matches `access.admin.rules`, not a per-request key). A denial SHALL answer `403`
`Forbidden`.

#### Scenario: Non-admin write
- **WHEN** a caller without the `admin` role sends `PUT /v1/interceptors/platform/x` with a valid body
- **THEN** Core answers `403` and writes nothing

#### Scenario: Non-admin write to a service account bucket
- **WHEN** a caller without the `admin` role sends `PUT /v1/keys/sa-3f2c9e1a-0000-4000-8000-000000000001/k` with a valid body
- **THEN** Core answers `403` and writes nothing

### Requirement: Canonical key id
Every project key in the `platform` bucket SHALL have at most one id, `keys/platform/<name>`, with `<name>` following
the entity name rules. A blob key's id SHALL be its path, and a key `PUT` whose body sets another `id` SHALL answer
`400`. A file-config key's id SHALL be its optional `id` field. A file load SHALL fail when an `id` has another shape
or two file keys share one. Key reads SHALL NOT return `id`.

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

#### Scenario: File key with a service account id
- **WHEN** a config file declares a key with `"id": "keys/sa-3f2c9e1a-0000-4000-8000-000000000001/imf-ci"`
- **THEN** the load fails with an error naming the id

#### Scenario: Two file keys with one id
- **WHEN** a config file declares keys `k1` and `k2`, both with `"id": "keys/platform/imf-app"`
- **THEN** the load fails with an error naming `keys/platform/imf-app`

#### Scenario: File key without an id
- **WHEN** a config file declares a key without `id`
- **THEN** the load succeeds and the key authenticates as before

## ADDED Requirements

### Requirement: Service account key id
A key in the bucket of a service account SHALL have the id `keys/<sa-id>/<name>`, its path, and a key `PUT` whose body
sets another `id` SHALL answer `400`.

#### Scenario: Service account key body with another id
- **WHEN** an admin sends `PUT /v1/keys/<sa-id>/imf-ci` with a valid key and `"id": "keys/platform/imf-ci"`
- **THEN** Core answers `400` and writes nothing
