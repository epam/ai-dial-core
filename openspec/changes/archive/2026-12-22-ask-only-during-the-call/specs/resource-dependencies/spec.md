## MODIFIED Requirements

### Requirement: Resource dependencies in an application
An application MAY carry `resource_dependencies` (`resourceDependencies` in a config file): a list of entries
`{"kind": "dial.resourceLink", "link_id", "target": {"url"}, "access", "delegate"}`. `access` is a non-empty list of
`read` and `write`, in any case, returned as `READ` and `WRITE`. Only a delegated link gives the application access of
its own. Without the section an application SHALL behave as before, apart from a user's consent to its star.

#### Scenario: Valid section stored and returned
- **WHEN** an admin sends `PUT /v1/applications/public/resource-dependency-app` with an entry targeting
  `skills/{current-user}/` (`write`) and an entry targeting `files/public/policies/` (`read`)
- **THEN** Core answers `200` and `GET` of the application returns both entries under `resource_dependencies`

#### Scenario: Config-file spelling
- **WHEN** a config-file application declares `"resourceDependencies": [{"linkId": "lnk_1", "target": {"url":
  "files/public/folder/"}}]`
- **THEN** it is read as the same entry as `"resource_dependencies": [{"link_id": "lnk_1", "target": {"url":
  "files/public/folder/"}}]`

### Requirement: Withdraw admin consent
`DELETE /v1/admin-consent/{deployment_id}` SHALL delete the approval and answer `200`, also when there is none. Calls
started afterwards SHALL receive none of the application's entries except what users' own consents cover, and a key
carrying a star the approval covered SHALL lose it from its next request.

#### Scenario: Withdraw, then call
- **WHEN** an admin withdraws the approval of an application with an explicit entry, and a user without a consent calls it
- **THEN** the application is called and its key carries no grant for that entry

### Requirement: Dependencies resolved into the per-request key
On the chat completions, Responses and Messages routes (`/openai/deployments/{id}/chat/completions`, `/completions`,
`/embeddings`, `/openai/v1/chat/completions`, `/openai/[v1/]responses`, `/anthropic/v1/messages[/count_tokens]`) and
application MCP calls, Core SHALL add to the application's key each covered explicit entry the initiator reaches with
every covered right, and SHALL record only a star an administrator covers at issue, with its rights and covering
record. Entries for one URL add up.

#### Scenario: Star the user's consent covers
- **WHEN** a user whose consent covers the star calls the application
- **THEN** the key records no star; it is decided on use ("User star decided on use")

#### Scenario: Chat completion receives the grant
- **WHEN** a user calls an approved application declaring `prompts/{current-user}/dep-smoke/` with `write`
- **THEN** the application can write under `prompts/<user bucket>/dep-smoke/` with the key it received, and gets `403`
  outside that folder

#### Scenario: Skill and project written through the key
- **WHEN** an approved application declaring `skills/{current-user}/` (or `projects/{current-user}/`) with `read` and
  `write` is called by a user
- **THEN** the application writes a skill (a project) into the user's bucket and reads it back with its key

#### Scenario: Messages and Responses
- **WHEN** a user calls the approved application through `/anthropic/v1/messages` and `/openai/v1/responses`
- **THEN** the key the application receives on each carries the grant

#### Scenario: Token counting
- **WHEN** a user calls the application through `/anthropic/v1/messages/count_tokens`, before and after its entry is approved
- **THEN** both calls reach the upstream; the first key carries no grant for the entry and the second key carries it

#### Scenario: Interceptor in front of the application
- **WHEN** the approved application is protected by an interceptor and a user calls it
- **THEN** the application's key carries the grant

#### Scenario: Explicit entry consented by the user
- **WHEN** a user consented to `files/{current-user}/reports/` (`read`) of an application no administrator approved,
  and calls it
- **THEN** the application reads under `files/<user bucket>/reports/` with its key

### Requirement: The initiator's reach
The initiator (the user, or an API key's project) SHALL reach their own bucket, shares with their rights, public
resources under the folder rules, org-unit content through their unit roles with writes, and review copies they read.
Admin rights SHALL count as `READ` only, when `access.admin.rules` is not empty. Global-reader rights, the calling key's
grants, `appdata` and own definition SHALL NOT count. Folder targets follow "Folder targets that span org units" and
"Handing on a public folder".

#### Scenario: Public target as far as the user reaches
- **WHEN** an approved application declares `files/public/dep-open/` and `files/public/dep-restricted/` (`read`) and the
  user can read only the first under the folder rules
- **THEN** the application reads the first with its key and gets `403` on the second

#### Scenario: Folder spanning an unreadable unit
- **WHEN** org units are on, an approved application declares `files/public/` (`read`), and a user without a role in
  unit `public/Acme/Risk` calls it, directly or through another application's key
- **THEN** the folder is not granted and the application gets `403` on `files/public/Acme/Risk/r.txt`; once the user
  holds a role in every unit the folder spans, it is granted

#### Scenario: Administrator standing does not reach
- **WHEN** an admin, who may write `prompts/public/dep-smoke/`, calls an approved application declaring that folder and
  `prompts/{current-user}/dep-smoke/`, both with `write`
- **THEN** the application writes into the admin's own folder with its key, and gets `403` in the public folder

#### Scenario: Administrator reads through an entry
- **WHEN** an admin calls an approved application declaring `files/public/dep-read/` with `read`, which the admin's
  rights cover and the folder rules do not, directly or through another application's key
- **THEN** the application reads the folder with its key; with `access.admin.rules` set to `[]` it is not granted

#### Scenario: Global reader standing does not reach
- **WHEN** a user with role `global-reader` calls an approved application declaring `files/<another user's bucket>/gr/`
  (`read`), which the user's own token reads
- **THEN** the entry is not granted and the application gets `403` on `files/<another user's bucket>/gr/a.txt`

#### Scenario: Unit approver reads a review copy through an entry
- **WHEN** org units are on, the unit `Acme` gives `admin` to the user, a publication into `public/Acme/` is pending, and an
  approved application declares the folder of its review copies with `read`
- **THEN** the call succeeds and the application reads the review copy with its key; for a user who reviews nothing the
  call goes on without the entry and the application gets `403` when it reads the review copy

#### Scenario: Unit editor writes inside a project through an entry
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `projects/public/Acme/p/files/refs/` with `write`
- **THEN** the application writes `projects/public/Acme/p/files/refs/a.txt` with its key and gets `403` on
  `projects/public/Acme/p/files/docs/b.txt`

#### Scenario: Unit viewer reads a unit folder
- **WHEN** org units are on, the unit `Acme` gives `viewer` to the user, and an approved application declares
  `files/public/Acme/` with `read`
- **THEN** the call succeeds and the application reads `files/public/Acme/a.txt` with its key

#### Scenario: Unit editor reaches a unit folder
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `files/public/Acme/` with `write`
- **THEN** the application writes `files/public/Acme/b.txt` with its key

#### Scenario: Public folder target over a folder the rules hide
- **WHEN** an approved application declares `files/public/dep-parent/` (`read`) and `public/dep-parent/hidden/` has
  rules only admins match
- **THEN** the folder is not granted and the application gets `403` on `files/public/dep-parent/hidden/some.txt`

### Requirement: MCP delivery of dependency grants
For an MCP application with `mcp.forwardPerRequestKey` (the default), Core SHALL send one per-request key per request,
the same on a redirect, carrying the resolved grants. With `forwardPerRequestKey: false` no key is sent and nothing is
granted. A request whose Content-Type is not JSON, or whose JSON is not an object, SHALL skip resolution.

#### Scenario: Grant on the MCP key
- **WHEN** a user calls an approved MCP application declaring `prompts/{current-user}/mcp-demo/`
- **THEN** the key sent as `API-KEY` can write under that folder

#### Scenario: Redirect keeps the key
- **WHEN** the MCP upstream answers the first attempt with a trailing-slash redirect
- **THEN** the second attempt carries the same key with the grant

#### Scenario: Key forwarding off
- **WHEN** a user or project API key calls an MCP application with `forwardPerRequestKey: false` and a declared entry
- **THEN** the call goes on and its upstream receives no per-request key

#### Scenario: Non-JSON request
- **WHEN** a user sends a non-JSON `POST` to an MCP application with key forwarding whose entry is not approved
- **THEN** the call succeeds, the upstream receives a key it can use, and the key carries no grant for the target

### Requirement: User consent document of a declaring application
For any application, or an alias of one, `GET /v1/consent/{id}` SHALL return the document, also when it is accepted,
with the declaration in `resources` (`url` as declared, `access`; absent without a list) and `resourceConsentStatus`
("Resource consent status entries"). Acceptance SHALL follow `features.consentRequired` alone, and a stored consent SHALL be
compared without `resources`.

#### Scenario: Declaration in the consent document
- **WHEN** a user reads `GET /v1/consent/<id>` of an application that declares `skills/{current-user}/` and sets no
  `consentRequired`
- **THEN** the answer is accepted, its document lists `skills/{current-user}/`, and `resourceConsentStatus.entries` shows it
  with empty `consented` and `covered`

#### Scenario: Alias of a declaring application
- **WHEN** a user reads `GET /v1/consent/<alias>` of an alias whose target declares `files/{current-user}/reports/`
  and sets no `consentRequired`
- **THEN** the answer is accepted and its document lists `files/{current-user}/reports/`

#### Scenario: Stored deployment consent survives a changed list
- **WHEN** a user accepted the deployment consent of a `consentRequired` application, and the application's list then
  changes
- **THEN** `GET /v1/consent/<id>` still answers accepted

### Requirement: Delegated links of an application
An application of the config file or of the platform bucket MAY hold delegated links next to its other entries. A
link SHALL meet what router-deployment "Delegated links of a router" asks of an entry. Core SHALL answer `400`
`Invalid resource dependencies: ` to a write of a platform application whose link does not, and to a write of an
application of another bucket that holds a link, an admin's included. A link that does not, or whose application is
of another bucket, SHALL grant nothing.

#### Scenario: Platform application
- **WHEN** an admin sends `PUT /v1/applications/platform/linked-plt` with `resource_dependencies` that hold
  `{"kind": "dial.resourceLink", "link_id": "l1", "target": {"url": "models/platform/hidden-model"}, "delegate": true,
  "access": ["read"]}`
- **THEN** Core answers `200`, and `GET /v1/applications/platform/linked-plt` returns the entry with `delegate: true`

#### Scenario: Application of a user
- **WHEN** a user sends `PUT /v1/applications/<own bucket>/app` with the same entry
- **THEN** Core answers `400`

#### Scenario: Link that breaks the entry rules
- **WHEN** an admin writes a platform application whose delegated link has `access: ["read", "write"]`, or targets
  `files/public/policies/`, `toolsets/platform/search` or `applications/public/some-app`
- **THEN** each write is answered `400`

#### Scenario: Link of a config-file application that breaks the entry rules
- **WHEN** the config-file application `broken-app` declares a delegated link to `models/platform/hidden-model` with
  `access: ["read", "write"]`, a caller calls it, and `broken-app` calls `hidden-model` with the key it received
- **THEN** the config loads, `broken-app` is called as an application without that entry is, and its call of
  `hidden-model` answers `403`

#### Scenario: Request and link in one section
- **WHEN** a platform application declares `files/public/policies/` with `read` and no `delegate`, and a delegated
  link to `models/platform/hidden-model`
- **THEN** Core answers `200`, and the first entry is resolved as before

#### Scenario: Manifest with a link that breaks the entry rules
- **WHEN** an admin applies a manifest of a platform application whose delegated link has `access: ["read", "write"]`,
  with `precheck: true`
- **THEN** Core answers `422`, and the application is `FAILED` with a message starting `Invalid resource dependencies`

### Requirement: Folder targets that span org units
A folder target that spans org units SHALL keep only the rights the initiator's unit roles give in every unit it spans,
as a grant on the folder reaches them all; the initiator's admin rights SHALL add `READ`.

#### Scenario: Administrator reads a folder spanning units
- **WHEN** org units are on, an admin without a unit role calls an approved application declaring `files/public/`
  (`read`)
- **THEN** the folder is granted and the application reads `files/public/Acme/Risk/r.txt` with its key

#### Scenario: Write on a folder spanning a unit the user only reads
- **WHEN** org units are on, the unit `Acme` gives `editor` and its child `Acme/Risk` gives `viewer` to the user, and an
  approved application declares `files/public/Acme/` with `write`
- **THEN** the entry is not granted; the call goes on and the application's write to the folder is refused

### Requirement: The chain's resource consent status
`GET /v1/consent/{id}` SHALL carry `dependencyResourceConsentStatus`: for each application of the chain other than the
one `{id}` names and its alias target, that the caller may call with their own rights, keyed by the id the chain
declares it under (the one to post to), the caller's status as "Resource consent status entries" says, with the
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

#### Scenario: File directly inside a declared folder
- **WHEN** an application declares `files/{current-user}/reports/` with `read`, no administrator or user consent covers
  it, and the user can read `files/<user bucket>/reports/first.txt` and calls the application, which reads that file
- **THEN** Core answers the application's read with the coded `403`; after the user's consent to the star with `read`,
  the same key reads the file successfully

#### Scenario: File nested inside a declared folder
- **WHEN** the same application reads `files/<user bucket>/reports/current/first.txt` which the user can read
- **THEN** Core answers the coded `403`; after the user's consent to the star with `read`, the same key reads the file

#### Scenario: Project file outside the declared folder
- **WHEN** the same application reads `projects/<user bucket>/first-project/files/readme.md` which the user can read
- **THEN** Core answers the coded `403`; after the user's consent to the star with `read`, the same key reads the file

#### Scenario: Project file without a list
- **WHEN** an application with no list reads `projects/<user bucket>/first-project/files/readme.md` which the user can
  read, and the user has not consented to the star
- **THEN** Core answers the coded `403`; after the user's consent to the star with `read`, the same key reads the file

### Requirement: When a refusal asks
A refusal SHALL ask only when all hold: the initiator is a user's JWT with a user id; the key's star is decided on use
("User star decided on use"); the star could give the right (the declared `access`, at most
`READ` on applications and toolsets); the user holds it on the resource; the user may call the application along the
path of the call. Otherwise the plain `403`. Whether the application can then ask the user is the application's own.

#### Scenario: The user cannot read the resource either
- **WHEN** the application reads another user's file that is not shared with the user
- **THEN** Core answers the plain `403`

#### Scenario: API key
- **WHEN** a project API key calls the application, and it reads `files/<project bucket>/a.txt`
- **THEN** Core answers the plain `403`

#### Scenario: Write beyond the declared rights
- **WHEN** the application declares the star with `["read"]` and writes the user's file
- **THEN** Core answers the plain `403`

#### Scenario: Write with a read-only consent
- **WHEN** the application declares the star with `["read", "write"]`, the user consented with `read`, and the
  application writes the user's file
- **THEN** Core answers the coded `403`

#### Scenario: Write on the user's application
- **WHEN** the application writes `applications/<user bucket>/other` with its key
- **THEN** Core answers the plain `403`

#### Scenario: Star covered by the administrator
- **WHEN** an administrator's approval covered the star at issue and is withdrawn during the call, and the application
  reads the user's file
- **THEN** Core answers the plain `403`

#### Scenario: Application the user may no longer call
- **WHEN** the user lost the right to call the application during the call, and it reads the user's file
- **THEN** Core answers the plain `403`

## REMOVED Requirements

### Requirement: Write-time shape of resource dependencies
**Reason**: Covered by "Shape rules for resource dependency writes".
**Migration**: None; no stored record depends on it.

### Requirement: Entries that are not granted
**Reason**: Covered by "Calls with ungranted entries".
**Migration**: None; no stored record depends on it.

### Requirement: Dependencies at every hop
**Reason**: Covered by "Resolving the callee's dependencies".
**Migration**: None; no stored record depends on it.

### Requirement: The resource consent status
**Reason**: Covered by "Resource consent status entries".
**Migration**: None; no stored record depends on it.

### Requirement: Consent asked before the start
**Reason**: Core asks nothing before the start; consent is asked during the call ("Consent asked during the call").
**Migration**: None; no stored record depends on it.

### Requirement: The user's own call
**Reason**: No call is refused before the start, so no call is classed as the user's own for that purpose.
**Migration**: None; no stored record depends on it.

### Requirement: When a consent would fix the call
**Reason**: Covered by "When a refusal asks", which applies to single-resource Resource API refusals.
**Migration**: None; no stored record depends on it.

### Requirement: The coded refusal
**Reason**: Covered by "When a refusal asks" and "Body of the coded refusal".
**Migration**: None; no stored record depends on it.

### Requirement: A star no administrator covers is decided on use
**Reason**: Covered by "User star decided on use".
**Migration**: None; no stored record depends on it.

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

### Requirement: Shape rules for resource dependency writes
On `PUT /v1/applications/...` (platform bucket included), Core SHALL answer `400` `Invalid resource dependencies: ` with
every violation when an entry is null, has a `kind` other than `dial.resourceLink`, a missing or duplicate `link_id`, a
missing `target.url`, an empty `access`, `share` in `access`, or a target that is not declarable; over 100 entries are
reported alone. Admin config apply, validate and file migrate SHALL fail such an application with the same message.

#### Scenario: Malformed entries
- **WHEN** an admin writes an application whose entry has `kind: "dial.resource"`, or has an empty `access`
- **THEN** each write is answered `400`

#### Scenario: Platform config entity
- **WHEN** an admin sends `PUT /v1/applications/platform/<name>` with an entry targeting `users/bob/files/f/`
- **THEN** Core answers `400`

#### Scenario: Config apply, validate and migrate
- **WHEN** an admin applies, validates or migrates (dry run) an application whose entry has an empty `access`
- **THEN** the entity is FAILED (`would_fail` for a migration) with an `Invalid resource dependencies` message

### Requirement: Calls with ungranted entries
An entry that is not covered, or whose target the initiator cannot reach with every covered right, SHALL NOT be added.
The call SHALL go on without that entry. A later refusal of a resource access SHALL follow "Consent asked during the call".

#### Scenario: Entry without approval
- **WHEN** a user calls an application whose entry has no approval and no consent of the user, through chat completions,
  Messages or Responses
- **THEN** the application is called without that entry

#### Scenario: Optional entry without approval
- **WHEN** a user calls an application whose entry has no approval and no consent of the user
- **THEN** the call succeeds and the application gets `403` on the target with its key

#### Scenario: List changed after approval
- **WHEN** an approved application changes its list and a user who did not consent calls it
- **THEN** the call goes on without the entries, until the new list is approved or the user consents

#### Scenario: Star without cover
- **WHEN** a config-file application declares a star that is not covered, and a user calls it, or a project API key calls it
- **THEN** the application is called; for the user, its read of `files/<user bucket>/a.txt` gets the coded `403` of
  "Consent asked during the call"

#### Scenario: Star of a declared dependency
- **WHEN** a user calls application a, which declares b in `dependencies`, b's star is not covered, and a calls b
- **THEN** a and b are called, and b's read of the user's file gets the coded `403` naming b

### Requirement: Resolving the callee's dependencies
When an application calls another application with its per-request key, Core SHALL resolve the called application's own
list for the same initiator, on chat completions and MCP alike. A grant held by the calling key SHALL NOT count as the
initiator's reach.

#### Scenario: Chained call resolves the callee's list
- **WHEN** a user calls application A, A calls approved application B, and B declares
  `prompts/{current-user}/...` with `write`
- **THEN** B's key carries the grant on the user's bucket

#### Scenario: Entry of the callee unreachable
- **WHEN** B's entry targets a resource the user cannot reach and A calls B
- **THEN** B is called without a grant for the entry; its access to the unreachable resource is refused

#### Scenario: Caller's grants do not widen the callee
- **WHEN** A's key holds `files/<admin bucket>/secret.txt` in its own `perRequestSharedResources`, B declares the same
  target with `write`, and the user cannot reach it on their own standing
- **THEN** B's key carries no grant for it

### Requirement: Resource consent status entries
`resourceConsentStatus` SHALL hold `adminConsented` (the admin consent of the current list holds) and `entries`, one per
declared entry and for a consented star, with `url`, `access` (declared; for an undeclared star, the consented rights),
`consented` (the caller's) and `covered` (rights covered by administrator approval or user resource consent, not a
guarantee of effective resource access). Initiator reach and existing authorization still apply.

#### Scenario: Application without a list
- **WHEN** a user consented to the star of an application without `resource_dependencies` and reads
  `GET /v1/consent/<id>`
- **THEN** the document has no `resources` and `resourceConsentStatus.entries` holds only the star, consented and covered

#### Scenario: Declared entry in the status
- **WHEN** a user reads `GET /v1/consent/applications/<own bucket>/a`, whose entry targets
  `files/{current-user}/reports/`
- **THEN** the status entry contains its declared rights and the consented and covered rights

### Requirement: User star decided on use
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
