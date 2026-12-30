# Spec Delta

## Purpose

How an API key expires: its `expiresAt` field, the checks the key write paths make on it, the maximum lifetime of a
key, the refusal of an expired key at call time, and the guard that stages keys without an expiry by
`spendingLimits.mode`.

## ADDED Requirements

### Requirement: Expiry field on the key
A key record SHALL accept `expiresAt`, an ISO-8601 date-time with an offset, on `PUT /v1/keys/platform/<name>` and in
a `Key` manifest, and key reads SHALL return it as written. Core SHALL answer `400` and write nothing when
`expiresAt` is not such a date-time.

#### Scenario: Key written with an expiry
- **WHEN** an admin sends `PUT /v1/keys/platform/imf-app` with a valid key whose `expiresAt` is 30 days from now
- **THEN** Core answers `200`, and `GET /v1/keys/platform/imf-app` returns that `expiresAt`

#### Scenario: Malformed expiry
- **WHEN** an admin sends the key with `"expiresAt": "2027-12-01"` or `"expiresAt": 1798761600`
- **THEN** Core answers `400` with a message naming `expiresAt`, and writes nothing

### Requirement: Expiry required on every key write
In every `spendingLimits.mode`, Core SHALL answer `400` and write nothing for a key `PUT` without `expiresAt`. A `Key`
manifest without it SHALL be `FAILED` on `/v1/admin/apply` and `/v1/admin/validate`, and SHALL write nothing. A file
migration (`POST /v1/admin/config/file/migrate`) moves a key as it is, and SHALL NOT need `expiresAt`.

#### Scenario: Key without an expiry in off
- **WHEN** `spendingLimits.mode` is `off` and an admin sends `PUT /v1/keys/platform/new-app` without `expiresAt`
- **THEN** Core answers `400` with a message naming `expiresAt`, and `GET /v1/keys/platform/new-app` answers `404`

#### Scenario: Key without an expiry in enforce
- **WHEN** `spendingLimits.mode` is `enforce` and an admin sends a bound key without `expiresAt`
- **THEN** Core answers `400` and writes nothing

#### Scenario: Manifest without an expiry
- **WHEN** an admin sends `POST /v1/admin/apply` with a `Key` manifest without `expiresAt`
- **THEN** that result is `FAILED` with an error naming `expiresAt`, and the key is not written

#### Scenario: Validate predicts the refusal
- **WHEN** an admin sends the same manifest to `POST /v1/admin/validate`
- **THEN** that result is `FAILED` with an error naming `expiresAt`

#### Scenario: Migration of a file key without an expiry
- **WHEN** an admin migrates `{"types": ["keys"]}` with a file key without `expiresAt`
- **THEN** the key's result is `migrated`, and its secret still authenticates

### Requirement: Expiry within the maximum lifetime
A key write SHALL be refused, as a write without `expiresAt` is, when its `expiresAt` is new or changed and is not
after the time of the write, or is more than `credentialExpiry.globalKeyMaxDays` days (static setting, default
`365`) after it. A write that keeps the stored `expiresAt` SHALL NOT be refused for it. Core SHALL NOT start when the
setting is below `1`.

#### Scenario: Beyond the maximum
- **WHEN** `credentialExpiry.globalKeyMaxDays` is `365` and an admin writes a key with `expiresAt` 400 days from now
- **THEN** Core answers `400` with a message naming `365`, and writes nothing

#### Scenario: Within the maximum
- **WHEN** an admin writes a key with `expiresAt` 364 days from now
- **THEN** Core answers `200`

#### Scenario: Expiry in the past
- **WHEN** an admin writes a new key with `expiresAt` one minute ago
- **THEN** Core answers `400` with a message naming `expiresAt`, and writes nothing

#### Scenario: Update that keeps a passed expiry
- **WHEN** key `keys/platform/old-app` is stored with an `expiresAt` that has passed, and an admin re-`PUT`s it with
  the same `expiresAt` and a new `owner`
- **THEN** Core answers `200`, and the key's secret still gets `401` with `error.code` `credential_expired`

#### Scenario: Legacy key given an expiry
- **WHEN** key `keys/platform/legacy-app` is stored without `expiresAt`, and an admin re-`PUT`s it with `expiresAt`
  400 days from now
- **THEN** Core answers `400`

#### Scenario: Setting below one
- **WHEN** the static settings set `credentialExpiry.globalKeyMaxDays` to `0`
- **THEN** Core does not start, and the error names `credentialExpiry.globalKeyMaxDays`

### Requirement: Expired key refused
A call authenticated by an API key whose `expiresAt` is not after the time of the call SHALL be answered `401` with
`Content-Type: application/json` and the body `{"error": {"message", "code": "credential_expired"}}`, whether the key
comes in `Api-Key` or as `Authorization: Bearer`. Nothing SHALL be sent to the deployment. The body SHALL NOT contain
the secret. A key without `expiresAt` SHALL authenticate as before.

#### Scenario: Expired key
- **WHEN** a client calls `POST /openai/deployments/m/chat/completions` with `Api-Key` set to a key whose `expiresAt`
  has passed
- **THEN** Core answers `401` with `error.code` `credential_expired`, and the upstream of `m` receives nothing

#### Scenario: Expired key in the Authorization header
- **WHEN** a client calls `POST /openai/v1/responses` with `Authorization: Bearer <secret>` of a key whose
  `expiresAt` has passed
- **THEN** Core answers `401` with `error.code` `credential_expired`

#### Scenario: Unexpired key
- **WHEN** a client calls `m` with a key whose `expiresAt` is 30 days from now
- **THEN** Core answers `200`

#### Scenario: Legacy key without an expiry
- **WHEN** `spendingLimits.mode` is `shadow` and a client calls `m` with a key that has no `expiresAt`
- **THEN** Core answers `200`

### Requirement: File key expiry
A file-config key SHALL accept `expiresAt` with the meaning it has on a key of the API, and its calls SHALL be refused
once it has passed. The file load SHALL fail when a key's `expiresAt` is not an ISO-8601 date-time with an offset.
The maximum lifetime and the refusal of a past `expiresAt` apply to key writes only, not to the file.

#### Scenario: Expired file key
- **WHEN** a config file declares a key with `"expiresAt": "2020-01-01T00:00:00Z"` and a client calls `m` with its
  secret
- **THEN** Core answers `401` with `error.code` `credential_expired`

#### Scenario: Malformed file key expiry
- **WHEN** a config file declares a key with `"expiresAt": "next year"`
- **THEN** the load fails with an error naming `expiresAt`, and no secret

### Requirement: Keys without an expiry at boot and reload
A file key whose secret a key of the API also holds, as after its migration, is not counted. In `shadow`, each
rebuild SHALL log a warning listing the keys without `expiresAt`. In `enforce`, Core SHALL NOT start while a key has
none; a reload or settings write that would make the mode `enforce` with one SHALL keep the last good config, a
settings `PUT` answering `409` naming a key. In `off`, nothing is listed or refused.

#### Scenario: Shadow lists keys without an expiry
- **WHEN** `spendingLimits.mode` is `shadow` and blob key `keys/platform/edu-app` has no `expiresAt`
- **THEN** a warning after each rebuild names `keys/platform/edu-app`, and the key keeps authenticating

#### Scenario: Enforce at startup
- **WHEN** the config sets `spendingLimits.mode` `enforce` and a bound file key has no `expiresAt`
- **THEN** Core does not start, and the error names the key's id or project

#### Scenario: Off neither lists nor refuses
- **WHEN** `spendingLimits.mode` is `off` and a key has no `expiresAt`
- **THEN** a rebuild logs no warning about it, and the config is taken

#### Scenario: Migrated file key
- **WHEN** `spendingLimits.mode` is `enforce`, file key `proxyKey1` without `expiresAt` has been migrated to blob key
  `keys/platform/imf-app`, an admin has since given the blob key an `expiresAt`, and the file key stays in the file
- **THEN** a reload is taken, and no warning names `proxyKey1`

#### Scenario: Switching to enforce
- **WHEN** `spendingLimits.mode` is `shadow`, the bound key `keys/platform/edu-app` has no `expiresAt`, and an admin
  sends `PUT /v1/settings/platform/global` with `{"spendingLimits": {"mode": "enforce"}}`
- **THEN** Core answers `409` naming `keys/platform/edu-app`, and the mode stays `shadow`
