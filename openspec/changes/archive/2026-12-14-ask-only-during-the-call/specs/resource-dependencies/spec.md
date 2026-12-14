## ADDED Requirements

### Requirement: Body of the coded refusal
The refusal SHALL be `403` with `Content-Type: application/json` and the body `{"error": {"message", "type":
"permission_error", "code": "resource_consent_required", "applications"}}`, message `The user's resource consent is
required: <ids>`. Core SHALL answer it only as "Consent asked during the call" says; a call of a deployment, through
any route, SHALL NOT get it for a resource consent.

#### Scenario: Body of the refusal
- **WHEN** an application's key is refused a read of the user's file that the user's consent to the star would allow
- **THEN** the body is `{"error": {"message": "The user's resource consent is required: <id>", "type":
  "permission_error", "code": "resource_consent_required", "applications": ["<id>"]}}`

#### Scenario: No coded refusal on a deployment route
- **WHEN** a user calls an application whose star is not covered, through chat completions, Responses,
  Messages, MCP or `/openai/deployments/.../chat/completions`
- **THEN** no answer carries the code `resource_consent_required`

## MODIFIED Requirements

### Requirement: Entries that are not granted
An entry that is not covered, or whose target the initiator cannot reach with every covered right, SHALL NOT be added.
When any such entry other than the star is `required`, Core SHALL answer the call `403` `Required resource dependencies
are not accessible: <target urls>`; otherwise the call SHALL go on without the entry. `required` on the star SHALL be
ignored ("Write-time shape of resource dependencies" rejects it on a write).

#### Scenario: Required entry without approval
- **WHEN** a user calls an application whose `required` entry has no approval and no consent of the user, through
  chat completions, Messages or Responses
- **THEN** Core answers `403` and the upstream is not called

#### Scenario: Optional entry without approval
- **WHEN** a user calls an application whose optional entry has no approval and no consent of the user
- **THEN** the call succeeds and the application gets `403` on the target with its key

#### Scenario: List changed after approval
- **WHEN** an approved application with a `required` entry changes its list and a user who did not consent calls it
- **THEN** Core answers `403` until the new list is approved or the user consents

#### Scenario: Required star without cover
- **WHEN** a config-file application declares its star `required`, and a user who did not consent calls it, or a
  project API key calls it
- **THEN** the application is called; for the user, its read of `files/<user bucket>/a.txt` gets the coded `403` of
  "Consent asked during the call"

#### Scenario: Star of a declared dependency
- **WHEN** a user calls application a, which declares b in `dependencies`, b's star is not covered, and a calls b
- **THEN** a and b are called, and b's read of the user's file gets the coded `403` naming b

### Requirement: A star no administrator covers is decided on use
For a user's call of an application with a list whose star, declared or not, no administrator's
approval covers when the key is issued, the key's star SHALL be decided on each request made with it, as for an
application without a list, from the user's record, the creation time, the current list and the user's right to call
the application. A consent given, or a call right lost, during the call SHALL reach the key.

#### Scenario: Consent during the call
- **WHEN** the user calls an application declaring the star, without a consent, and consents while the call runs
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: List without the star
- **WHEN** the application's list declares only `files/{current-user}/reports/`, and the user consents to the star while
  the call runs
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: Wider consent during the call
- **WHEN** the application declares the star with `["read", "write"]`, the user consented with `read`, and during the
  call consents with `read` and `write`
- **THEN** the key's next write of `files/<user bucket>/a.txt` is answered `200`

#### Scenario: Call right lost during the call
- **WHEN** the user consented to the star with all its rights, the key is alive, and the user loses the right to call
  the application
- **THEN** the key's next read of `files/<user bucket>/a.txt` is answered `403`

#### Scenario: Required star
- **WHEN** a config-file application declares the star `required` and it is not covered
- **THEN** the call goes on, and a consent given during the call reaches the key

### Requirement: Consent asked during the call
When a per-request key is refused a read, write or listing of one resource through the Resource API, and a consent of
the user would allow it ("When a refusal asks"), Core SHALL answer "Body of the coded refusal" with
`applications`: the key's application, or the alias the call reached it by. Copy, move, attachments, publications,
sharing and toolset sign-in, sign-out and calls SHALL keep the plain `403`.

#### Scenario: Read of the user's file without the star
- **WHEN** the user calls an application with a list that declares the star, has not consented to it, and the
  application reads `files/<user bucket>/a.txt` with its key
- **THEN** Core answers `403` with code `resource_consent_required` and `applications` `["applications/<bucket>/app"]`

#### Scenario: Application without a list
- **WHEN** the application declares no `resource_dependencies` and reads `files/<user bucket>/a.txt` with its key
- **THEN** Core answers the same coded `403`

#### Scenario: Through an alias
- **WHEN** the same call reached the application through `aliases/public/a1`
- **THEN** `applications` is `["aliases/public/a1"]`

#### Scenario: Listing inside the user's project
- **WHEN** the application lists the metadata of `projects/<user bucket>/p/` with its key
- **THEN** Core answers the same coded `403`

#### Scenario: Copy keeps the plain refusal
- **WHEN** the application copies `files/<user bucket>/a.txt` with `POST /v1/ops/resource/copy`
- **THEN** Core answers the plain `403` of today

#### Scenario: After the consent
- **WHEN** the user then consents to the star, and the application reads the file again with the same key
- **THEN** Core answers `200`

### Requirement: Write-time shape of resource dependencies
On `PUT /v1/applications/...` (platform bucket included), Core SHALL answer `400` `Invalid resource dependencies: ` with
every violation when an entry is null, has a `kind` other than `dial.resourceLink`, a missing or duplicate `link_id`, a
missing `target.url`, an empty `access`, `share` in `access`, a target that is not declarable, or `required` on the star;
over 100 entries are reported alone. Admin config apply, validate and file migrate SHALL fail such an application with the same message.

#### Scenario: Malformed entries
- **WHEN** an admin writes an application whose entry has `kind: "dial.resource"`, or has an empty `access`
- **THEN** each write is answered `400`

#### Scenario: Platform config entity
- **WHEN** an admin sends `PUT /v1/applications/platform/<name>` with an entry targeting `users/bob/files/f/`
- **THEN** Core answers `400`

#### Scenario: Required star
- **WHEN** a user writes an application whose star has `"required": true`
- **THEN** Core answers `400`; the same star without `required` is saved

#### Scenario: Config apply, validate and migrate
- **WHEN** an admin applies, validates or migrates (dry run) an application whose star has `"required": true`
- **THEN** the entity is FAILED (`would_fail` for a migration) with `Invalid resource dependencies: resourceDependencies[0]: required is not allowed on the star`

### Requirement: The resource consent status
`resourceConsentStatus` SHALL hold `adminConsented` (the admin consent of the current list holds) and `entries`, one per
declared entry and for a consented star, with `url`, `access` (declared; for an undeclared star, the consented rights),
`consented` (the caller's), `covered` (what the application gets, while the caller may call it) and `required: true`
for an entry other than the star declared `required`.

#### Scenario: Application without a list
- **WHEN** a user consented to the star of an application without `resource_dependencies` and reads
  `GET /v1/consent/<id>`
- **THEN** the document has no `resources` and `resourceConsentStatus.entries` holds only the star, consented and covered

#### Scenario: Required entry in the status
- **WHEN** a user reads `GET /v1/consent/applications/<own bucket>/a`, whose entry targeting
  `files/{current-user}/reports/` is `required`
- **THEN** that entry of `resourceConsentStatus` has `required: true`, and an optional entry has no `required`

#### Scenario: Star marked required in a config-file application
- **WHEN** a config-file application declares its star `required`
- **THEN** the star entry of `resourceConsentStatus` has no `required`

### Requirement: The chain's resource consent status
`GET /v1/consent/{id}` SHALL carry `dependencyResourceConsentStatus`: for each application of the chain other than the
one `{id}` names and its alias target, that the caller may call with their own rights, keyed by the id the chain
declares it under (the one to post to), the caller's status as "The resource consent status" says, with the
application's name in `application`.

#### Scenario: Chain with an application and a model
- **WHEN** a declares b, which declares the star, and the model `chat-gpt-35-turbo` in `dependencies`, and a user who consented to
  nothing reads `GET /v1/consent/applications/<own bucket>/a`
- **THEN** `dependencyResourceConsentStatus` holds only `applications/public/b`, whose star entry has empty `consented`
  and `covered`

#### Scenario: Dependency through an alias
- **WHEN** a declares `aliases/public/bx`, which admits the user and targets b
- **THEN** the status is keyed `aliases/public/bx`, with `application` naming b

#### Scenario: Dependency the caller may not call
- **WHEN** a declares an application the caller may not call with their own rights
- **THEN** `dependencyResourceConsentStatus` has no key for it


## REMOVED Requirements

### Requirement: Consent asked before the start
**Reason**: One way to ask: a client handles the question through the client channel during the call only (design D1).
**Migration**: None; not released. A `required` star of a user's call is decided on use ("Entries that are not
granted"); a client may still read `dependencyResourceConsentStatus` and consent in advance.

### Requirement: The user's own call
**Reason**: It only told which calls were asked before the start.
**Migration**: None.

### Requirement: When a consent would fix the call
**Reason**: It only decided the refusal before the start; "When a refusal asks" decides the refusal during the call.
**Migration**: None.

### Requirement: The coded refusal
**Reason**: Only the Resource API answers the code now (design D4); its body moves to "Body of the coded refusal".
**Migration**: None; not released on the deployment, MCP and Messages routes.
