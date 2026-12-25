# service-accounts Specification

## Purpose
Describe the service Virtual User (VU): the stored record of a non-personal principal, how an admin creates and
updates it, and the bucket class `ServiceAccounts/<sa-id>/` that is its space for keys and resources.

## Requirements

### Requirement: Service account record
A service account SHALL be a stored record `service_accounts/<sa-id>` in the `platform` bucket with the fields `id`,
`displayName`, `owner`, `roles` (an array of strings), `disabled` (a boolean, default `false`) and `description`. All
are optional but `id`, which Core sets. `displayName` and `owner` are display metadata: Core SHALL NOT use them to
match a rule or to name a bucket, and `displayName` need not be unique.

#### Scenario: Two accounts with one display name
- **WHEN** an admin creates two service accounts, both with `displayName: "IMF"`
- **THEN** both answers are `201` and their ids differ

### Requirement: Strict record body
A write of a service account whose body has a field the record does not have, or a field of another type, SHALL answer
`400` and write nothing.

#### Scenario: Unknown field
- **WHEN** an admin sends `POST /v1/service_accounts/platform` with `{"displayName": "IMF", "project": "IMF"}`
- **THEN** Core answers `400` and no record is stored

#### Scenario: Field of another type
- **WHEN** an admin sends `POST /v1/service_accounts/platform` with `{"roles": "imf-api"}`
- **THEN** Core answers `400` and no record is stored

### Requirement: Creation generates the id
`POST /v1/service_accounts/platform`, with or without a trailing slash and with a JSON object as body (`{}` is valid),
SHALL generate the id `sa-<UUID>` (the UUID in lowercase), store the record and answer `201` with the record,
including `id`, and an `ETag` header. A body that sets `id` SHALL be answered `400`. A caller SHALL NOT choose the
id.

#### Scenario: Create
- **WHEN** an admin sends `POST /v1/service_accounts/platform` with `{"displayName": "IMF", "roles": ["imf-api"]}`
- **THEN** Core answers `201` with `displayName`, `roles` and an `id` that matches
  `sa-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}`, and `GET /v1/service_accounts/platform/<id>`
  answers `200` with the same record

#### Scenario: Body with an id
- **WHEN** an admin sends `POST /v1/service_accounts/platform` with `{"id": "sa-chosen"}`
- **THEN** Core answers `400` and no record is stored

### Requirement: Read a record
`GET /v1/service_accounts/platform/<sa-id>` SHALL answer `200` with the stored record, `id` included, and an `ETag`
header, or `404` when none is stored.

#### Scenario: Read a missing record
- **WHEN** an admin sends `GET /v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001` and no such
  record exists
- **THEN** Core answers `404`

### Requirement: Update a record
`PUT /v1/service_accounts/platform/<sa-id>` SHALL replace the stored record and answer `200` `{"name": "<sa-id>"}` with
an `ETag` header. It SHALL answer `400` and write nothing when `<sa-id>` is not of the form `sa-<UUID>` or the body
sets an `id` other than `<sa-id>`, and `412` when `If-Match` differs from the stored `ETag`.

#### Scenario: Update
- **WHEN** an admin sends `PUT /v1/service_accounts/platform/<id>` for a created account with
  `{"displayName": "IMF CI", "roles": ["imf-api", "imf-ci"]}`
- **THEN** Core answers `200`, and `GET` answers the new `displayName` and `roles` with the same `id`

#### Scenario: Malformed id
- **WHEN** an admin sends `PUT /v1/service_accounts/platform/imf`
- **THEN** Core answers `400` and writes nothing

#### Scenario: Body with another id
- **WHEN** an admin sends `PUT /v1/service_accounts/platform/<id>` with `"id": "sa-3f2c9e1a-0000-4000-8000-000000000001"`
  that differs from `<id>`
- **THEN** Core answers `400` and the stored record is unchanged

#### Scenario: Stale update
- **WHEN** an admin sends `PUT` with `If-Match: "wrong-etag"`
- **THEN** Core answers `412` and the stored record is unchanged

### Requirement: An update never creates
`PUT` SHALL answer `404` and write nothing when no record is stored under the id, so that every stored id is one Core
generated through `POST`.

#### Scenario: Id Core did not generate
- **WHEN** an admin sends `PUT /v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001` with `{}` and no
  such record exists
- **THEN** Core answers `404` and `GET` on the same URL answers `404`

### Requirement: Closing a service account
A service account SHALL be closed with `disabled: true` on `PUT`; Core SHALL keep the record, with its id, and answer
it on `GET`. `DELETE` on a record URL SHALL answer `405` with `Allow: GET, PUT` and delete nothing, and so SHALL `POST`
on a record URL. Setting `disabled` back to `false` SHALL be accepted.

#### Scenario: Disable
- **WHEN** an admin sends `PUT /v1/service_accounts/platform/<id>` with `{"disabled": true}`
- **THEN** Core answers `200` and `GET` answers the record with `"disabled": true`

#### Scenario: Delete refused
- **WHEN** an admin sends `DELETE /v1/service_accounts/platform/<id>`
- **THEN** Core answers `405` with `Allow: GET, PUT`, and `GET` on the same URL still answers `200`

### Requirement: Account without roles
Core SHALL accept a record with no `roles`, or an empty `roles`, and answer as for any valid record. It SHALL log a
warning that names the id on each such write.

#### Scenario: Create without roles
- **WHEN** an admin sends `POST /v1/service_accounts/platform` with `{"displayName": "No roles"}`
- **THEN** Core answers `201` and logs a warning containing the new id

### Requirement: Only admins manage records
Core SHALL answer `403` to a caller that is not admin (config-store, Admin role for config) on every method of
`/v1/service_accounts/platform` and of the metadata listing, and SHALL write nothing. A `(type, bucket)` pair
`service_accounts` with any bucket but `platform` SHALL answer `404` with no body, before authorization.

#### Scenario: Non-admin create
- **WHEN** a caller without the `admin` role sends `POST /v1/service_accounts/platform` with `{}`
- **THEN** Core answers `403` and no record is stored

#### Scenario: Other bucket
- **WHEN** any caller sends `GET /v1/service_accounts/public/sa-3f2c9e1a-0000-4000-8000-000000000001`
- **THEN** Core answers `404` with an empty body

### Requirement: Listing the records
`GET /v1/metadata/service_accounts/platform/` SHALL list the stored records as metadata items, like the metadata
listing of the other config types, for an admin.

#### Scenario: List
- **WHEN** an admin created two service accounts and sends `GET /v1/metadata/service_accounts/platform/`
- **THEN** Core answers `200` and the listing has an item for each of the two ids

### Requirement: Not declarable in a config file
Core SHALL fail the load of a config file that has a top-level `serviceAccounts` or `service_accounts` field, with a
message that names the field and says service accounts are written through `/v1/service_accounts`. At startup Core
SHALL NOT start; on a periodic reload it SHALL keep the last good config.

#### Scenario: File declares an account
- **WHEN** a config file declares `"serviceAccounts": {"sa-1": {"displayName": "x"}}`
- **THEN** the load fails with an error that contains `serviceAccounts`

### Requirement: Invalid stored record on rebuild
On a rebuild, Core SHALL skip a stored service account blob that fails to parse or whose `id` differs from its path,
and SHALL record it as an invalid entity (config-store, Invalid entity policy), in every `config.onInvalidEntity`
mode.

#### Scenario: Blob with a wrong id
- **WHEN** the blob `service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001` holds
  `{"id": "sa-3f2c9e1a-0000-4000-8000-000000000002"}` (written to storage directly) and the config reloads
- **THEN** `GET /v1/admin/health/config` lists `service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001`
  among the skipped entities, and the other entities load

### Requirement: Service account bucket class
A service account SHALL have its own physical bucket `ServiceAccounts/<sa-id>/`, holding the resource trees of the
other bucket classes (`files`, `prompts`, `applications`, ...), the records of its keys (folder `project_keys/`, as in
the `platform` bucket) and its `limits/`. Its bucket segment in a resource URL SHALL be the plain `<sa-id>`, not
encrypted.

#### Scenario: Write and read a file
- **WHEN** an admin sends `PUT /v1/files/<sa-id>/report.txt` with a file, then `GET /v1/files/<sa-id>/report.txt`
- **THEN** both answer `200`, and the file is stored at `ServiceAccounts/<sa-id>/files/report.txt`

### Requirement: Closing keeps the space
The bucket of a service account SHALL survive `disabled: true`: Core SHALL NOT delete the bucket or its content when
the record is closed, and an admin SHALL keep full access to it.

#### Scenario: Disabled account keeps its space
- **WHEN** a file is stored under `<sa-id>` and an admin disables the account
- **THEN** the admin still reads the file with `GET /v1/files/<sa-id>/report.txt`

### Requirement: Access to a service account bucket
Core SHALL grant an admin `READ` and `WRITE` on every resource in a `ServiceAccounts/<sa-id>/` bucket, and the admin
role on the key API of that bucket. A caller that is not admin SHALL get no more there than on any private bucket it
does not own: nothing, and `READ` for a global reader. No one, an admin included, SHALL get `SHARE`. An application
with a per-request key SHALL get no admin grant. Another class of bucket SHALL give an admin no more than before.

#### Scenario: Non-admin refused
- **WHEN** a user without the `admin` role sends `GET /v1/files/<sa-id>/report.txt`, or `PUT` with a file
- **THEN** Core answers `403` with body `You don't have an access to: files/<sa-id>/report.txt`

#### Scenario: Owner of an unrelated bucket refused
- **WHEN** a project key sends `PUT /v1/files/<sa-id>/a.txt`
- **THEN** Core answers `403`

#### Scenario: Application of an admin refused
- **WHEN** an application calls with a per-request key whose initiator has the `admin` role and sends
  `GET /v1/files/<sa-id>/report.txt`
- **THEN** Core answers `403`

#### Scenario: Application bucket unchanged
- **WHEN** an admin sends `GET /v1/files/<enc(Keys/app/)>/a.txt`, an application bucket that no one has shared
- **THEN** Core answers `403`, as before this capability

### Requirement: Keys in a service account bucket
`PUT /v1/keys/<sa-id>/<name>` by an admin SHALL store a key body (unknown fields refused, as for a platform key) at
`ServiceAccounts/<sa-id>/project_keys/<name>`; `GET` and `DELETE` on that URL SHALL read and remove it, and the metadata
listing of `/v1/metadata/keys/<sa-id>/` SHALL list the keys of that account. A key stored there is not yet a
credential: its secret SHALL NOT authenticate a request, and a rebuild SHALL NOT load it. A caller that is not admin
SHALL get `403`.

#### Scenario: Admin stores a key
- **WHEN** an admin sends `PUT /v1/keys/<sa-id>/imf-ci` with a valid key
- **THEN** Core answers `200` with `{"name": "imf-ci"}`, and `GET /v1/keys/<sa-id>/imf-ci` answers `200`

#### Scenario: Key of a service account does not authenticate
- **WHEN** an admin stored `PUT /v1/keys/<sa-id>/imf-ci` with the secret `s3cret-vu` and a client sends
  `GET /v1/bucket` with `Api-Key: s3cret-vu`
- **THEN** Core answers `401`

#### Scenario: Non-admin key write
- **WHEN** a user without the `admin` role sends `PUT /v1/keys/<sa-id>/imf-ci` with a valid key
- **THEN** Core answers `403` and nothing is stored

#### Scenario: Keys listing
- **WHEN** an admin stored two keys under `<sa-id>` and sends `GET /v1/metadata/keys/<sa-id>/`
- **THEN** Core answers `200` with an item for each key
