## MODIFIED Requirements

### Requirement: Dependency grants in the key
For a called application that declares `resource_dependencies`, Core SHALL add to `perRequestSharedResources` each
granted explicit entry with its covered rights (see resource-dependencies), adding them to an entry already there for
the same target. For any called application, declaring or not, a covered star SHALL be carried as `initiatorAccess`,
`{"access": [...], "coveredBy": "user"|"admin"}`, written only when set, and never in `perRequestSharedResources`.

#### Scenario: Granted dependency in the key
- **WHEN** a user calls an approved application declaring `prompts/{current-user}/dep-smoke/` with `write`
- **THEN** the key the application receives can write under `prompts/<user bucket>/dep-smoke/` and nowhere else in the
  user's bucket

#### Scenario: Star in the key
- **WHEN** a user calls an application that declares the star, which the user consented to with `read`
- **THEN** the stored key data has `initiatorAccess` `{"access": ["READ"], "coveredBy": "user"}` and no
  `perRequestSharedResources` entry for the star

#### Scenario: Star approved by an administrator
- **WHEN** a user who did not consent calls an application whose list with the star an administrator approved
- **THEN** the stored key data has `initiatorAccess` with `"coveredBy": "admin"`

#### Scenario: Star of an application without a list in the key
- **WHEN** a user who consented to the star of an application without `resource_dependencies` with `read` calls it
- **THEN** the stored key data has `initiatorAccess` `{"access": ["READ"], "coveredBy": "user"}`

#### Scenario: Key without a covered star
- **WHEN** a user who gave no consent calls an application without `resource_dependencies`
- **THEN** the stored key data has no `initiatorAccess`

### Requirement: Accepting consent refuses per-request keys
Core SHALL answer `POST /v1/consent/{id}` from a per-request-key caller with `403` and body `User consent is not allowed
for per-request keys`, before reading the body, and SHALL store nothing. A caller with a user's JWT or a project API
key SHALL be served as before for a deployment consent; a resource decision from a project API key SHALL be answered
`403` (resource-dependencies "Who may give a resource consent").

#### Scenario: Application accepts consent with its key
- **WHEN** an application called by user `u1` sends `POST /v1/consent/secured-app` with a valid consent body and the
  per-request key it received
- **THEN** Core answers `403` with body `User consent is not allowed for per-request keys`, and `GET
  /v1/consent/secured-app` by `u1` still answers `accepted: false`

#### Scenario: User accepts consent
- **WHEN** user `u1` sends the same `POST /v1/consent/secured-app` with the user's JWT
- **THEN** Core answers `200` and the call by `u1` to `secured-app` passes the consent check

#### Scenario: Project key accepts a deployment consent
- **WHEN** `proxyKey1` sends `POST /v1/consent/secured-app` with a valid consent body
- **THEN** Core answers `200`
