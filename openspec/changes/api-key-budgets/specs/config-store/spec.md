# config-store Specification Delta

## ADDED Requirements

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

## MODIFIED Requirements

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
