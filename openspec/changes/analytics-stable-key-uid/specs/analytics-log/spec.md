## MODIFIED Requirements

### Requirement: API key in the analytics row
Every row of a chain started with an API key that has an id, and no token, SHALL carry `api_key` with `id`, the key's
id (`keys/platform/<name>`), after `cost_object`, whatever `spendingLimits.mode` is: the root's row, the rows of the calls
below it, the router's row and a background Responses job's row, which carries the key that started the job. A row of
a chain started with a token, or with a file key that declares no `id`, SHALL carry no `api_key`.

When the key is managed through the API (a blob under `keys/platform/`), `api_key` SHALL also carry `uid` after `id`: a
UUID string that names this key for its whole life. An update of the key (a `PUT` of the same name, a rotation of its
secret, a change of its roles or budget, a manifest apply) SHALL keep the uid; a delete of the key and a new create
under the same name SHALL give a different one. A system import that restores the key from an archive SHALL keep its
uid. A `uid` in a key body SHALL be ignored, and key reads SHALL NOT return it. A key from a config file SHALL have no
uid; once `POST /v1/admin/config/file/migrate` writes its blob, it has one.

#### Scenario: Direct call with a key
- **WHEN** `spendingLimits.mode` is `off` and a client with the file key `imf-file-secret`, declared with `"id": "keys/platform/imf-app"`, calls model `m`
- **THEN** the row has `"api_key":{"id":"keys/platform/imf-app"}` right after `cost_object`

#### Scenario: Model called by an application
- **WHEN** `spendingLimits.mode` is `off`, a client with key `imf-file-secret` calls application `app`, and `app` calls model `m`
  with the key Core sent it
- **THEN** both rows have `api_key.id` `keys/platform/imf-app`

#### Scenario: File key without an id
- **WHEN** a config file declares key `edu-file-secret` without an `id` and a client with it calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Token caller
- **WHEN** a caller with a token calls model `m`
- **THEN** the row has no `api_key`

#### Scenario: Background job
- **WHEN** a client with key `imf-file-secret` starts a background Responses job on model `m` and the job ends
- **THEN** the row Core writes from the job record has `api_key.id` `keys/platform/imf-app`

#### Scenario: Key managed through the API
- **WHEN** an admin creates key `k1` with `PUT /v1/keys/platform/k1` and a client with its secret calls model `m`
- **THEN** the row has `api_key` with `id` `keys/platform/k1` and `uid`, a UUID string, right after `id`

#### Scenario: Model called by an application with an API-managed key
- **WHEN** a client with the secret of API-managed key `k1` calls application `app`, and `app` calls model `m` with the
  key Core sent it
- **THEN** both rows have the same `api_key.uid`

#### Scenario: Update keeps the uid
- **WHEN** key `k1` is created, a client calls model `m` with it, an admin then sends `PUT /v1/keys/platform/k1` with a new
  secret and other roles, and a client calls `m` with the new secret
- **THEN** both rows have the same `api_key.uid`

#### Scenario: Delete and create again gives a new uid
- **WHEN** key `k1` is created, a client calls model `m` with it, an admin deletes `k1` and creates `k1` again with the
  same body, and a client calls `m` with it
- **THEN** both rows have `api_key.id` `keys/platform/k1` and the two rows have different `api_key.uid`

#### Scenario: Supplied uid is ignored and not returned
- **WHEN** an admin creates key `k1` with a body that has `"uid": "11111111-1111-1111-1111-111111111111"`, reads it back
  with `GET /v1/keys/platform/k1`, and a client calls model `m` with it
- **THEN** the read has no `uid`, and the row's `api_key.uid` is not `11111111-1111-1111-1111-111111111111`

#### Scenario: Key from a config file
- **WHEN** a client with the file key `imf-file-secret`, declared with `"id": "keys/platform/imf-app"`, calls model `m`
- **THEN** the row's `api_key` has `id` and no `uid`

#### Scenario: Migrated file key
- **WHEN** an admin migrates the file key declared with `"id": "keys/platform/imf-app"` with
  `POST /v1/admin/config/file/migrate` and a client with its secret calls model `m`
- **THEN** the row has `api_key.id` `keys/platform/imf-app` and an `api_key.uid`

#### Scenario: System import keeps the uid
- **WHEN** API-managed key `k1` is in blob storage, an admin exports, and imports the archive with `mode=replace`, which
  deletes every blob of the bucket and writes the archive's back
- **THEN** `k1` has the same uid as before, and so has the `api_key.uid` of a row of a call made with it

#### Scenario: Background job with an API-managed key
- **WHEN** a client with API-managed key `k1` starts a background Responses job on model `m` and the job ends
- **THEN** the row Core writes from the job record has the `api_key.uid` of `k1`
