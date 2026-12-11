## ADDED Requirements

### Requirement: Uid of an API-managed key in the analytics row
A row that carries `api_key.id` for a key managed through the API (a blob under `keys/platform/`) SHALL also carry
`api_key.uid` right after `id`: a UUID string that names this key for its whole life. An update of the key SHALL keep the
uid, a delete and a new create under the same name SHALL give another one, and a system import SHALL keep it. Clients
cannot set it, and key reads SHALL NOT return it. A key from a config file SHALL have no uid until it is migrated to a
blob.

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
