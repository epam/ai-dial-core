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
