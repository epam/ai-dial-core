# resource-dependencies Specification

## Purpose
How an application declares the DIAL resources outside its own `appdata` that it needs on the calling user's behalf
(`resource_dependencies`), the write-time rules for that declaration, the admin consent API that approves it and the
record it keeps, and how Core resolves an approved declaration into the per-request key at every hop of a call: what
the initiator's own reach counts, which calls resolve, what fails a call, and what the user consent document shows.
How a per-request key carries and enforces grants is the app-to-model-accounting and resource-access-control
capabilities; audit lines are described in the change's design.

## Requirements

### Requirement: Resource dependencies in an application
An application MAY carry `resource_dependencies` (`resourceDependencies` in a config file): a list of entries
`{"kind": "dial.resourceLink", "link_id", "target": {"url"}, "access", "required", "delegate"}`. `access` is a non-empty
list of `read` and `write`, in any case, returned as `READ` and `WRITE`; `required` defaults to `false`. Only a
delegated link gives the application access of its own. Without the section an application SHALL behave as before,
apart from a user's consent to its star.

#### Scenario: Valid section stored and returned
- **WHEN** an admin sends `PUT /v1/applications/public/resource-dependency-app` with an entry targeting
  `skills/{current-user}/` (`write`, `required: true`) and an entry targeting `files/public/policies/` (`read`)
- **THEN** Core answers `200` and `GET` of the application returns both entries under `resource_dependencies`

#### Scenario: Config-file spelling
- **WHEN** a config-file application declares `"resourceDependencies": [{"linkId": "lnk_1", "target": {"url":
  "files/public/folder/"}}]`
- **THEN** it is read as the same entry as `"resource_dependencies": [{"link_id": "lnk_1", "target": {"url":
  "files/public/folder/"}}]`

### Requirement: Target of a resource dependency
`target.url` SHALL be `<type>/{current-user}/<path>`, standing for the bucket of whoever calls the application,
`<type>/<bucket>/<path>`, a fixed bucket, or `*`, the star (see "The star entry"). `<type>` is one of `applications`,
`conversations`, `files`, `projects`, `prompts`, `skills`, `toolsets`. A URL ending with `/` is a folder that covers
everything under it.

#### Scenario: Accepted targets
- **WHEN** a section declares `files/public/policies/`, `skills/{current-user}/`, `projects/{current-user}/`,
  `prompts/public/my-prompt` or `*`
- **THEN** the shape check accepts each of them

### Requirement: Write-time shape of resource dependencies
On `PUT /v1/applications/...` and on the platform config entity `PUT /v1/applications/platform/...`, Core SHALL answer
`400` `Invalid resource dependencies: ` with every violation when an entry is null, has a `kind` other than
`dial.resourceLink`, a missing or duplicate `link_id`, a missing `target.url`, an empty `access`, `share` in `access`, or
a target that is not declarable. More than 100 entries SHALL be reported alone. Messages use the config-file spelling.

#### Scenario: Malformed entries
- **WHEN** an admin writes an application whose entry has `kind: "dial.resource"`, or has an empty `access`
- **THEN** each write is answered `400`

#### Scenario: Platform config entity
- **WHEN** an admin sends `PUT /v1/applications/platform/<name>` with an entry targeting `users/bob/files/f/`
- **THEN** Core answers `400`

### Requirement: No write on applications and toolsets
An entry SHALL NOT declare `write` on an `applications` or `toolsets` target: a write SHALL be answered `400`, and such
an entry from a config file SHALL add nothing to the key. `read` on these targets SHALL stay allowed.

#### Scenario: Write on applications and toolsets
- **WHEN** an admin writes an application declaring `applications/{current-user}/` or `toolsets/public/x/` with `write`
- **THEN** the write is answered `400`; the same targets with `read` only are accepted

#### Scenario: Write on applications from a config file
- **WHEN** an approved config-file application declares `applications/public/apps/` with `read` and `write`, and
  `toolsets/public/kit/` with `read`, and the user can write both
- **THEN** the key carries `read` on `toolsets/public/kit/` and nothing for `applications/public/apps/`

### Requirement: Declarable targets
A target other than the star SHALL NOT be declarable when it has an unknown type, starts with `users/` (the old
personal spelling), has the `{current-user}` placeholder outside the bucket segment, has no folder or resource inside
the bucket (a type root, or a bucket without `/`), has an empty, `.` or `..` element or one containing `*`, or has an
element that is not a valid encoded resource name.

#### Scenario: Rejected targets
- **WHEN** an admin writes an application whose entry targets `users/bob/files/f/`, `files/public/*/`,
  `files/public/%7Bcurrent-user%7D/` or `buckets/public/f/`
- **THEN** each write is answered `400`

#### Scenario: Placeholder alone is not a target
- **WHEN** an application declares `{current-user}/` or `current-user/rootstuff/`
- **THEN** the write is answered `400`

### Requirement: Shape checks in the admin manifest API
`POST /v1/admin/apply` and `POST /v1/admin/validate` SHALL report an application whose section breaks the shape rules as
`FAILED`, with the same message. With `precheck: true` apply SHALL answer `422` and write nothing; with
`precheck: false` it SHALL apply the other entries. Core SHALL NOT check applications from a config file on load.

#### Scenario: Apply with precheck
- **WHEN** an admin applies a batch of a valid model and an application with an entry targeting `users/bob/files/f/`,
  with `precheck: true`
- **THEN** Core answers `422`, the application is `FAILED` with a message starting `Invalid resource dependencies`, and
  neither entity is written

#### Scenario: Apply without precheck
- **WHEN** the same batch is applied with `precheck: false`
- **THEN** Core answers `200` with `applied: 1` and `failed: 1`; the model is written and the application is not

#### Scenario: Validate
- **WHEN** an admin validates a manifest whose application has an entry targeting `users/bob/files/f/`
- **THEN** `POST /v1/admin/validate` reports it `FAILED`

### Requirement: Admin consent is for administrators
An approval is the admin consent of an application's list. `GET`, `POST` and `DELETE /v1/admin-consent/{deployment_id}`
SHALL be answered `403` for a caller without explicit admin access, a per-request key included, before the id is
resolved.

#### Scenario: Non-administrator
- **WHEN** a user sends `GET`, `POST` or `DELETE /v1/admin-consent/applications/public/dependency-consent-app`
- **THEN** Core answers `403`

#### Scenario: Per-request key of an administrator's call
- **WHEN** an application called by an admin sends `GET`, `POST` or `DELETE /v1/admin-consent/<id>` with the key it
  received
- **THEN** Core answers `403`

#### Scenario: No admin rules
- **WHEN** no admin rules are configured and a caller sends `POST /v1/admin-consent/<id>`
- **THEN** Core answers `403`

### Requirement: Admin consent id
`{deployment_id}` SHALL be a config-file application's name (a platform application's included) or
`applications/{bucket}/{path}`. An id that is not an application SHALL get `404`; an application the admin cannot read
SHALL get `403`. The application's `userRoles` SHALL NOT matter.

#### Scenario: Unknown id
- **WHEN** an admin sends `GET`, or `POST` with a well-formed body, to `/v1/admin-consent/unknown-app`, or `GET
  /v1/admin-consent/files/public/x`
- **THEN** Core answers `404`

#### Scenario: Application in another user's bucket
- **WHEN** an admin sends `GET` or `POST /v1/admin-consent/applications/<user bucket>/app`
- **THEN** Core answers `403`

### Requirement: Where an application can be approved
`POST /v1/admin-consent/{deployment_id}` SHALL answer `403` for an application that is not from a config file, in the
public or a review bucket, or in the administrator's own bucket, whatever the administrator can read.

#### Scenario: Readable application in a user's bucket
- **WHEN** an admin who reads a user's application as a global reader sends `POST
  /v1/admin-consent/applications/<user bucket>/app`
- **THEN** Core answers `403`

#### Scenario: Application in the administrator's own bucket
- **WHEN** an admin sends `POST /v1/admin-consent/applications/<admin bucket>/app` for an application that declares a list
- **THEN** Core answers `200`

#### Scenario: Config application outside the admin's roles
- **WHEN** a config application is limited by `userRoles` to a role the admin does not have, and the admin reads its
  status
- **THEN** Core answers `200`

### Requirement: Grant admin consent
`POST /v1/admin-consent/{deployment_id}` with `{"resources": [{"url", "access"}, ...]}` SHALL store the approval and
answer `200` when the list equals each declared entry's `target.url` and `access`, in declaration order; otherwise `409`,
storing nothing. The body is checked first: a missing or malformed body, or an application that declares nothing, SHALL
get `400`. A new approval replaces the previous one.

#### Scenario: Reviewed list matches
- **WHEN** an admin posts an empty body, and then the application's current list
- **THEN** the first is answered `400`, the second `200`

#### Scenario: List changed since the review
- **WHEN** the application's list changed after the admin read it, and the admin posts the old list
- **THEN** Core answers `409` and the application stays unapproved

#### Scenario: Application without a section
- **WHEN** an admin posts `{"resources":[]}` for an application without `resource_dependencies`
- **THEN** Core answers `400`

### Requirement: Admin consent record
Core SHALL store an approval as one record per application in the public bucket, holding the approved `url` and
`access` of each entry, `grantedBy` (the admin's user id, or the project of the API key used) and `grantedAt` (epoch
milliseconds). No Resource API path SHALL reach the record.

#### Scenario: API key administrator
- **WHEN** an admin project key grants the approval
- **THEN** `GET /v1/admin-consent/<id>` reports `grantedBy` as that key's project

#### Scenario: Record out of the Resource API's reach
- **WHEN** an admin sends `GET /v1/admin_consent/public/<id>` after granting the approval
- **THEN** Core answers `404`

#### Scenario: Config name with a percent sign
- **WHEN** an admin approves, then deletes, the platform application `a%2Fb`
- **THEN** the record is keyed `a%2Fb`, not `a/b`, and the delete answers `204`

#### Scenario: Id too long for a record
- **WHEN** an application's admin-consent record would exceed the storage path limit
- **THEN** `POST /v1/admin-consent/<id>` answers `400`, the application never resolves its dependencies, and deleting it
  answers `200`

### Requirement: Admin consent status
`GET /v1/admin-consent/{deployment_id}` SHALL answer `{"consented": false}` when there is no record. With a record it
SHALL add `stale`, `grantedBy`, `grantedAt` and `grantedResources`, and answer `consented: true, stale: false` when the
record matches the current list, else `consented: false, stale: true`, an application that no longer declares
anything included. `consented` SHALL be exactly the condition the check at key issue uses; a key already issued
follows "When the cover is decided".

#### Scenario: Tri-state
- **WHEN** an admin reads the status before approving, after approving, after the list changed, and after withdrawing
- **THEN** the answers are `{"consented": false}`; `consented: true` with `stale: false`; `consented: false` with
  `stale: true` and the earlier `grantedBy`, `grantedAt` and `grantedResources`; and `{"consented": false}`

#### Scenario: Application without a section
- **WHEN** an admin reads the status of an application that never had `resource_dependencies`
- **THEN** Core answers `200` `{"consented": false}`

### Requirement: Withdraw admin consent
`DELETE /v1/admin-consent/{deployment_id}` SHALL delete the approval and answer `200`, also when there is none. Calls
started afterwards SHALL receive none of the application's entries except what users' own consents cover, and a key
carrying a star the approval covered SHALL lose it from its next request.

#### Scenario: Withdraw, then call
- **WHEN** an admin withdraws the approval of an application with a `required` entry, and a user calls it
- **THEN** the call is answered `403`

### Requirement: The approval follows the application
Deleting an application SHALL delete its approval, a platform application's included. Moving an application, and
approving the publication of one, SHALL take the source's approval to the destination; when the source has none, the
destination's approval SHALL be deleted. A copy SHALL start unapproved, also over an approved application. An
application created again at a deleted one's id SHALL start unapproved.

#### Scenario: Delete and create again
- **WHEN** an approved application is deleted and created again with the same list
- **THEN** `GET /v1/admin-consent/<id>` answers `{"consented": false}`

#### Scenario: Move and copy
- **WHEN** an approved application is moved, and another is copied from it
- **THEN** the moved one is approved at its new id and nothing remains at the old id; the copy is not approved

#### Scenario: Moved over an approved application
- **WHEN** an unapproved application is moved with `overwrite` onto an approved one
- **THEN** the destination is not approved

#### Scenario: Copied over an approved application
- **WHEN** an application with the same list and another endpoint is copied with `overwrite` onto an approved one
- **THEN** the destination has the copied endpoint and is not approved

#### Scenario: Copy failing after it wrote the application
- **WHEN** a copy with `overwrite` onto an approved application writes the application and then fails on its files
- **THEN** the destination is not approved

#### Scenario: Publication approved
- **WHEN** an admin approves the review copy's list and then the publication of a user's application
- **THEN** the published application is approved and a call to it receives its entries

#### Scenario: Application swapped under an approved review copy
- **WHEN** an admin approves a review copy and then updates the publication to another source application with the same
  list and the same target
- **THEN** the new review copy and, after approval, the published application are not approved

### Requirement: Non-admin writes keep the approval only when display fields changed
An update that removes the list SHALL delete the approval. A write by a non-admin SHALL delete the approval unless the
application as stored differs only in display fields (`display_name`, `display_version`, `icon_url`, `description`,
`intro`, `description_keywords`) or `reference`; fields `GET` adds, what the write keeps from the stored application,
and external service secrets SHALL NOT count. An administrator's edit SHALL keep the approval unless the list is
removed.

#### Scenario: List removed and restored
- **WHEN** an update removes an approved application's list, and a later update restores it
- **THEN** `GET /v1/admin-consent/<id>` answers `{"consented": false}` after each

#### Scenario: Non-admin changes endpoint — approval dropped
- **WHEN** an administrator approves an application, and then an org-unit editor changes only the endpoint (keeping
  the list)
- **THEN** the application is not approved after the editor's write

#### Scenario: Non-admin changes an interface base url or the responses endpoint — approval dropped
- **WHEN** an administrator approves an application, and then an org-unit editor puts it back without the list,
  changing only `interfaces.openaiChatCompletions.base_url`, `interfaces.anthropicMessages.base_url` or
  `responses_endpoint`
- **THEN** the application is not approved after the editor's write

#### Scenario: Non-admin changes only display name — approval kept
- **WHEN** an administrator approves an application, and then an org-unit editor changes only `display_name` (keeping
  the list and the endpoint)
- **THEN** the application is approved after the editor's write

#### Scenario: Non-admin read-modify-write of the description — approval kept
- **WHEN** an administrator approves an application (also one with an external service secret, a route secret, or a
  deployed function), and then an org-unit editor GETs it, changes only `description` and PUTs the response back
- **THEN** the application is approved after the editor's write

#### Scenario: Non-admin omits the external services — approval kept
- **WHEN** an administrator approves an application with an external service, and then an org-unit editor PUTs it
  without `external_services`, changing only `description`
- **THEN** the stored services are kept and the application is approved after the editor's write

### Requirement: A non-admin external service write drops the approval
A `PUT` or `DELETE /v1/applications/{id}/external-services/{service}` by a caller without explicit admin access SHALL
delete the approval of an application that declares a list.

#### Scenario: Non-admin changes an external service — approval dropped
- **WHEN** an administrator approves an application with an external service, and then an org-unit editor sends `PUT`
  or `DELETE /v1/applications/<id>/external-services/<service>`
- **THEN** the application is not approved after the editor's write; the same `PUT` by an administrator keeps it

### Requirement: Dependencies resolved into the per-request key
On the chat completions, Responses and Messages routes (`/openai/deployments/{id}/chat/completions`, `/completions`,
`/embeddings`, `/openai/v1/chat/completions`, `/openai/[v1/]responses`, `/anthropic/v1/messages[/count_tokens]`) and
application MCP calls, Core SHALL add to the application's key each covered explicit entry the initiator reaches with
every covered right, and SHALL record a star covered at issue, declared or not, with its rights and the covering
record. Entries for one URL add up.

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
- **WHEN** a user calls the application through `/anthropic/v1/messages/count_tokens`, before and after its `required`
  entry is approved
- **THEN** the first call is answered `403` without reaching the upstream, and on the second the application's key
  carries the grant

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
  approved application declares the folder of its review copies with `read` and `required`
- **THEN** the call succeeds and the application reads the review copy with its key; a user who reviews nothing gets
  `403` on the call

#### Scenario: Unit editor writes inside a project through an entry
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `projects/public/Acme/p/files/refs/` with `write`
- **THEN** the application writes `projects/public/Acme/p/files/refs/a.txt` with its key and gets `403` on
  `projects/public/Acme/p/files/docs/b.txt`

#### Scenario: Unit viewer reads a unit folder
- **WHEN** org units are on, the unit `Acme` gives `viewer` to the user, and an approved application declares
  `files/public/Acme/` with `read` and `required`
- **THEN** the call succeeds and the application reads `files/public/Acme/a.txt` with its key

#### Scenario: Unit editor reaches a unit folder
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and an approved application declares
  `files/public/Acme/` with `write`
- **THEN** the application writes `files/public/Acme/b.txt` with its key

#### Scenario: Public folder target over a folder the rules hide
- **WHEN** an approved application declares `files/public/dep-parent/` (`read`) and `public/dep-parent/hidden/` has
  rules only admins match
- **THEN** the folder is not granted, and the application gets `403` on `files/public/dep-parent/hidden/some.txt`

### Requirement: Entries that are not granted
An entry that is not covered, or whose target the initiator cannot reach with every covered right, SHALL NOT be added.
When any such entry is `required`, Core SHALL answer the call `403` `Required resource dependencies are not
accessible: <target urls>`, except as "Consent asked before the start" says; otherwise the call SHALL go on without the
entry.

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
- **WHEN** a project API key calls a public application whose star is `required`, without approval
- **THEN** Core answers `403` `Required resource dependencies are not accessible: *` and the upstream is not called

### Requirement: Dependencies at every hop
When an application calls another application with its per-request key, Core SHALL resolve the called application's own
list for the same initiator, on chat completions and MCP alike. A grant held by the calling key SHALL NOT count as the
initiator's reach.

#### Scenario: Chained call resolves the callee's list
- **WHEN** a user calls application A, A calls approved application B, and B declares
  `prompts/{current-user}/...` with `write`
- **THEN** B's key carries the grant on the user's bucket

#### Scenario: Required entry of the callee unreachable
- **WHEN** B's `required` entry targets a resource the user cannot reach
- **THEN** A's call to B is answered `403` `Required resource dependencies are not accessible: ...` and B is not called

#### Scenario: Caller's grants do not widen the callee
- **WHEN** A's key holds `files/<admin bucket>/secret.txt` in its own `perRequestSharedResources`, B declares the same
  target with `write`, and the user cannot reach it on their own standing
- **THEN** B's key carries no grant for it

### Requirement: MCP delivery of dependency grants
For an MCP application with `mcp.forwardPerRequestKey` (the default), Core SHALL send one per-request key per request,
the same on a redirect, carrying the resolved grants. With `forwardPerRequestKey: false` no key is sent and nothing is
granted, and a `required` entry SHALL fail the call `403` ending `— dependency grants cannot be delivered to this
application`. A request whose Content-Type is not JSON, or whose JSON is not an object, SHALL skip resolution.

#### Scenario: Grant on the MCP key
- **WHEN** a user calls an approved MCP application declaring `prompts/{current-user}/mcp-demo/`
- **THEN** the key sent as `API-KEY` can write under that folder

#### Scenario: Redirect keeps the key
- **WHEN** the MCP upstream answers the first attempt with a trailing-slash redirect
- **THEN** the second attempt carries the same key with the grant

#### Scenario: Key forwarding off
- **WHEN** an approved MCP application with `forwardPerRequestKey: false` declares an optional entry, and another a
  `required` one
- **THEN** the first call succeeds and its upstream receives no `API-KEY`; the second is answered `403` saying that
  dependency grants cannot be delivered to this application

#### Scenario: Non-JSON request
- **WHEN** a user sends a non-JSON `POST` to an MCP application with key forwarding whose `required` entry is not
  approved
- **THEN** the call succeeds, the upstream receives a key it can use, and the key carries no grant for the target

### Requirement: User consent document of a declaring application
For any application, or an alias of one, `GET /v1/consent/{id}` SHALL return the document, also when it is accepted,
with the declaration in `resources` (`url` as declared, `access`; absent without a list) and `resourceConsentStatus`
("The resource consent status"). Acceptance SHALL follow `features.consentRequired` alone, and a stored consent SHALL be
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

### Requirement: Delegated links
An entry with `delegate: true` is a delegated link: a right its holder gives its callers, whatever their rights on
the target. Only a deployment only an admin can write SHALL hold one: a router, and an application of the config
file or platform bucket. The requirements on targets and their declarable types, on consent and on how entries
reach the key SHALL apply only to the other entries; the other shape rules and the admin manifest API apply to
every entry. `delegate` defaults to `false`.

#### Scenario: Delegated link in an application of the public bucket
- **WHEN** an admin sends `PUT /v1/applications/public/resource-dependency-app` with an entry targeting
  `models/platform/hidden-model` (`read`) and `delegate: true`
- **THEN** Core answers `400` with a message starting `Invalid resource dependencies`

#### Scenario: Entry without the field
- **WHEN** an application declares an entry without `delegate`, or with `delegate: false`
- **THEN** the entry is read as before, and `GET` of the application returns it without `delegate`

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
- **WHEN** an admin writes a platform application whose delegated link has `access: ["read", "write"]`, has
  `required: true`, or targets `files/public/policies/`, `toolsets/platform/search` or `applications/public/some-app`
- **THEN** each write is answered `400`

#### Scenario: Link of a config-file application that breaks the entry rules
- **WHEN** the config-file application `broken-app` declares a delegated link to `models/platform/hidden-model` with
  `access: ["read", "write"]` and `required: true`, a caller calls it, and `broken-app` calls `hidden-model` with the
  key it received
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

### Requirement: Links to routers and aliases
A delegated link to a router SHALL grant a call of the router and nothing the router chooses: its candidates SHALL
be granted by the router's own links, or else checked against the caller's rights. A delegated link to an alias
SHALL grant what a caller the alias admits gets: the alias grants its target, a router included, and a router behind
it answers under the alias's name. A link to an alias of type `toolset` SHALL grant nothing.

#### Scenario: Alias over a router
- **WHEN** `linked-app` has a delegated link to `aliases/platform/tier-front`, which has `userRoles: []` and targets
  `routers/r-linked`, `r-linked` has `userRoles: []` and a delegated link to `aliases/platform/hidden-alias` and
  answers `{"candidates": ["hidden-alias"]}`, and `linked-app` sends a chat completion to `tier-front` with the key
  it received
- **THEN** that call answers `200` with the answer of `hidden-model` and `"model": "tier-front"`, the key the model
  receives has `executionPath` `["linked-app", "tier-front", "r-linked", "hidden-alias", "hidden-model"]`, and the
  same caller gets `403` from `tier-front`, `r-linked`, `hidden-alias` and `hidden-model` directly

#### Scenario: Router
- **WHEN** `app-front` targets `linked-app`, a caller calls `app-front`, `linked-app` has a delegated link to
  `routers/platform/r-linked` and sends a chat completion to `r-linked` with the key it received, and `r-linked`
  grants and chooses `hidden-model`
- **THEN** that call answers `200` with `"model": "r-linked"`: the alias in front of the application is not in front
  of the router

#### Scenario: Router that does not grant its candidate
- **WHEN** `linked-app` has a delegated link to `routers/platform/r-bare`, which has `userRoles: []`, is in decision
  mode and has no delegated links, calls it with the key it received, and `r-bare` answers
  `{"candidates": ["hidden-model"]}`
- **THEN** the candidate is skipped with reason `forbidden`, although `linked-app` has a delegated link to
  `hidden-model` too

#### Scenario: Toolset alias
- **WHEN** `linked-app` has a delegated link to `aliases/platform/tools-alias`, an alias of type `toolset` with
  `userRoles: []`, and sends `GET /v1/deployments/tools-alias` and `GET /v1/deployments/tools-alias/limits` with the
  key it received
- **THEN** both answer `403`: a link covers these requests, and this link grants nothing

### Requirement: Call through a delegated link
When an application or a proxy-mode router uses the per-request key it received for a deployment it has a delegated
link to, Core SHALL serve it as a granted candidate of router-deployment. This SHALL hold for a call (not an MCP
request), a feature request, a request for a stored response it created, and a request for a view that "Views of
a linked deployment" names, and for that deployment only. A key of another deployment, of a route or of a router
in decision mode SHALL get nothing.

#### Scenario: Application calls a hidden model
- **WHEN** the config application `linked-app` admits `default-user` and has a delegated link to
  `models/platform/hidden-model`, `hidden-model` has `userRoles: []`, a caller with `default-user` calls `linked-app`,
  and `linked-app` sends `POST /openai/deployments/hidden-model/chat/completions` with the key it received
- **THEN** that call answers `200` with the model's answer, and the same caller gets `403` from `hidden-model`
  directly

#### Scenario: Model named in the body
- **WHEN** `linked-app` sends `POST /anthropic/v1/messages` with `"model": "hidden-model"` and the key it received
- **THEN** that call answers `200`

#### Scenario: Feature request for a linked deployment
- **WHEN** `hidden-model` declares `features.tokenizeEndpoint`, and `linked-app` sends
  `POST /v1/deployments/hidden-model/tokenize` with the key it received
- **THEN** the tokenize endpoint of `hidden-model` receives the request and the answer is `200`, where the same
  caller gets `403` directly

#### Scenario: Hidden alias
- **WHEN** `linked-app` has a delegated link to `aliases/platform/hidden-alias`, which has `userRoles: []` and targets
  `hidden-model`, and calls `hidden-alias` with the key it received
- **THEN** `hidden-model` serves the call, and the key it receives has `executionPath`
  `["linked-app", "hidden-alias", "hidden-model"]`

#### Scenario: Deployment closed to per-request keys
- **WHEN** `linked-app` has a delegated link to `closed-model`, which declares
  `features.accessibleByPerRequestKey: false`, and calls it with the key it received
- **THEN** that call answers `200`

#### Scenario: Deployment without a link
- **WHEN** `linked-app` calls `private-model`, which it has no link to and the caller's roles do not admit
- **THEN** that call answers `403`

#### Scenario: Candidate of a router the application calls
- **WHEN** `linked-app` calls the router `r-open`, which the caller may call, is in decision mode and has no
  delegated links, with the key it received, and `r-open` answers `{"candidates": ["hidden-model"]}`
- **THEN** the candidate is skipped with reason `forbidden`: the application's link does not grant what the router
  chooses

#### Scenario: Key of another application
- **WHEN** the same caller calls `plain-app`, which has no delegated links, and `plain-app` calls `hidden-model` with
  the key it received
- **THEN** that call answers `403`

#### Scenario: Key handed down
- **WHEN** `linked-app` calls `plain-app` with the key it received, and `plain-app` calls `hidden-model` with its own
  key
- **THEN** the call of `hidden-model` answers `403`

#### Scenario: Holder behind its own interceptor
- **WHEN** `guarded-app` has `interceptors: ["i1"]` and a delegated link to `hidden-model`, a caller calls it, and
  first `i1` and then `guarded-app` call `hidden-model`, each with the key it received
- **THEN** the call of `i1` answers `403` and the call of `guarded-app` answers `200`

#### Scenario: Route with the name of a holder
- **WHEN** the config has a route and an application that are both named `shared-name`, the application has a
  delegated link to `hidden-model`, and the route's upstream calls `hidden-model` with the key it received
- **THEN** that call answers `403`, and so does a call of `hidden-model` that the application makes with the key
  it received: Core cannot tell the two keys apart, so the application's links are off while the route has its
  name

#### Scenario: Interceptor in front of the linked deployment
- **WHEN** `linked-app` has a delegated link to `hidden-int`, which has `userRoles: []` and `interceptors: ["i2"]`, and
  calls it with the key it received
- **THEN** the call `i2` makes back to Core is accepted and the call answers `200`

#### Scenario: Link removed
- **WHEN** an admin stores the platform application `linked-plt` again without its delegated link to
  `models/platform/hidden-model`, and `linked-plt` then calls `hidden-model` with a key it received
- **THEN** that call answers `403`

#### Scenario: Stored response read back by the application
- **WHEN** `linked-app` creates a response through `hidden-model` with `"store": true` and then sends
  `GET /openai/v1/responses/{id}` and `DELETE /openai/v1/responses/{id}`, each with the key it received
- **THEN** none is refused: the create and the `GET` answer `200`, and the `DELETE` deletes the response

#### Scenario: Requests a link does not cover
- **WHEN** `linked-app` has a delegated link to the application `hidden-app`, which has `userRoles: []`, and sends
  `POST /v1/deployments/hidden-app/mcp` and a request to a route of `hidden-app`, each with the key it received
- **THEN** both answer `403`, as the caller's own requests do

### Requirement: Views of a linked deployment
Under the condition of "Call through a delegated link", Core SHALL answer a request for a view of the linked
deployment with that view. The views are its description, limits and usage under `/v1/deployments/<name>`, and its
single-item endpoint: `/openai/models/<name>`, `/openai/deployments/<name>`, `/openai/applications/<name>`,
`/v1/routers/<name>` or `/anthropic/v1/models/<name>`. A listing SHALL NOT show a deployment because of a link.

#### Scenario: Request about a linked deployment
- **WHEN** `linked-app` sends `GET /v1/deployments/hidden-model`, `GET /v1/deployments/hidden-model/limits` and
  `GET /v1/deployments/hidden-model/usage` with the key it received
- **THEN** each answers `200`, where the same caller gets `403` for each directly

#### Scenario: Single-item endpoints of a linked model
- **WHEN** `linked-app` sends `GET /openai/models/hidden-model`, `GET /openai/deployments/hidden-model` and
  `GET /anthropic/v1/models/hidden-model` with the key it received
- **THEN** each answers `200` with the entry of `hidden-model`, where the same caller gets `403` for each
  directly, and so does `plain-app` with the key it received

#### Scenario: Single-item endpoints of a linked application, router and alias
- **WHEN** `linked-app` sends `GET /openai/applications/hidden-app`, `GET /v1/routers/r-linked` and
  `GET /openai/models/hidden-alias` with the key it received
- **THEN** each answers `200`, where the same caller gets `403` for each directly

#### Scenario: Listing does not show a linked deployment
- **WHEN** `linked-app` sends `GET /openai/models` and `GET /v1/deployments` with the key it received
- **THEN** neither list has `hidden-model` or `hidden-alias`

### Requirement: Limits of a granted deployment
The roles of a deployment's limits SHALL be found as before, by the alias in front of it or by its own `userRoles`.
When that leaves the caller none and the deployment is granted, by a key or by a delegated link, the limits SHALL be
those of the caller's roles in the `userRoles` of the deployment the client called in the request that started the
chain, an alias without `userRoles` counting as its target, or of all the caller's roles when there are none or
that deployment is not found.

#### Scenario: Holder with userRoles called directly
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `hidden-model` that is used up, the caller calls `linked-app`, which admits `default-user` only, and `linked-app`
  calls `hidden-model` with the key it received
- **THEN** that call answers `200`: the roles are those `linked-app` admits

#### Scenario: Holder without userRoles called directly
- **WHEN** the same caller calls `r-proxy`, a router in proxy mode without `userRoles` that has a delegated link to
  `hidden-model`, and `r-proxy` calls `hidden-model` with the key it received
- **THEN** that call answers `429`: all the caller's roles count

#### Scenario: Holder behind an alias
- **WHEN** `app-both`, which admits `default-user` and `limited-user`, targets `linked-app`, the same caller calls
  `app-both`, and `linked-app` calls `hidden-model` with the key it received
- **THEN** that call answers `429`: the roles are those of `app-both`, the name the client called, not those of
  `linked-app`

#### Scenario: Holder behind an alias without userRoles
- **WHEN** `app-open`, which has no `userRoles`, targets `linked-app`, the same caller calls `app-open`, and
  `linked-app` calls `hidden-model` with the key it received
- **THEN** that call answers `200`: `app-open` counts as its target `linked-app`, which admits `default-user` only

#### Scenario: Linked deployment that admits the caller
- **WHEN** `linked-app` has a delegated link to `limited-model`, which admits `limited-user` only, `limited-user` has
  a `day` token limit for `limited-model` that is used up, the same caller calls `linked-app`, and `linked-app` calls
  `limited-model` with the key it received
- **THEN** that call answers `429`, as a direct call of `limited-model` by that caller does

#### Scenario: Key of a deployment called through a link
- **WHEN** `app-front` targets `linked-app`, a caller calls `app-front`, and `linked-app` calls `hidden-model` with
  the key it received
- **THEN** the per-request key `hidden-model` receives has `READ` on `models/platform/hidden-model`, `rootDeployment`
  `app-front` and no `aliasName`

#### Scenario: Limits view of a linked deployment
- **WHEN** the caller with `default-user` and `limited-user` calls `app-both`, which admits both roles and targets
  `linked-app`, and `linked-app` sends `GET /v1/deployments/hidden-model/limits` with the key it received
- **THEN** the answer carries the `day` token limit of `limited-user`: it shows the limits a call of `hidden-model`
  with that key is checked against

### Requirement: Background response behind a delegated link
Core SHALL follow to its end a background response that a pass of an alias started, also when the alias was
reached through a delegated link or stopped admitting the caller: a request for a stored response made with a
per-request key Core issued to a pass of that alias SHALL reach the alias. That key SHALL open no other deployment
this way, and a key issued to a pass of another deployment SHALL NOT open the alias.

#### Scenario: Background response through a link to a hidden alias
- **WHEN** `linked-app` sends `POST /openai/v1/responses` with `"model": "hidden-alias"` and `"background": true` with
  the key it received, and `hidden-alias` has `userRoles: []` and targets `hidden-model`
- **THEN** the create answers `200`, and when the job ends Core writes the rows of `hidden-alias` and of
  `hidden-model` as it does for a background response through an alias the caller may call

#### Scenario: Background response through a link to an alias over a router
- **WHEN** `linked-app` sends the same request with `"model": "tier-front"`, and `r-linked` grants and chooses
  `hidden-alias`
- **THEN** the create answers `200`, and when the job ends the rows of `tier-front`, `r-linked`, `hidden-alias` and
  `hidden-model` are written in the same way

#### Scenario: Stored response of a hidden alias asked for with another key
- **WHEN** `linked-app` creates a response through `hidden-alias` with `"store": true`, and the same caller then
  sends `GET /openai/v1/responses/{id}` directly, and `plain-app` sends it with the key it received
- **THEN** both answer `403`

#### Scenario: Alias that stops admitting the caller while the job runs
- **WHEN** a caller with `default-user` sends a background response to the stored alias `aliases/public/job-v1`,
  which admits `default-user`, and an admin stores `job-v1` again with `userRoles: ["power-user"]` before the job
  ends
- **THEN** Core's own polls of the job are not refused and its rows are written with the job's result, while the
  caller's own `GET /openai/v1/responses/{id}` answers `403`

### Requirement: Delegated links need no consent
A delegated link SHALL need no admin consent and SHALL NOT be part of one: the list an approval names, the admin
consent status and the user consent document of an application SHALL count only its entries that are not delegated
links. An admin's write that leaves an application with delegated links only SHALL withdraw its approval, as a write
that removes the list does.

#### Scenario: Approval of an application with a request and a link
- **WHEN** `linked-app` declares `files/public/policies/` with `read` and a delegated link to
  `models/platform/hidden-model`, and an admin sends `POST /v1/admin-consent/linked-app` naming the first entry only
- **THEN** Core answers `200`; naming both entries answers `409`

#### Scenario: Application with links only
- **WHEN** an application declares only delegated links, and an admin sends `POST /v1/admin-consent/<id>` for it
- **THEN** Core answers `400`, as for an application that declares nothing, and the links work without an approval

#### Scenario: Requests removed while a link stays
- **WHEN** an admin approves the platform application `linked-plt`, which declares `files/public/policies/` with
  `read` and a delegated link, then writes it with the link only, and then with both entries again
- **THEN** `GET /v1/admin-consent/linked-plt` answers `{"consented": false}` after each of the two writes

#### Scenario: User consent document
- **WHEN** a user reads `GET /v1/consent/<id>` of a platform application that declares `skills/{current-user}/` and
  a delegated link to `models/platform/hidden-model`, and of one that declares only that link and sets no
  `consentRequired`
- **THEN** the document of the first lists `skills/{current-user}/` only, and the answer for the second is accepted,
  as for an application that declares nothing

### Requirement: Folder targets that span org units
A folder target that spans org units SHALL keep only the rights the initiator's unit roles give in every unit it spans,
as a grant on the folder reaches them all; the initiator's admin rights SHALL add `READ`.

#### Scenario: Administrator reads a folder spanning units
- **WHEN** org units are on, an admin without a unit role calls an approved application declaring `files/public/`
  (`read`)
- **THEN** the folder is granted and the application reads `files/public/Acme/Risk/r.txt` with its key

#### Scenario: Write on a folder spanning a unit the user only reads
- **WHEN** org units are on, the unit `Acme` gives `editor` and its child `Acme/Risk` gives `viewer` to the user, and an
  approved application declares `files/public/Acme/` with `write` and `required`
- **THEN** the entry is not granted and the call is answered `403`

### Requirement: The star entry
An entry whose `target.url` is `*` (the star) SHALL stand for every resource the initiator can reach, limited to its
`access`. `*` is a token for all resources, not a path or a pattern: it stands alone, and `*` inside a path stays
refused. A list SHALL hold at most one star, and a star SHALL NOT be a delegated link; a write breaking either rule SHALL
be answered `400` `Invalid resource dependencies: ` with the violation.

#### Scenario: Star stored and returned
- **WHEN** a user sends `PUT /v1/applications/<own bucket>/star-app` with the entry `{"kind": "dial.resourceLink",
  "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}`
- **THEN** Core answers `200` and `GET` of the application returns the entry

#### Scenario: Second star refused
- **WHEN** a user writes an application whose list holds two entries targeting `*`
- **THEN** Core answers `400` and nothing is stored

#### Scenario: Star as a delegated link refused
- **WHEN** an admin sends `PUT /v1/applications/platform/<name>` with an entry targeting `*` and `"delegate": true`
- **THEN** Core answers `400`

### Requirement: What the star grants
For a per-request key that carries a covered star, Core SHALL allow an access when the initiator's rights ("The
initiator's rights under the star") allow it at that moment and the key's star rights include it, limited to what the
covering record, read once per request made with the key, still covers; a user's record SHALL count only while it holds
the application's creation time. On `applications` and `toolsets` the star SHALL give at most `READ`, never `SHARE`.

#### Scenario: Re-created application during a run
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, an application holds a key of a call to x,
  and x is deleted, or deleted and created again
- **THEN** that key's next request gets `403` reading `files/<user bucket>/a.txt`

#### Scenario: Read-only star
- **WHEN** the user consented to the star of `applications/<own bucket>/star-app` with `read` only, and calls it
- **THEN** the application reads `files/<user bucket>/a.txt` with its key and gets `403` writing it

#### Scenario: No SHARE
- **WHEN** the user consented to the star with `read` and `write`, and the application sends
  `GET /v1/metadata/files/<user bucket>/a.txt?permissions=true` with its key
- **THEN** `permissions` holds `READ` and `WRITE` and not `SHARE`

#### Scenario: Applications and toolsets are read only
- **WHEN** the user consented to the star with `read` and `write`, and the application sends
  `PUT /v1/applications/<user bucket>/other-app` with its key
- **THEN** Core answers `403`, and `GET` of the same application with the key answers `200`

#### Scenario: Revocation reaches the next request
- **WHEN** the application read `files/<user bucket>/a.txt` with its key, and the user then sends
  `DELETE /v1/consent/applications/<own bucket>/star-app`
- **THEN** the next read with the same key is answered `403`

#### Scenario: Narrowed consent reaches the next request
- **WHEN** the application wrote `files/<user bucket>/a.txt` with its key, and the user then sends one decision naming
  the star with `read` only
- **THEN** the next write with the same key is answered `403` and the next read `200`

#### Scenario: Withdrawn approval reaches the next request
- **WHEN** an administrator approved the list of an application declaring the star, the application read
  `files/<user bucket>/a.txt` with its key, and the approval is withdrawn
- **THEN** the next read with the same key is answered `403`

#### Scenario: Star not covered
- **WHEN** an application declares the star, no administrator approved its list and the user did not consent
- **THEN** the application gets `403` on `files/<user bucket>/a.txt` with its key

#### Scenario: Star on an MCP key
- **WHEN** the user consented to the star of an MCP application with `forwardPerRequestKey`, and sends it a JSON
  request
- **THEN** the key sent as `API-KEY` reads `files/<user bucket>/a.txt`

#### Scenario: Pass-on through a per-request grant
- **WHEN** the user consented to the star of A, A grants `files/<user bucket>/docs/` with `WRITE` to the key it sends B
  through the per-request permission API, and the user then revokes A's star
- **THEN** A gets `403` under the folder on its next request, and B's key keeps writing under it until B's call ends

### Requirement: The star of each called application
Only a called application whose own cover holds SHALL get the star: the key it sends on SHALL give the next
application the star only when that application is covered too, and an interceptor's key SHALL give none.

#### Scenario: Star of a called application
- **WHEN** the user consented to the stars of applications A and B, calls A, and A calls B with its key
- **THEN** B reads `files/<user bucket>/a.txt` with the key it received

#### Scenario: Star of the calling application only
- **WHEN** the user consented to the star of A only, calls A, and A calls B with its key
- **THEN** A reads `files/<user bucket>/a.txt` with its key, and B gets `403` on it with the key it received

#### Scenario: Interceptor in front of a star application
- **WHEN** the user consented to the star of an application protected by an interceptor, and calls it
- **THEN** the application reads `files/<user bucket>/a.txt` with its key, and the interceptor gets `403` on it with
  its own

### Requirement: The initiator's rights under the star
Under the star, the initiator's rights SHALL be those "The initiator's reach" defines, evaluated at the moment of access
from the claims in the key. Shares and public resources reach every key of the user's calls as before; the star SHALL
NOT widen a share beyond its rights.

#### Scenario: Own space, every type
- **WHEN** the user consented to the star with `read` and `write`, and calls the application
- **THEN** the application writes `files/<user bucket>/a.txt` and the project `projects/<user bucket>/p`, and reads the
  user's prompts, with the key it received; the key of the same application called by a user who did not consent gets
  `403` on that user's `files/<bucket>/a.txt`

#### Scenario: File inside the user's project
- **WHEN** the user consented to the star with `read` and `write`, and calls the application
- **THEN** the application writes `projects/<user bucket>/p/files/refs/a.txt` through `/v1` with its key

#### Scenario: Share not widened
- **WHEN** `proxyKey2` shared `files/<b2>/doc.txt` with the user for `READ`, and the user consented to the star with
  `read` and `write`
- **THEN** the application reads the file and gets `403` writing it

#### Scenario: Org unit by role
- **WHEN** org units are on, the unit `Acme` gives `editor` to the user, and the user consented to the star with
  `read` and `write`
- **THEN** the application writes `files/public/Acme/b.txt` with its key; without the consent it gets `403`

#### Scenario: Administrator's rights are read only
- **WHEN** the folder rules let only role `team-x` read `prompts/public/star-admin/`, and an admin without that role
  consented to the star of an application with `read` and `write`, and calls it
- **THEN** the application reads `prompts/public/star-admin/p` with its key and gets `403` writing it; a non-admin's
  star key gets `403` reading it, and with `access.admin.rules` set to `[]` the admin's key gets `403` reading it too;
  `GET /v1/metadata/prompts/public/` with the admin's key lists no `star-admin/`, as the folder rules show it

### Requirement: Administrative actions stay with the user
A per-request key SHALL NOT approve or withdraw admin consent, approve or reject a publication, use the Configuration
or Admin API, manage external services, write admin-managed fields, write the `platform` bucket, or approve, review or
manage org units, whatever its star and its initiator. A key with a covered star SHALL NOT sign the user in to or out of
a toolset.

#### Scenario: Star key cannot sign out of a toolset
- **WHEN** the user consented to the star of an application, and the application sends `POST /v1/ops/toolset/signout`
  for the user's own toolset with its key
- **THEN** Core answers `403` and the user's credentials stay

#### Scenario: Administrator's star key cannot approve
- **WHEN** an admin consented to the star of an application, and the application sends
  `POST /v1/admin-consent/applications/public/other-app` and approves a pending publication with its key
- **THEN** both are answered `403`

### Requirement: The user's consent
`POST /v1/consent/{id}` with `{"resourceConsent": {"entries": [{"url", "access"}]}}` SHALL record the user's consent
for the application `{id}` names, or the application an alias `{id}` targets, under that application's name. `*` SHALL
be accepted whether or not the list declares it, within the declared rights when it does; any other URL SHALL match a
declared `target.url`, with `access`, in any case, within the declared rights. The record SHALL be out of the Resource API's reach.

#### Scenario: Consent to the star
- **WHEN** a user sends `POST /v1/consent/applications/<own bucket>/star-app` with `{"resourceConsent": {"entries":
  [{"url": "*", "access": ["read", "write"]}]}}`
- **THEN** Core answers `200` and the star is consented to with `READ` and `WRITE`

#### Scenario: Star of an application that does not declare it
- **WHEN** a user sends the same decision for an application without `resource_dependencies`, and then calls it
- **THEN** Core answers `200`, and the application reads `projects/<user bucket>/p` with its key

#### Scenario: Entry that is not declared
- **WHEN** the decision names `files/{current-user}/other/`, which the application does not declare
- **THEN** Core answers `400` with body `Resource consent names an entry the application does not declare:
  files/{current-user}/other/` and stores nothing

#### Scenario: Rights wider than declared
- **WHEN** the application declares the star with `["read"]` and the decision names it with `read` and `write`
- **THEN** Core answers `400` with body `Resource consent asks for more than the application declares: *`

#### Scenario: Decision for an id that is not an application
- **WHEN** a user sends a resource decision for a model, a router or a toolset
- **THEN** Core answers `404` and stores nothing

#### Scenario: Decision through an alias
- **WHEN** a user sends a decision through `aliases/public/a1`, whose target is application T, and later calls T
  through `aliases/public/a2`, which admits the user too
- **THEN** the record is stored under T's name and T's key carries the star

#### Scenario: Record out of the Resource API's reach
- **WHEN** a user sends `GET /v1/user_resource_consent/<user bucket>/<id>` after a decision
- **THEN** Core answers `404`

### Requirement: What a decision changes
For each URL it names, a decision SHALL set the consented rights to the ones it names and keep the other URLs of the
record; a record holding another creation time of the application SHALL be replaced. `entries` and each `access` SHALL
NOT be empty.

#### Scenario: Empty decision
- **WHEN** a decision has empty `entries`, or an entry with empty `access`
- **THEN** Core answers `400` and stores nothing

#### Scenario: A later decision sets the named URLs only
- **WHEN** the user consented to the star with `read` and `write` and to `files/{current-user}/reports/` with `read`,
  and then sends a decision naming only the star with `read`
- **THEN** the record holds the star with `READ` and the folder with `READ`

#### Scenario: Decision on a re-created application
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, which is deleted and created again, and the
  user then consents to `files/{current-user}/reports/` of the new application
- **THEN** the record holds only `files/{current-user}/reports/` and the new application's key carries no star

### Requirement: Deployment consent and resource consent in one request
A body with `consent` and `resourceConsent` SHALL be validated in full before anything is written; a validation error
SHALL answer `400` and write nothing; unknown fields, such as an echoed `resourceConsentStatus`, are ignored. Core then writes the deployment consent and the resource consent; when the second
write fails, the first stays and Core answers `500`, and the request may be repeated. A body with neither SHALL answer
`400` with body `User consent is missed`, as today.

#### Scenario: Both together
- **WHEN** a user sends a valid `consent` document and a valid `resourceConsent` in one body
- **THEN** Core answers `200`; the deployment consent is accepted and the entries are consented to

#### Scenario: One of the two invalid
- **WHEN** a user sends a valid `consent` document and a `resourceConsent` naming an undeclared entry
- **THEN** Core answers `400`, and neither the deployment consent nor the resource consent is stored

#### Scenario: Answer posted back
- **WHEN** a user sends the answer of `GET /v1/consent/<id>`, without `accepted`, back as the body
- **THEN** Core answers `200`, the deployment consent is accepted, and no resource consent is recorded

#### Scenario: Neither
- **WHEN** a user sends `POST /v1/consent/<id>` with `{}`
- **THEN** Core answers `400` with body `User consent is missed`

### Requirement: Who may give a resource consent
A resource decision SHALL be served only to a user's JWT with a user id that may call through `{id}` (the
application, or the alias `{id}` names) with the user's own rights. Otherwise Core SHALL answer `403` and store
nothing, also when the body carries `consent`: a per-request key with body
`User consent is not allowed for per-request keys`, a project API key or a token without a user id with
`Only a user can consent to resources`, a user who may not call with `Forbidden deployment: <id>`.

#### Scenario: Project API key
- **WHEN** `proxyKey1` sends a valid resource decision, alone or with a valid `consent` document
- **THEN** Core answers `403` with body `Only a user can consent to resources`, and no deployment consent is stored

#### Scenario: Token without a user id
- **WHEN** a token with claims but no user id or project calls a config application without a list, reads
  `GET /v1/consent/<id>` and sends a resource decision
- **THEN** the call and the read are answered `200`, and the decision `403` with body `Only a user can consent to
  resources`

#### Scenario: Application the user may not call
- **WHEN** a user sends a resource decision for a config application whose `userRoles` do not admit the user
- **THEN** Core answers `403` and nothing is stored

#### Scenario: Global reader on another user's application
- **WHEN** a user with role `global-reader` sends a resource decision for another user's application, which the user
  calls only through the global reader's rights
- **THEN** Core answers `403` and nothing is stored

#### Scenario: Alias that admits the user
- **WHEN** a config application T's `userRoles` do not admit the user, and alias `aliases/public/a1`, whose `userRoles`
  admit the user, targets T
- **THEN** a decision through `aliases/public/a1` is answered `200`, and one for T's own id `403`

### Requirement: Id too long for a resource consent record
Core SHALL answer a resource decision with `400` before writing anything when the record path for the caller and the
application would exceed the storage path limit.

#### Scenario: Long application path
- **WHEN** a user sends a resource decision for an application whose resolved name makes the record path exceed the
  limit
- **THEN** Core answers `400` and stores nothing

### Requirement: Cover of an entry
An administrator's approval of the application's exact list SHALL cover every declared entry with its declared rights.
For what the approval does not cover, the user's consent SHALL cover an entry with the rights both declared and
consented, and the star with the rights consented, within the declared ones when the list declares it.

#### Scenario: Administrator approval covers
- **WHEN** an administrator approved the list of an application declaring the star, and a user who never consented
  calls it
- **THEN** the application reads `files/<user bucket>/a.txt` with its key

#### Scenario: Approved entry and the user's star
- **WHEN** an administrator approved a list that declares only `files/{current-user}/team/` (`write`), and the user
  consented to the star of that application with `read`
- **THEN** the application writes `files/<user bucket>/team/x.txt`, reads `files/<user bucket>/a.txt` and gets `403`
  writing it, with its key, and the approval still holds

#### Scenario: Widened entry keeps the consented part
- **WHEN** the user consented to the star with `read`, and the author then changes it to `["read", "write"]`
- **THEN** the application reads `files/<user bucket>/a.txt` and gets `403` writing it

#### Scenario: Star removed from the list
- **WHEN** the list declares the star with `["read", "write"]`, the user consented to it with both, the author narrows
  it to `["read"]` and later removes it from the list
- **THEN** after the narrowing the application gets `403` writing `files/<user bucket>/a.txt`, and after the removal
  the write succeeds again with the rights consented

#### Scenario: Edits keep the consent
- **WHEN** the user consented to the star of an application shared with them, and a write-share recipient then changes
  its `endpoint`
- **THEN** the consent still covers, and the key sent to the new endpoint carries the star

#### Scenario: Removed entry comes back
- **WHEN** the user consented to `files/{current-user}/reports/`, the author removes the entry and later adds it back
- **THEN** the entry is covered again without a new decision

### Requirement: The star of an application without a list
For an application without a list, Core SHALL NOT read the user's record when it issues the key. The key's star SHALL be
decided on each request made with it, from the record, the application's creation time and current list, and the
user's right to call it along the path of the call, and only for a resource the star could add to; such a key carries
the star while this covers it. A consent given after the key was issued SHALL reach it.

#### Scenario: No record read for a call that needs no star
- **WHEN** a user calls an application without a list, which reads only its own files and attachments from other
  buckets
- **THEN** Core reads no consent record of the user for the call

#### Scenario: Consent after the start
- **WHEN** an application without a list holds a key of a user's call, and the user then consents to its star
- **THEN** the key's next request reads `files/<user bucket>/a.txt`

#### Scenario: List added after the start
- **WHEN** the user consented to the star of an application without a list with `read` and `write`, it holds a key of a
  call, and its author then declares the star with `["read"]`
- **THEN** the key's next write of `files/<user bucket>/a.txt` gets `403` and its next read `200`

#### Scenario: Toolset with an uncovered star
- **WHEN** the user did not consent to the star of an application without a list, and it sends
  `POST /v1/ops/toolset/signout` for the user's own toolset with its key
- **THEN** Core handles it as for a key without a star

### Requirement: When the cover is decided
Core SHALL decide the cover at key issue, except for a star decided on use (its own requirements). A lost call right
and an administrator's edit of the approved list SHALL reach an issued key only from the next call, and an explicit
entry SHALL stay granted on it after a revocation or a re-creation; the star follows its record and the application's
creation time on every request ("What the star grants"). An overwrite keeps the creation time and SHALL count as an
edit.

#### Scenario: Explicit entry after a revocation
- **WHEN** the user consented to `files/{current-user}/reports/`, an application holds a key granted under it, and the
  user revokes the entry
- **THEN** that key still reads under the folder, and the key of the next call does not

#### Scenario: Administrator edits the approved list
- **WHEN** an administrator approved the list of an application declaring the star, a key of it carries the star with
  `"coveredBy": "admin"`, and an administrator then changes the list
- **THEN** that key still reads `files/<user bucket>/a.txt`, and the key of the next call carries no star until the new
  list is approved

#### Scenario: Move and copy
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, and the application is moved to `y` or
  copied to `z`
- **THEN** the consent covers neither `y` nor `z`

#### Scenario: Overwrite is an edit
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, which is then overwritten by a copy of
  another application
- **THEN** the consent still covers `x`

### Requirement: When a user's consent covers
A user's consent SHALL cover only for a user initiator, only while the user may call the application with their own
rights along the path of the call: the application itself, or the alias the call came through; a grant of a delegated
link SHALL NOT count. For an API-key initiator Core SHALL not read user consents.

#### Scenario: The user may no longer call the application
- **WHEN** the user consented to the star of a config application with a list, it holds a key of a call, and its
  `userRoles` then stop admitting the user
- **THEN** that key's next request gets `403` on `files/<user bucket>/a.txt`, and the key of a later call minted
  through a delegated link carries no star

#### Scenario: The user may no longer call an application without a list
- **WHEN** the user consented to the star of a config application without a list, it holds a key of a call, and its
  `userRoles` then stop admitting the user
- **THEN** that key's next request gets `403` on `files/<user bucket>/a.txt`

#### Scenario: Through an alias that admits the user
- **WHEN** a config application T's `userRoles` do not admit the user, the user consented through
  `aliases/public/a1`, whose `userRoles` admit the user, and T is then called once through `a1` and once by another
  application through a delegated link to T
- **THEN** T's key carries the star on the call through `a1` and no star on the call through the link

#### Scenario: API-key initiator
- **WHEN** `proxyKey1` calls an application declaring the star and no administrator approved its list
- **THEN** the application gets `403` on `files/<b1>/a.txt`; once the list is approved, it reads it

### Requirement: A user's consent binds to the creation time
A user's consent SHALL cover only while the creation time stored with it matches the application's current one. An
application without a creation time (a config application, or a stored one written without it) SHALL be matched by its
name.

#### Scenario: Re-created application
- **WHEN** the user consented to the star of `applications/<own bucket>/star-app`, which is then deleted and created
  again with the same list
- **THEN** the application gets `403` on `files/<user bucket>/a.txt`

### Requirement: List the user's consents
`GET /v1/consent` SHALL return all the caller's resource consents, unpaged, as `{"resourceConsents": [{"application",
"entries": [{"url", "access"}], "stale"}]}`, where `stale` marks a record that covers no call: its application is gone,
or re-created. Only a caller with a user's JWT SHALL be served; any other caller gets `403`.

#### Scenario: List
- **WHEN** a user consented to the stars of two applications and sends `GET /v1/consent`
- **THEN** `resourceConsents` lists both applications, each with the star and `stale: false`

#### Scenario: Stale record listed
- **WHEN** the user consented to the stars of `applications/<own bucket>/x`, which is then deleted, and of
  `applications/<own bucket>/y`, which is deleted and created again
- **THEN** `GET /v1/consent` lists both with `stale: true`

### Requirement: Revoke the user's consent
`DELETE /v1/consent/{id}` SHALL remove the caller's resource consent whose application name, as `GET /v1/consent` lists
it, `{id}` names, URL-encoded as a path segment; with `url=<target>` only that entry. Core SHALL NOT
resolve `{id}` as an alias or check the right to call. It SHALL leave the deployment consent, and answer `200` also when
nothing was stored. Only a caller with a user's JWT SHALL be served; any other caller gets `403`.

#### Scenario: Revoke one entry
- **WHEN** the user consented to the star and to `files/{current-user}/reports/` of an application that declares both,
  and sends `DELETE /v1/consent/<id>?url=*`
- **THEN** `resourceConsentStatus` of `GET /v1/consent/<id>` shows the star not consented and the folder consented

#### Scenario: Revoke for a deleted application
- **WHEN** the user consented to the star of `applications/<own bucket>/x`, which is then deleted, and the user sends
  `DELETE /v1/consent/applications/<own bucket>/x`
- **THEN** Core answers `200` and `GET /v1/consent` no longer lists it

#### Scenario: Encoded name
- **WHEN** the user consented to the star of `applications/<own bucket>/my%20app` and sends
  `DELETE /v1/consent/applications/<own bucket>/my%20app`
- **THEN** `GET /v1/consent` no longer lists it

#### Scenario: Alias name removes nothing
- **WHEN** the user consented through `aliases/public/a1` to application T and sends
  `DELETE /v1/consent/aliases/public/a1`
- **THEN** Core answers `200` and `GET /v1/consent` still lists T

#### Scenario: Deployment consent kept
- **WHEN** the user accepted the deployment consent and the resource consent of an application, and sends
  `DELETE /v1/consent/<id>`
- **THEN** `GET /v1/consent/<id>` still answers the deployment consent accepted

#### Scenario: Per-request key
- **WHEN** an application sends `DELETE /v1/consent/<id>` with its key
- **THEN** Core answers `403`

### Requirement: The resource consent status
`resourceConsentStatus` SHALL hold `adminConsented` (the admin consent of the current list holds) and `entries`, one per
declared entry and for a consented star, with `url`, `access` (declared; for an undeclared star, the consented rights),
`consented` (the caller's), `covered` (what the application gets, while the caller may call it) and `required: true`
for an entry declared `required`.

#### Scenario: Application without a list
- **WHEN** a user consented to the star of an application without `resource_dependencies` and reads
  `GET /v1/consent/<id>`
- **THEN** the document has no `resources` and `resourceConsentStatus.entries` holds only the star, consented and covered

#### Scenario: Required entry in the status
- **WHEN** a user reads `GET /v1/consent/applications/<own bucket>/a`, whose star is `required`
- **THEN** the star entry of `resourceConsentStatus` has `required: true`, and an optional entry has no `required`

### Requirement: Inheritance of the section
A non-admin write that omits `resource_dependencies` SHALL keep the stored list. A user's write that changes the list
SHALL pass the same shape rules as an admin's; the removed setting `applications.allowUserAuthoredDependencies` SHALL be
ignored where it is still configured.

#### Scenario: Editor leaves the list out
- **WHEN** an org-unit editor PUTs an approved application without `resource_dependencies`
- **THEN** Core answers `200`, and the stored list and the approval are kept

#### Scenario: Editor changes the approved list
- **WHEN** an org-unit editor PUTs an approved application with another list
- **THEN** Core answers `200` and the approval is withdrawn

#### Scenario: Removed setting ignored
- **WHEN** `applications.allowUserAuthoredDependencies` is configured `false` and a user sends
  `PUT /v1/applications/<own bucket>/app` with a valid section and no stored list
- **THEN** Core answers `200`

### Requirement: Consent asked before the start
On the user's own call, when the `required` star of the application that serves it, or of an application that
application declares in `dependencies` at any depth, is not covered and a consent would fix it, Core SHALL answer the
coded refusal naming those applications and SHALL NOT call the application. A `required` failure of the serving
application that a consent would not fix SHALL be answered as "Entries that are not granted" says, first.

#### Scenario: Required star of the called application
- **WHEN** a user calls `applications/<own bucket>/a`, whose star is `required`, without approval or consent, through
  chat completions
- **THEN** Core answers `403` with code `resource_consent_required` and `applications` `["applications/<own bucket>/a"]`,
  and the upstream is not called

#### Scenario: Call after the consent
- **WHEN** the same user then posts `POST /v1/consent/applications/<own bucket>/a` with the star and calls it again
- **THEN** the call succeeds and the application's key carries the star

#### Scenario: Required star of a declared dependency
- **WHEN** `applications/<own bucket>/a` declares `applications/public/b` in `dependencies`, b's star is `required`
  without approval or consent, and the user may call b
- **THEN** the user's call to a is answered `403` with code `resource_consent_required` naming only b, and a is not
  called

#### Scenario: Dependency after the consent
- **WHEN** the user then consents to b's star and calls a again
- **THEN** a is called, and its call to b succeeds with the star in b's key

#### Scenario: Root and dependency together
- **WHEN** both a's and b's stars are `required` and neither is covered
- **THEN** one refusal names a and b

#### Scenario: Another required entry fails
- **WHEN** a's star and a's entry targeting `files/{current-user}/reports/` are both `required` and neither is covered
- **THEN** Core answers `403` with body `Required resource dependencies are not accessible: files/{current-user}/reports/, *`

#### Scenario: Serving application fails otherwise
- **WHEN** a's entry targeting `files/{current-user}/reports/` is `required` and uncovered, and b's `required` star is
  not covered
- **THEN** Core answers `403` with body `Required resource dependencies are not accessible: files/{current-user}/reports/`

#### Scenario: Optional or approved star of a dependency
- **WHEN** b's star is optional, or `required` and covered by an administrator's approval
- **THEN** the user's call to a goes on and b is not named

#### Scenario: Component the chain does not declare
- **WHEN** a calls `applications/public/c`, which a does not declare, and c's star is `required` without cover
- **THEN** the user's call to a goes on, and a's call to c is answered `403` `Required resource dependencies are not
  accessible: *`

### Requirement: The user's own call
A call the user starts with their own token SHALL count as the user's own call of the application that serves it: the
application they call, the target of the alias they call, the application behind the interceptors of that call, or
the candidate a router in decision mode chooses for it. A call with an API key, and a call an application makes with
its key, SHALL NOT.

#### Scenario: Through an alias
- **WHEN** the user calls `aliases/public/x`, whose target `applications/public/p` has an uncovered `required` star
- **THEN** Core answers `403` with code `resource_consent_required` and `applications` `["aliases/public/x"]`

#### Scenario: Behind an interceptor
- **WHEN** a has an interceptor that passes answers on, and an uncovered `required` star, and the user calls a
- **THEN** the refusal reaches the user with code `resource_consent_required` naming a

#### Scenario: Router candidate
- **WHEN** the user calls a router in decision mode that chooses a, whose `required` star is not covered
- **THEN** Core answers `403` with code `resource_consent_required` naming a, without trying the next candidate; after
  the user consents to a's star, the same call through the router succeeds

#### Scenario: Router candidate behind global interceptors
- **WHEN** global interceptors run in front of a router in decision mode, called directly or through an alias, and the
  router chooses a, whose `required` star is not covered, whether or not a has interceptors of its own
- **THEN** Core answers `403` with code `resource_consent_required` naming a

#### Scenario: API key
- **WHEN** a project API key calls a public application whose star is `required`, without approval
- **THEN** Core answers `403` with body `Required resource dependencies are not accessible: *`

### Requirement: When a consent would fix the call
A consent SHALL be taken to fix an application's refusal when the initiator is a user's JWT with a user id, the user
may call the application with their own rights, none of its other `required` entries is uncovered, it declares one
star, and its call carries a per-request key. A dependency the walk cannot find, or one the user cannot see, SHALL be
skipped.

#### Scenario: Dependency the user may not call
- **WHEN** a config application declares b in `dependencies` and reaches b only through its delegated link, and b's
  star is `required` without approval
- **THEN** the user's call to the config application goes on, and its call to b is answered `403` `Required resource
  dependencies are not accessible: *`

#### Scenario: Dependency with another required entry
- **WHEN** b's star and b's entry targeting `files/{current-user}/reports/` are both `required` and uncovered
- **THEN** b is not named, and a's call to b is answered `403` in plain text

#### Scenario: Router candidate behind the router's link
- **WHEN** the router reaches its chosen candidate only through its delegated link, and the candidate's star is
  `required` without approval
- **THEN** Core answers `403` `Required resource dependencies are not accessible: *`

#### Scenario: MCP application without key forwarding
- **WHEN** the user calls an MCP application with `forwardPerRequestKey: false` whose star is `required`
- **THEN** Core answers `403` saying that dependency grants cannot be delivered to this application

#### Scenario: Token without a user id
- **WHEN** a token with claims but no user id calls a public application whose star is `required`, without approval
- **THEN** Core answers `403` `Required resource dependencies are not accessible: *`

#### Scenario: Missing dependency
- **WHEN** a declares an application that was deleted, and a's own list needs nothing
- **THEN** the user's call to a goes on

### Requirement: The coded refusal
The refusal SHALL be `403` with `Content-Type: application/json`, message `The user's resource consent is required:
<ids>`, code `resource_consent_required` and `applications`: the ids the call reached each application by (the alias
called, the id declared in `dependencies`). On the OpenAI routes and MCP: `{"error": {"message", "type":
"permission_error", "code", "applications"}}`; on Messages: `{"type": "error", "error": {"type": "permission_error",
"message", "code", "applications"}}`.

#### Scenario: Messages
- **WHEN** the user calls a, whose `required` star is not covered, through `/anthropic/v1/messages`
- **THEN** Core answers `403` with the Messages error shape, error type `permission_error` and code
  `resource_consent_required`

#### Scenario: Responses
- **WHEN** the same call goes through `/openai/v1/responses`
- **THEN** Core answers `403` with the chat-completions error shape and code `resource_consent_required`

#### Scenario: MCP
- **WHEN** the user calls an MCP application with `forwardPerRequestKey: true` whose `required` star is not covered
- **THEN** Core answers `403` with the chat-completions error shape, code `resource_consent_required` and
  `Content-Type: application/json`

#### Scenario: Deployment route
- **WHEN** the same call goes through `/openai/deployments/applications/<own bucket>/a/chat/completions`
- **THEN** Core answers `403` with the chat-completions error shape, code `resource_consent_required` and
  `Content-Type: application/json`

### Requirement: The chain's resource consent status
`GET /v1/consent/{id}` SHALL carry `dependencyResourceConsentStatus`: for each application of the chain other than the
one `{id}` names and its alias target, that the caller may call with their own rights, keyed by the id the chain
declares it under (the one to post to), the caller's status as "The resource consent status" says, with the
application's name in `application`.

#### Scenario: Chain with an application and a model
- **WHEN** a declares b, whose star is `required`, and the model `chat-gpt-35-turbo` in `dependencies`, and a user who consented to
  nothing reads `GET /v1/consent/applications/<own bucket>/a`
- **THEN** `dependencyResourceConsentStatus` holds only `applications/public/b`, whose star entry has `required: true`
  and empty `consented` and `covered`

#### Scenario: Dependency through an alias
- **WHEN** a declares `aliases/public/bx`, which admits the user and targets b
- **THEN** the status is keyed `aliases/public/bx`, with `application` naming b

#### Scenario: Dependency the caller may not call
- **WHEN** a declares an application the caller may not call with their own rights
- **THEN** `dependencyResourceConsentStatus` has no key for it

### Requirement: Consent asked during the call
When a per-request key is refused a read, write or listing of one resource through the Resource API, and a consent of
the user would allow it ("When a refusal asks"), Core SHALL answer the OpenAI shape of "The coded refusal" with
`applications`: the key's application, or the alias the call reached it by. Copy, move, attachments, publications,
sharing and toolsets SHALL keep the plain `403`.

#### Scenario: Read of the user's file without the star
- **WHEN** the user calls an application with a list that declares the star, has not consented to it, and the
  application reads `files/<user bucket>/a.txt` with its key, the user's request having carried a client channel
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

### Requirement: When a refusal asks
A refusal SHALL ask only when all hold: the initiator is a user's JWT with a user id; the key carries a client channel;
the key's star is decided on use ("A star no administrator covers is decided on use"); the star could give the right (the declared
`access`, at most `READ` on applications and toolsets); the user holds it on the resource; the user may call the
application along the path of the call; no No of the user to it is in force. Otherwise the plain `403`.

#### Scenario: The user cannot read the resource either
- **WHEN** the application reads another user's file that is not shared with the user
- **THEN** Core answers the plain `403`

#### Scenario: Call without a client channel
- **WHEN** the user's request carried no `X-DIAL-CLIENT-CHANNEL-ID`, and the application reads the user's file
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

### Requirement: The root call's client channel
A per-request key SHALL carry the `X-DIAL-CLIENT-CHANNEL-ID` of the user's request that started the call, and the keys
of the applications it calls SHALL carry the same channel; a called application's own header SHALL NOT set or replace
it. A key without one SHALL carry none.

#### Scenario: Nested application
- **WHEN** the user's request with channel `c1` calls application A, which calls application B with header
  `X-DIAL-CLIENT-CHANNEL-ID: c2`
- **THEN** B's key carries `c1`

#### Scenario: No channel at the root
- **WHEN** the user's request carries no channel and A calls B with header `X-DIAL-CLIENT-CHANNEL-ID: c2`
- **THEN** B's key carries no channel

### Requirement: Asking through the client channel
`interact` `resource/consent` with a per-request key SHALL go to the key's channel whatever the header, under an id
Core sets under the key's application and with params `{"application", "path"}` (the id to consent to, the call path),
dropping the request's id and params; only from a key a consent could still widen ("When a refusal asks", without the
resource). A question asked while one of the application waits SHALL share its id; a later one SHALL get a new id.

#### Scenario: The question reaches the root chat
- **WHEN** application B, called by A in the user's request with channel `c1`, sends `interact` `resource/consent`
  with id `q-7`, params `{"text": "x"}` and no header
- **THEN** the subscriber of `c1` gets `{"method": "resource/consent", "id": "<B>/<question id>", "params":
  {"application": "<B's id>", "path": ["<A>", "<B>"]}}`, and B gets the answer under id `q-7`

#### Scenario: Two questions of one application
- **WHEN** the application sends `resource/consent` twice with ids `q-1` and `q-2` before the user answers
- **THEN** every question the subscriber gets has the same id, and one report answers both requests

#### Scenario: A question after an answer
- **WHEN** the user answered the application's question, and the application sends `resource/consent` again
- **THEN** the subscriber gets a question with a new id

#### Scenario: Who may ask
- **WHEN** `resource/consent` is sent with a user's token, with a key whose initiator is an API key, with a key without
  a channel, with the key of an interceptor or a route, or with a key whose star the user's consent covers with every
  right it could have
- **THEN** the answer is a JSON-RPC error and nothing reaches a subscriber

#### Scenario: Without an id
- **WHEN** `resource/consent` is sent as a notification, with no id
- **THEN** the answer is a JSON-RPC error and nothing reaches a subscriber

#### Scenario: In a batch
- **WHEN** `resource/consent` is sent in a batch with other requests
- **THEN** the answer is a JSON-RPC error and nothing of the batch reaches a subscriber

### Requirement: Saying No
`POST /v1/consent/{id}` with `{"resourceDecline": true}` SHALL record the user's No to the application, for the users
and the checks of "Who may give a resource consent", and change no consent. For the period
`applications.resourceConsentDeclinePeriod` (default 10 minutes) a refusal SHALL NOT ask and `resource/consent` SHALL be
answered `"denied"` without a question. A resource consent naming `*` SHALL end the No.

#### Scenario: Refusal after a No
- **WHEN** the user posts `{"resourceDecline": true}` for the application, and it reads the user's file
- **THEN** Core answers the plain `403`, and `resource/consent` gets `{"result": "denied"}` and reaches no subscriber

#### Scenario: After the period
- **WHEN** the period has passed and the application reads the user's file
- **THEN** Core answers the coded `403`

#### Scenario: Consent after a No
- **WHEN** the user consents to the star within the period, and the application reads the user's file
- **THEN** Core answers `200`

#### Scenario: Decline with a consent
- **WHEN** a body carries `resourceDecline` and `resourceConsent`
- **THEN** Core answers `400` and records nothing

#### Scenario: Per-request key
- **WHEN** a per-request key posts `{"resourceDecline": true}`
- **THEN** Core answers `403` with body `User consent is not allowed for per-request keys`

### Requirement: A star no administrator covers is decided on use
For a user's call of an application with a list whose star, declared or not, no administrator's approval covers when
the key is issued, the key's star SHALL be decided on each request made with it, as for an application without a list,
from the user's record, the creation time, the current list and the user's right to call the application. A consent
given, or a call right lost, during the call SHALL reach the key.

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
- **WHEN** the application declares the star `required` and it is not covered
- **THEN** the call is refused before the start, as today
