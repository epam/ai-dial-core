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
An application MAY carry `resource_dependencies` (`resourceDependencies` in a config file; both spellings are read): a
list of entries `{"kind": "dial.resourceLink", "link_id", "target": {"url"}, "access", "required", "delegate"}`. `access` is a
non-empty list of `read` and `write`, in any case, returned as `READ` and `WRITE`; `required` defaults to `false`. Only
a delegated link gives the application access of its own. An application without the section SHALL behave exactly as before.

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
`target.url` SHALL be `<type>/{current-user}/<path>`, standing for the bucket of whoever calls the application, or
`<type>/<bucket>/<path>`, a fixed bucket. `<type>` is one of `applications`, `conversations`, `files`, `projects`,
`prompts`, `skills`, `toolsets`. A URL ending with `/` is a folder that covers everything under it.

#### Scenario: Accepted targets
- **WHEN** a section declares `files/public/policies/`, `skills/{current-user}/`, `projects/{current-user}/` or
  `prompts/public/my-prompt`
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
A target SHALL NOT be declarable when it has an unknown type, starts with `users/` (the old personal spelling), has the
`{current-user}` placeholder outside the bucket segment, has no folder or resource inside the bucket (a type root, or a
bucket without `/`), has an empty, `.` or `..` element or one containing `*`, or has an element that is not a valid
encoded resource name.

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

### Requirement: Who may declare resource dependencies
While the static setting `applications.allowUserAuthoredDependencies` is `false`, a write of an application by a caller
without explicit admin access that submits a `resource_dependencies` section **different from the stored one** SHALL be
answered `403` after the shape rules are checked (a malformed section is `400`). An empty section equals an absent one.
An admin's write is not gated. With the setting `true` (the default), a user's section SHALL pass the same shape rules
as an admin's.

#### Scenario: User creates an application with an empty section
- **WHEN** a user sends `PUT /v1/applications/<own bucket>/app` with `"resource_dependencies": []`, the setting off
- **THEN** Core answers `200`

#### Scenario: User declares with the setting left at its default
- **WHEN** the setting is not configured and a user sends `PUT /v1/applications/<own bucket>/app` with a valid section
  declaring `skills/{current-user}/`
- **THEN** Core answers `200`

### Requirement: An omitted or unchanged section is inherited
With the setting off, a non-admin write that omits `resource_dependencies` SHALL keep the stored list, and a write that
submits the same list as stored SHALL be accepted.

#### Scenario: Editor leaves the list out
- **WHEN** an org-unit editor PUTs an approved application without `resource_dependencies`, the setting off
- **THEN** Core answers `200`, and the stored list and the approval are kept

#### Scenario: User with the setting off — valid section
- **WHEN** a user sends `PUT /v1/applications/<own bucket>/app` with a valid section and no stored list, the setting off
- **THEN** Core answers `403`

#### Scenario: User with the setting off — malformed section
- **WHEN** a user sends `PUT /v1/applications/<own bucket>/app` with a malformed section
- **THEN** Core answers `400`

#### Scenario: Admin in their own bucket
- **WHEN** an admin writes an application with a valid section to the admin's own bucket, the setting off
- **THEN** Core answers `200`

#### Scenario: User with the setting on
- **WHEN** `applications.allowUserAuthoredDependencies` is `true` and a user writes a valid section to the own bucket
- **THEN** Core answers `200`, and a section declaring `{current-user}/` is answered `400`

#### Scenario: No admin rules
- **WHEN** no admin rules are configured and a user writes a valid section, the setting off
- **THEN** Core answers `403`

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
anything included. `consented` SHALL be exactly the condition the request-time check uses.

#### Scenario: Tri-state
- **WHEN** an admin reads the status before approving, after approving, after the list changed, and after withdrawing
- **THEN** the answers are `{"consented": false}`; `consented: true` with `stale: false`; `consented: false` with
  `stale: true` and the earlier `grantedBy`, `grantedAt` and `grantedResources`; and `{"consented": false}`

#### Scenario: Application without a section
- **WHEN** an admin reads the status of an application that never had `resource_dependencies`
- **THEN** Core answers `200` `{"consented": false}`

### Requirement: Withdraw admin consent
`DELETE /v1/admin-consent/{deployment_id}` SHALL delete the approval and answer `200`, also when there is none. Calls
started afterwards SHALL receive none of the application's entries.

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
On every route of the chat completions, Responses and Messages controllers (`/openai/deployments/{id}/chat/completions`,
`/completions`, `/embeddings`, `/openai/v1/chat/completions`, `/openai/[v1/]responses`, `/anthropic/v1/messages`,
`/anthropic/v1/messages/count_tokens`) and on application MCP calls, Core SHALL add to the key the approved application
receives each entry the initiator can reach with every declared right. Entries for one URL add up.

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
An entry of an unapproved list, or whose target the initiator cannot reach with every declared right, SHALL NOT be
added. When any such entry is `required`, Core SHALL answer the call `403` `Required resource dependencies are not
accessible: <target urls>`; otherwise the call SHALL go on without the entry.

#### Scenario: Required entry without approval
- **WHEN** a user calls an application whose `required` entry has no approval, through chat completions, Messages or
  Responses
- **THEN** Core answers `403` and the upstream is not called

#### Scenario: Optional entry without approval
- **WHEN** a user calls an application whose optional entry has no approval
- **THEN** the call succeeds and the application gets `403` on the target with its key

#### Scenario: List changed after approval
- **WHEN** an approved application with a `required` entry changes its list and a user calls it
- **THEN** Core answers `403` until the new list is approved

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
For a root application that declares resource dependencies, or an alias whose target declares them,
`GET /v1/consent/{id}` SHALL list the declaration in the document's `resources` (`url` as declared, `access`) and SHALL
NOT auto-accept, whatever `features.consentRequired` says.
The request-time user consent check SHALL stay as it is.

#### Scenario: Declaration in the consent document
- **WHEN** a user reads `GET /v1/consent/<id>` of an application that declares `skills/{current-user}/` and sets no
  `consentRequired`
- **THEN** the answer is not accepted and its document lists `skills/{current-user}/`

#### Scenario: Alias of a declaring application
- **WHEN** a user reads `GET /v1/consent/<alias>` of an alias whose target declares `files/{current-user}/reports/`
  and sets no `consentRequired`
- **THEN** the answer is not accepted and its document lists `files/{current-user}/reports/`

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
