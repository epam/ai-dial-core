## ADDED Requirements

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
Only a called application whose own cover holds SHALL get the star: a key it sends on SHALL carry the star of the next
application only when that application is covered too, and an interceptor's key SHALL carry none.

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

### Requirement: When the cover is decided
Core SHALL decide the cover when it issues the key. Losing the right to call the application and an administrator's
edit of the approved list SHALL reach a key already issued only from the next call, and an explicit entry SHALL stay
granted on such a key after a revocation or a re-creation of the application; the star follows its record and the
application's creation time on every request ("What the star grants"). Overwriting an application keeps its creation time and SHALL count as an edit.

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
- **WHEN** the user consented to the star of a config application and its `userRoles` then stop admitting the user
- **THEN** a key already issued keeps the star until its call ends, and the key of a later call minted through a
  delegated link carries no star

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
`consented` (the caller's) and `covered` (what the application gets, while the caller may call it).

#### Scenario: Application without a list
- **WHEN** a user consented to the star of an application without `resource_dependencies` and reads
  `GET /v1/consent/<id>`
- **THEN** the document has no `resources` and `resourceConsentStatus.entries` holds only the star, consented and covered

## MODIFIED Requirements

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

### Requirement: Target of a resource dependency
`target.url` SHALL be `<type>/{current-user}/<path>`, standing for the bucket of whoever calls the application,
`<type>/<bucket>/<path>`, a fixed bucket, or `*`, the star (see "The star entry"). `<type>` is one of `applications`,
`conversations`, `files`, `projects`, `prompts`, `skills`, `toolsets`. A URL ending with `/` is a folder that covers
everything under it.

#### Scenario: Accepted targets
- **WHEN** a section declares `files/public/policies/`, `skills/{current-user}/`, `projects/{current-user}/`,
  `prompts/public/my-prompt` or `*`
- **THEN** the shape check accepts each of them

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

### Requirement: Dependencies resolved into the per-request key
On the chat completions, Responses and Messages routes (`/openai/deployments/{id}/chat/completions`, `/completions`,
`/embeddings`, `/openai/v1/chat/completions`, `/openai/[v1/]responses`, `/anthropic/v1/messages[/count_tokens]`) and
application MCP calls, Core SHALL add to the application's key each covered explicit entry the initiator reaches with
every covered right, and SHALL record a covered star, declared or not, with its rights and the record that covered it.
Entries for one URL add up.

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

### Requirement: Entries that are not granted
An entry that is not covered, or whose target the initiator cannot reach with every covered right, SHALL NOT be added.
When any such entry is `required`, Core SHALL answer the call `403` `Required resource dependencies are not
accessible: <target urls>`; otherwise the call SHALL go on without the entry.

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
- **WHEN** a user calls an application whose star is `required`, without approval or consent
- **THEN** Core answers `403` `Required resource dependencies are not accessible: *` and the upstream is not called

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
