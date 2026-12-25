# resource-access-control Specification

## Purpose
Who may read, write and share user resources (files, conversations, prompts, applications, toolsets, skills,
projects) through the `/v1` and `/v2` resource routes and the `/v1/ops/...` operations, and how Core decides it: bucket
ownership, the admin and global-reader rules, folder rules on the public bucket, sharing and invitations,
publications, per-request permissions, and what access survives a move or copy. Authorization of the config store is
the config-store capability; the per-request key record itself is the app-to-model-accounting capability.

## Requirements

### Requirement: Caller bucket
Core SHALL answer `GET /v1/bucket` with `200` and `{"bucket": <encrypted caller bucket>}` and no `appdata`, where the
caller bucket is `Users/<sub>/` for a JWT and `Keys/<project>/` for a project API key. For a per-request key the body
SHALL be `{"bucket": <encrypted "Keys/<sourceDeployment>/">, "appdata": "<encrypted initiator bucket>/appdata/<sourceDeployment>"}`,
each `/`-separated segment of `<sourceDeployment>` percent-encoded.

#### Scenario: Project key bucket
- **WHEN** a client sends `GET /v1/bucket` with `Api-Key: proxyKey1` (project `EPM-RTC-GPT`)
- **THEN** Core answers `200` with body `{"bucket":"3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST"}`

#### Scenario: Per-request key bucket
- **WHEN** application `EPM-RTC-RAIL` sends `GET /v1/bucket` with the per-request key of a request initiated by
  `proxyKey1`
- **THEN** the body is `{"bucket":"7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt","appdata":"3CcedGxCx23EwiVbVmscVktScRyf46KypuBQ65miviST/appdata/EPM-RTC-RAIL"}`

#### Scenario: Application called by a JWT user
- **WHEN** application `app`, called by user `u1`, sends `GET /v1/bucket` with its key
- **THEN** the answer is `{"bucket": <enc(Keys/app/)>, "appdata": "<enc(Users/u1/)>/appdata/app"}`

### Requirement: Sharing and publications use the initiator bucket
Sharing, invitations and publications SHALL act on the initiator's bucket: the caller bucket for a JWT or a project
key, and for a per-request key the bucket of the request's initiator, not `Keys/<sourceDeployment>/`. "The caller's
bucket" in those requirements means this bucket.

#### Scenario: Application lists the user's invitations
- **WHEN** application `app`, called by user `u1`, sends `GET /v1/invitations` with its per-request key
- **THEN** Core answers `200` with `u1`'s invitations

### Requirement: Encrypted bucket names in resource URLs
Core SHALL address a private resource as `<type>/<bucket>/<path>` where `<bucket>` is the AES-encrypted, Base58-encoded
bucket location, and SHALL treat `public` as the public bucket. A bucket segment of the form `sa-<UUID>` (the UUID in
lowercase) SHALL NOT be decrypted: it names the bucket `ServiceAccounts/<sa-id>/` of that service account. A bucket
segment that does not decrypt SHALL be answered `400` with body `Url has invalid bucket: <url>` before any access
check.

#### Scenario: Undecryptable bucket
- **WHEN** a client sends `PUT /v1/files/testbucket/` with a multipart file
- **THEN** Core answers `400` with body `Url has invalid bucket: files/testbucket/`

#### Scenario: Service account bucket
- **WHEN** an admin sends `PUT /v1/files/sa-3f2c9e1a-0000-4000-8000-000000000001/a.txt` with a file
- **THEN** Core answers `200` and stores it at `ServiceAccounts/sa-3f2c9e1a-0000-4000-8000-000000000001/files/a.txt`

#### Scenario: Segment that only resembles an account id
- **WHEN** a client sends `PUT /v1/files/sa-3F2C9E1A-0000-4000-8000-000000000001/a.txt` (uppercase) or
  `PUT /v1/files/sa-1234/a.txt`
- **THEN** Core answers `404` with body `Route is not found`, as for any bucket segment that is not a bucket name

#### Scenario: Resembling segment in a resource reference
- **WHEN** a request body names the resource `files/sa-1234/a.txt` where a resource URL is expected
- **THEN** Core answers `400` with body `Url has invalid bucket: files/sa-1234/a.txt`

### Requirement: Owner has full access to the own bucket
Core SHALL grant `READ`, `WRITE` and `SHARE` on every resource whose bucket location equals the caller's own bucket
(for a per-request key: `Keys/<sourceDeployment>/`).

#### Scenario: Owner writes and reads
- **WHEN** `proxyKey1` sends `PUT /v1/conversations/<b1>/folder/conversation` and then `GET` on the same URL, `<b1>`
  being its bucket
- **THEN** both are answered `200` and the `GET` returns the stored body

### Requirement: Application data folder
For a per-request key, Core SHALL grant `READ`, `WRITE` and `SHARE` on resources in the initiator's bucket under
`appdata/<sourceDeployment>` and SHALL NOT grant them to the same initiator calling without the key.

#### Scenario: Application writes its data folder
- **WHEN** application `EPM-RTC-RAIL` uploads `PUT /v1/files/<b1>/appdata/EPM-RTC-RAIL/file.txt` with its per-request key
- **THEN** Core answers `200`

#### Scenario: Another caller cannot write the folder
- **WHEN** `proxyKey2` uploads `PUT /v1/files/<b1>/appdata/EPM-RTC-RAIL/file.txt` with its own key
- **THEN** Core answers `403` with body `You don't have an access to: files/<b1>/appdata/EPM-RTC-RAIL/file.txt`

### Requirement: Access check before existence
On the file, resource (`/v1/{files,conversations,prompts,applications,toolsets}/...`, `/v1/metadata/...`), new
`/v1/{skills,projects}/.../files/...` and existing `/v2/{skills,projects}/...` routes Core SHALL require READ for GET
and WRITE for PUT/DELETE. A caller lacking it SHALL receive 403 with body `You don't have an access to: <url>` whether
or not the resource exists; 404 SHALL only reach permitted callers.

#### Scenario: Missing resource in a foreign bucket
- **WHEN** `proxyKey2` sends `GET /v1/conversations/<b1>/folder/missing`
- **THEN** Core answers `403`, not `404`

#### Scenario: Missing resource the caller may read
- **WHEN** an admin sends `GET /v1/files/public/no-such-file.txt`
- **THEN** Core answers `404`

#### Scenario: Complex file denial does not reveal existence
- **WHEN** a caller without root access reads or changes a file in an existing or absent complex resource using the new v1 routes
- **THEN** Core answers 403 naming the logical resource root before revealing existence
- **Test:** `UniversalFileApiTest.testAccessBeforeExistence`

### Requirement: Public bucket readable under folder rules
Core SHALL grant `READ` only on a `public` resource when, for its folder and every ancestor folder that has rules
stored, at least one rule of that folder matches the caller; a folder without stored rules SHALL NOT restrict. Without
admin access, `WRITE` and `SHARE` on `public` SHALL be denied.

#### Scenario: Rules allow the role
- **WHEN** `public/folder/` has rules `[{"function":"EQUAL","source":"roles","targets":["user"]}]` and a JWT with
  role `user` sends `GET /v1/conversations/public/folder/conversation`
- **THEN** Core answers `200`

#### Scenario: Rules deny another caller
- **WHEN** the same rules hold and `proxyKey1` (role `default`) sends the same `GET`
- **THEN** Core answers `403`

#### Scenario: Non-admin write to public
- **WHEN** a JWT with role `user` sends `DELETE /v1/conversations/public/folder/conversation`
- **THEN** Core answers `403`

### Requirement: Rule matching
Core SHALL evaluate a rule `{"function","source","targets"}` against the caller's roles when `source` is `roles`, else
against the JWT claim at the dotted path `source` (string or array of strings). A rule whose source is absent or
unparsable SHALL not match. `EQUAL` (case-insensitive), `CONTAIN` (case-insensitive substring) and `REGEX` (full match)
SHALL match when any value matches any target; `TRUE` and `FALSE` SHALL ignore targets. An empty rule list SHALL match.

#### Scenario: Nested claim
- **WHEN** a rule is `{"source":"job.title","function":"EQUAL","targets":["Software Engineer"]}` and the JWT has
  `{"job":{"title":["Software Engineer"]}}`
- **THEN** the rule matches

#### Scenario: Claim rule with an API key
- **WHEN** a rule is `{"source":"title","function":"TRUE"}` and the caller uses a project API key
- **THEN** the rule does not match, because an API key carries no claims

#### Scenario: Regex is a full match
- **WHEN** a rule is `{"source":"title","function":"REGEX","targets":[".*(Manager|Developer)$"]}` and the claim is
  `"Manager Senior"`
- **THEN** the rule does not match

### Requirement: Public listing hides forbidden folders
On `GET /v1/metadata/<type>/public/<folder>/` Core SHALL omit the items whose folder rules the caller does not
match, unless the caller has admin or global-reader access.

#### Scenario: Forbidden subfolder hidden
- **WHEN** `public/folder/` has rules matching only role `user` and `proxyKey1` lists `GET /v1/metadata/conversations/public/`
- **THEN** the listing has no item for `conversations/public/folder/`

### Requirement: Admin access
Core SHALL treat a caller as admin when it does not use a per-request key and its roles or claims match
`access.admin.rules` (default `[{"function":"CONTAIN","source":"roles","targets":["admin"]}]`; an empty list matches
everyone; the Configuration API fails closed instead, see config-store). An admin SHALL get `READ`, `WRITE` and
`SHARE` on the `public` bucket, on publication review buckets and under `public/deployments/`, and SHALL get no admin
grant on user buckets.

#### Scenario: Admin writes public
- **WHEN** a JWT with role `admin` sends `PUT /v1/applications/public/admin-write-app` with a valid application body
- **THEN** Core answers `200`

#### Scenario: Admin denied on a user bucket
- **WHEN** a JWT with role `admin` sends `GET /v1/applications/<b1>/owner-app` that `proxyKey1` owns and has not shared
- **THEN** Core answers `403`

#### Scenario: Application is never admin
- **WHEN** an application calls with a per-request key whose initiator has role `admin`
- **THEN** approving a publication is answered `403`

### Requirement: Admin access to service account buckets
An admin (as in Admin access) SHALL get `READ` and `WRITE`, not `SHARE`, on every resource in a service account bucket
`ServiceAccounts/<sa-id>/` (service-accounts).

#### Scenario: Admin writes a service account bucket
- **WHEN** a JWT with role `admin` sends `PUT /v1/files/<sa-id>/a.txt` with a file
- **THEN** Core answers `200`, and a user without the role gets `403` for the same request

#### Scenario: Admin permissions in a service account bucket
- **WHEN** a JWT with role `admin` sends `GET /v1/metadata/files/<sa-id>/a.txt?permissions=true` for a stored file
- **THEN** Core answers `200` with `"permissions":["READ","WRITE"]`

### Requirement: Global reader access
Core SHALL grant `READ` on every resource, public or private, to a caller that does not use a per-request key and
matches `access.globalReader.rules` (default `[{"function":"CONTAIN","source":"roles","targets":["global-reader"]}]`).
An empty or absent list SHALL grant nobody. A per-request key SHALL get no global-reader grant, also with a covered
star.

#### Scenario: Global reader reads a user bucket
- **WHEN** a JWT with role `global-reader` sends `GET /v1/conversations/<b1>/folder/conversation`
- **THEN** Core answers `200`, and a `PUT` to the same URL is answered `403`

#### Scenario: Star key of a global reader
- **WHEN** a user with role `global-reader` consented to the star of an application with `read`, and the application
  sends `GET /v1/conversations/<b1>/folder/conversation` with its key
- **THEN** Core answers `403`, and the application reads `files/<user bucket>/a.txt` with the same key

### Requirement: Code application creation roles
Core SHALL answer `403` with body `User doesn't have sufficient permissions to create code app` to a `PUT` of an
application with a `function` when `access.createCodeAppRoles` is set and none of the caller's roles is in it (an
empty list denies everyone). Without the setting, or for a per-request key, Core SHALL allow it.

#### Scenario: Role not listed
- **WHEN** `access.createCodeAppRoles` is `["admin"]` and a caller with role `user` sends
  `PUT /v1/applications/<own bucket>/app` with a `function` block
- **THEN** Core answers `403` with body `User doesn't have sufficient permissions to create code app`

### Requirement: Permissions in metadata
When a metadata request or `POST /v1/ops/publication/resource/list` carries the query `permissions=true`, Core SHALL
set `permissions` on each returned item (and on nested folder items) to the caller's permissions on it.
For new v1 complex file metadata, the file and every folder/item in a listing SHALL carry the caller's permissions
on the owning resource root instead of independent per-file grants.

#### Scenario: Recipient sees READ
- **WHEN** `proxyKey2` accepted a READ share of `conversations/<b1>/folder/conversation` and sends
  `GET /v1/metadata/conversations/<b1>/folder/conversation?permissions=true`
- **THEN** Core answers `200` with `"permissions":["READ"]`

#### Scenario: Complex listing carries root permissions
- **WHEN** a recipient holds READ on a skill/project root and requests file or recursive folder metadata with permissions=true
- **THEN** every returned node carries READ from the root; without permissions=true the optional field remains omitted
- **Test:** `UniversalFileApiTest.testRootPermissionsInMetadata`

### Requirement: Grants carried by a per-request key
Core SHALL grant a per-request-key caller the permissions recorded in its key for the resources the request attached
and for `perRequestSharedResources`, where an entry ending in `/` covers every resource under that folder. When several
entries cover a resource (its exact URL and folders above it), the caller SHALL hold the union of their permissions. How
the key is filled is the app-to-model-accounting capability.

#### Scenario: Folder grant covers a file
- **WHEN** the key's `perRequestSharedResources` holds `files/<b1>/folder2/` with `["WRITE"]` and the application sends
  `DELETE /v1/files/<b1>/folder2/file2.txt`
- **THEN** Core answers `200`

#### Scenario: Covering entries add up
- **WHEN** the key's `perRequestSharedResources` holds `files/<b1>/docs/` with `["READ"]` and `files/<b1>/docs/a.txt`
  with `["WRITE"]`
- **THEN** the caller holds `READ` and `WRITE` on `files/<b1>/docs/a.txt`

### Requirement: Per-request permission API is for per-request keys
Core SHALL answer `POST /v1/ops/resource/per-request-permissions/{grant|revoke|list}` with `403` and body
`Operation is only permitted by per request API key` when the caller does not use a per-request key.

#### Scenario: Project key
- **WHEN** `proxyKey1` sends `POST /v1/ops/resource/per-request-permissions/grant` with a valid body
- **THEN** Core answers `403`

### Requirement: Grant per-request permissions
On `grant` with body `{"receiver": <deployment url>, "resourcePermissions": [{"url", "permissions"}]}` Core SHALL
require the caller to hold every listed permission on every URL (else `403` `Access to resource is forbidden: <url>`),
then add them under `perRequestReceivers[<receiver>]` of its key and answer `200` with no body. Core SHALL answer a URL
in the platform bucket (`<type>/platform/...`) with the same `403`, whatever the caller holds: only Core grants rights
on a config deployment.

#### Scenario: Grant on an unreachable file
- **WHEN** application `app1` grants `READ` on `files/<user bucket>/myfiles/file.txt`, which it cannot read, to
  `applications/public/app2`
- **THEN** Core answers `403`

#### Scenario: Missing receiver
- **WHEN** the body has `resourcePermissions` but no `receiver`
- **THEN** Core answers `400` with body `Receiver is missed`

#### Scenario: Grant on a config deployment
- **WHEN** an application whose key holds `READ` on `models/platform/chat-gpt-35-turbo` grants it to
  `applications/public/app2`
- **THEN** Core answers `403` with body `Access to resource is forbidden: models/platform/chat-gpt-35-turbo`

### Requirement: Revoke and list per-request permissions
On `revoke` Core SHALL remove the listed permissions from `perRequestReceivers[<receiver>]`, dropping URLs left empty,
and answer `200`. On `list` with `{"with":"ME"}` it SHALL answer `{"resources":[{"url","permissions"}]}` from the
key's `perRequestSharedResources`; with any other `with` it SHALL answer `{"receivers":[{"receiver","resourcePermissions"}]}`.

#### Scenario: List granted by me
- **WHEN** `app1` granted resources to `applications/public/app2` and sends `list` with `{"with":"OTHERS"}`
- **THEN** Core answers `200` with one entry in `receivers` whose `receiver` is `applications/public/app2`

#### Scenario: Revoked grant no longer reaches the receiver
- **WHEN** `app1` revokes the grant and calls `app2` again
- **THEN** `app2`'s `list` with `{"with":"ME"}` returns `"resources":[]`

### Requirement: Share API refuses per-request keys
Core SHALL answer every `POST /v1/ops/resource/share/{create|list|discard|revoke|copy}` from a per-request-key caller
with `403` and body `The Share API is not allowed for per-request keys`.

#### Scenario: Application lists shares
- **WHEN** an application sends `POST /v1/ops/resource/share/list` with its per-request key
- **THEN** Core answers `403` with body `The Share API is not allowed for per-request keys`

### Requirement: Create a share invitation
On `POST /v1/ops/resource/share/create` with `{"resources":[{"url","permissions"}],"maxAcceptedUsers"}` Core SHALL
default `permissions` to `["READ"]`, store an invitation in the caller's bucket and answer `200` with
`{"invitationLink":"/v1/invitations/<id>"}`. An empty list, `["SHARE"]` alone, or URLs of more than one bucket SHALL be
answered `400`.

#### Scenario: Share a conversation
- **WHEN** `proxyKey1` sends `share/create` with `{"invitationType":"link","resources":[{"url":"conversations/<b1>/folder/conversation"}]}`
- **THEN** Core answers `200` with an `invitationLink` starting with `/v1/invitations/`

#### Scenario: Empty resources
- **WHEN** the body is `{"resources":[]}`
- **THEN** Core answers `400` with body `No resources provided`

### Requirement: Who may share
Core SHALL accept in `share/create` only resources in the caller's bucket, or resources at or under a URL shared with
the caller with `SHARE`; a re-share SHALL NOT include `WRITE`. Otherwise Core SHALL answer `400` with
`Resource <url> is not allowed to be shared by the user` or `Re-shared resource <url> is not allowed to be shared with the permission WRITE`.

#### Scenario: Foreign resource
- **WHEN** `proxyKey1` shares `conversations/<b2>/folder/conversation` that nobody shared with it
- **THEN** Core answers `400` with body `Resource conversations/<b2>/folder/conversation is not allowed to be shared by the user`

#### Scenario: Re-share with write
- **WHEN** `proxyKey2` holds `["READ","SHARE"]` on a resource of `<b1>` and shares it with `["READ","WRITE"]`
- **THEN** Core answers `400`

### Requirement: Read an invitation
Core SHALL answer `GET /v1/invitations/<id>` from any authenticated caller with `200` and the invitation
(`id`, `resources`, `createdAt`, `expireAt`, `author`, `maxAcceptedUsers`, `acceptedUserLocations`), `GET /v1/invitations`
with `{"invitations":[...]}` of the caller's own invitations, and an unknown or expired id with `404`.

#### Scenario: Recipient reads the invitation
- **WHEN** `proxyKey2` sends `GET /v1/invitations/<id>` for an invitation `proxyKey1` created
- **THEN** Core answers `200` with `"author":"EPM-RTC-GPT"` and the shared URLs

#### Scenario: Unknown id
- **WHEN** a client sends `GET /v1/invitations/asdasd`
- **THEN** Core answers `404`

### Requirement: Delete an invitation
Core SHALL let only the invitation's creator delete it with `DELETE /v1/invitations/<id>` (`200`); another caller
SHALL be answered `403` with body `You are not invitation owner`, and an unknown id `404`. Deleting an invitation SHALL
NOT revoke access already accepted.

#### Scenario: Recipient cannot delete
- **WHEN** `proxyKey2` sends `DELETE /v1/invitations/<id>` for `proxyKey1`'s invitation
- **THEN** Core answers `403` with body `You are not invitation owner`

### Requirement: Accept an invitation
On `GET /v1/invitations/<id>?accept=true` Core SHALL grant the caller the invitation's permissions on each listed
resource and, for a folder, on everything under it, record the caller with the owner, and answer `200`. Accepting an
invitation for resources in the caller's own bucket SHALL be answered `400` `Resource <url> already belong to you`.

#### Scenario: Recipient gains read
- **WHEN** `proxyKey2` accepts `proxyKey1`'s invitation for `conversations/<b1>/folder/conversation`
- **THEN** `proxyKey2`'s `GET /v1/conversations/<b1>/folder/conversation` turns from `403` to `200`, and its `PUT` stays `403`

#### Scenario: Owner accepts own invitation
- **WHEN** `proxyKey1` accepts its own invitation
- **THEN** Core answers `400` with body `Resource conversations/<b1>/folder/conversation already belong to you`

### Requirement: Invitation expiry
Core SHALL set an invitation's `expireAt` to its creation plus the smallest, over the shared types, of the largest
`roles.<role>.share.<TYPE>.invitation_ttl` (hours) over the sharer's roles, falling back to `invitations.ttlInSeconds` (default `259200`) rounded up to whole hours.
After `expireAt`, read and accept SHALL be answered `404` and the invitation removed.

#### Scenario: Expired invitation
- **WHEN** a client accepts an invitation past its `expireAt`
- **THEN** Core answers `404` with body `No invitation found for ID <id>`

### Requirement: Acceptance limits
Core SHALL answer an accept `400` when the invitation already has `maxAcceptedUsers` distinct acceptors (default
unlimited), or when a resource already has its type's `max_accepted_users` users: the largest over the sharer's roles'
`share` limits at share time, else 10 for `APPLICATION`, `TOOL_SET`, `SKILL`, `PROJECT` and credentials and unlimited for the rest.

#### Scenario: Per-resource limit reached
- **WHEN** role `share-limited` has `"share":{"FILE":{"max_accepted_users":1}}`, `proxyKey2` accepted a share of a file,
  and `proxyKey3` accepts a second invitation for the same file
- **THEN** Core answers `400`

### Requirement: List shared resources
On `POST /v1/ops/resource/share/list` with `{"resourceTypes":[...],"with":...}` Core SHALL answer `200` with
`{"resources":[<metadata with permissions>]}`: resources shared with the caller, or, when `with` is `others`, the
caller's resources it shared. With `"includeUserInfo":true` items SHALL carry `sharedBy` (with me) or
`sharedWith` `[{"user","permissions"}]` (by me). Each item SHALL carry `createdAt` and `updatedAt` of the stored
resource, as the resource metadata endpoints report them.

#### Scenario: Shared with me
- **WHEN** `proxyKey2` accepted a READ share of `conversations/<b1>/folder2/conversation2` and lists `{"resourceTypes":["CONVERSATION"],"with":"me"}`
- **THEN** `resources` holds one item with that `url`, `"nodeType":"ITEM"` and `"permissions":["READ"]`

#### Scenario: Items carry timestamps
- **WHEN** `proxyKey1` shared a conversation, and either `proxyKey2` lists `"with":"me"` or `proxyKey1` lists `"with":"others"`
- **THEN** the item has numeric `createdAt` and `updatedAt`, equal to those of `GET` of the conversation's metadata

#### Scenario: Complex items carry timestamps
- **WHEN** `proxyKey1` shared a project (or a skill), and either `proxyKey2` lists `"with":"me"` or `proxyKey1` lists `"with":"others"` for `PROJECT` (or `SKILL`)
- **THEN** the item has numeric `createdAt` and `updatedAt`, equal to those of `GET /v2/metadata/` of the project (or skill)

### Requirement: Revoke shared access
On `POST /v1/ops/resource/share/revoke` with `{"resources":[{"url","permissions"}]}` Core SHALL remove the listed
permissions (all when `permissions` is absent) from every recipient and from pending invitations, and answer `200`.
A URL outside the caller's bucket SHALL be answered `400` `You are only allowed to revoke access from own resources`.

#### Scenario: Recipient loses access
- **WHEN** `proxyKey1` revokes `conversations/<b1>/folder/conversation` that `proxyKey2` accepted
- **THEN** `proxyKey2`'s `GET` of it is answered `403`

#### Scenario: Partial revoke
- **WHEN** the share had `["READ","WRITE"]` and `proxyKey1` revokes `["WRITE"]`
- **THEN** `proxyKey2` can still `GET` it and its `PUT` is answered `403`

### Requirement: Discard shared access
On `POST /v1/ops/resource/share/discard` with `{"resources":[{"url"}]}` Core SHALL remove the listed resources from
the caller's shared-with-me list and remove the caller from the owner's recipients, answering `200`; an empty list SHALL
be answered `400` `No resources provided`.

#### Scenario: Recipient discards
- **WHEN** `proxyKey2` discards `conversations/<b1>/folder/conversation`
- **THEN** its `GET` of the conversation is answered `403` and `proxyKey1`'s `with: others` listing drops it

### Requirement: Copy shared access
On `POST /v1/ops/resource/share/copy` with `{"sourceUrl","destinationUrl"}` Core SHALL give every recipient of the
source the same permissions on the destination and answer `200`. Both URLs SHALL be existing resources in the caller's
bucket and differ, else `400`.

#### Scenario: Recipient reads the copy
- **WHEN** `proxyKey2` holds READ on `conversations/<b1>/folder/conversation` and `proxyKey1` copies shared access to
  `conversations/<b1>/folder/conversation2`
- **THEN** `proxyKey2` can `GET` `conversations/<b1>/folder/conversation2`

### Requirement: Deleting a resource ends its shares
When a private resource is deleted, Core SHALL revoke all its shares and remove it from the owner's invitations,
dropping invitations left with no resources.

#### Scenario: Invitation cleaned up
- **WHEN** `proxyKey1` shares `conversations/<b1>/folder/conversation 1` and then deletes the conversation
- **THEN** `GET /v1/invitations` answers `{"invitations":[]}`

### Requirement: Move permissions and surviving access
Except for operations involving complex file URLs, on POST `/v1/ops/resource/move` Core SHALL require READ, WRITE and
SHARE on sourceUrl and WRITE on destinationUrl (else 403). After a move within one private bucket, shares and invitations
SHALL follow the resource to the destination; after a move to another bucket, shares and invitations of the source
SHALL be revoked. Complex file operations SHALL follow the added single-file permission and sharing rules below.

#### Scenario: Share follows a move
- **WHEN** `proxyKey2` holds READ on `conversations/<b1>/folder/conversation` and `proxyKey1` moves it to
  `conversations/<b1>/folder2/conversation2`
- **THEN** `proxyKey2` can `GET` the new URL and the invitation lists the new URL

#### Scenario: Admin moving a private resource
- **WHEN** an admin moves `conversations/<b1>/folder/conversation` to `conversations/public/folder/conversation`
- **THEN** Core answers `403` and the source is unchanged

### Requirement: Copy permissions
On POST `/v1/ops/resource/copy` Core SHALL require READ on sourceUrl (plus WRITE for applications and toolsets) and
WRITE on destinationUrl (else 403), and SHALL NOT copy shares to the destination. For move and copy, differing types,
equal URLs, folders or a missing source SHALL be answered 400, except that operations involving a complex file URL
SHALL allow the file-group combinations defined by file-content. Other operations SHALL retain the same-type restriction.

#### Scenario: Recipient copies a shared conversation
- **WHEN** `proxyKey2` holds READ on `conversations/<b1>/c` and copies it to `conversations/<b2>/c`
- **THEN** Core answers `200`, and `proxyKey1` gets `403` on `conversations/<b2>/c`

### Requirement: Create a publication
On `POST /v1/ops/publication/create` Core SHALL store the request as `publications/<caller bucket>/<id>` with
`"status":"PENDING"`, `author` and `createdAt`, copy each `ADD`/`ADD_IF_ABSENT` source into a review bucket (setting
`reviewUrl`), and answer `200` with the publication. `targetFolder` SHALL start with `public/` and end with `/`, and
each `targetUrl` SHALL lie in it.

#### Scenario: Pending publication
- **WHEN** `proxyKey1` publishes `conversations/<b1>/my/folder/conversation` to `conversations/public/folder/conversation`
  with `"targetFolder":"public/folder/"`
- **THEN** Core answers `200` with `"status":"PENDING"`, `"url":"publications/<b1>/<id>"` and a `reviewUrl` in a review bucket

### Requirement: Publication request validation
Core SHALL answer `create` `400` when the request has neither resources nor `rules`, has `rules` with `targetFolder`
`public/`, has a rule without `function` or `source` or (other than `TRUE`/`FALSE`) without `targets`, a missing
`action`, a folder or missing source, mismatched types, duplicate URLs, an `ADD` target that exists, or a type outside
files, conversations, prompts, applications, toolsets, skills and projects.

#### Scenario: Rule without targets
- **WHEN** a rule is `{"source":"roles","function":"CONTAIN"}`
- **THEN** Core answers `400` with body `Rule CONTAIN does not have targets`

#### Scenario: Rules at the root folder
- **WHEN** `targetFolder` is `public/` and `rules` is non-empty
- **THEN** Core answers `400`

### Requirement: Publication source and target access
Core SHALL require the publisher to read each source or be admin (else `403`
`You don't have permission to access resource <url>`), and to pass every target folder's rules or be admin (else `403`
`User don't have permissions to the provided target resources`). A non-admin `DELETE` of a public code application
authored by another bucket SHALL be answered `400`.

#### Scenario: Target folder rules exclude the publisher
- **WHEN** `public/folder/` holds the rule `{"source":"title","function":"CONTAIN","targets":["Engineer"]}` and
  `proxyKey1` publishes into `public/folder/folder2/`
- **THEN** Core answers `403`

### Requirement: Review bucket access
Core SHALL grant the publication author `READ` only on its review copies (bucket `<author bucket>publications/<id>/`)
and an admin `READ`, `WRITE` and `SHARE` on them; others SHALL get `403`, except a per-request key with `READ` that an
entry granted in it covers or that its covered star reaches (resource-dependencies "The initiator's rights under the
star").

#### Scenario: Author reads the review copy
- **WHEN** `proxyKey1` sends `GET` on its publication's `reviewUrl`
- **THEN** Core answers `200`, and its `PUT` or `DELETE` on that URL is answered `403`

#### Scenario: Other user
- **WHEN** a JWT with role `user` sends `GET` on that `reviewUrl`
- **THEN** Core answers `403`

#### Scenario: Administrator's star key reads a review copy
- **WHEN** an admin consented to the star of an application with `read` and `write`, and the application sends `GET`
  and `PUT` on a pending publication's `reviewUrl` with its key
- **THEN** the `GET` is answered `200` and the `PUT` `403`

### Requirement: Read, list and delete publications
Core SHALL allow `POST /v1/ops/publication/{get|delete}` with `{"url":"publications/<bucket>/<id>"}` and `list` with
`{"url":"publications/<bucket>/"}` to that bucket's owner or an admin, and `list` of `publications/public/` (pending
requests) to admins only; others SHALL get `403` `Forbidden resource: <url>`. `list` SHALL omit `resources` and `rules`;
deleting a pending publication SHALL delete its review copies.

#### Scenario: Non-admin lists public publications
- **WHEN** `proxyKey1` sends `list` with `{"url":"publications/public/"}`
- **THEN** Core answers `403`

#### Scenario: Owner deletes
- **WHEN** `proxyKey1` deletes its pending publication
- **THEN** Core answers `200` and `GET` on the `reviewUrl` is answered `404`

### Requirement: Approve and reject are admin-only
Core SHALL answer `POST /v1/ops/publication/{approve|reject|update}` from a non-admin with `403` and answer approve or
reject of a publication that is not `PENDING` with `404` `Publication is already finalized: <url>`.

#### Scenario: Owner approves own publication
- **WHEN** `proxyKey1` sends `approve` for its own publication
- **THEN** Core answers `403`

### Requirement: Approving a publication
On approve Core SHALL set `"status":"APPROVED"`, drop it from `publications/public/`, store its `rules` under its
`targetFolder`, copy review copies to their `targetUrl`s with `displayAuthor` as author, delete the review copies and the
`DELETE` targets, notify the author `Your request has been approved by admin`, and answer `200` with the publication.

#### Scenario: Published under rules
- **WHEN** an admin approves a publication of `conversations/public/folder/conversation` with rules
  `[{"function":"EQUAL","source":"roles","targets":["user"]}]`
- **THEN** the review copy answers `404`, a JWT with role `user` gets `200` on the target, and `proxyKey1` gets `403`

### Requirement: Author of a published application or toolset
A published application or toolset SHALL keep the `author` of its source, as `GET` and `owner` of its listing entry
report it, whether or not the publication has `displayAuthor`. `displayAuthor` SHALL be only the audit `author` of the
published copy, in `GET /v1/metadata/`.

#### Scenario: Published application keeps its author
- **WHEN** a user saved an application with `"author": "original-dev"`, and an admin approves its publication with
  `"displayAuthor": "dream-team"`
- **THEN** `GET /v1/applications/public/<name>` has `author` `original-dev`, its entry in `GET /openai/applications`
  has `owner` `original-dev`, and `GET /v1/metadata/applications/public/<name>` has `author` `dream-team`

#### Scenario: Published toolset keeps its author
- **WHEN** a user saved a toolset with `"author": "original-dev"`, and an admin approves its publication with
  `"displayAuthor": "dream-team"`
- **THEN** `GET /v1/toolsets/public/<name>` has `author` `original-dev`

### Requirement: Rejecting a publication
On reject with `{"url","comment"}` Core SHALL set `"status":"REJECTED"`, drop it from `publications/public/`, delete
the review copies, notify the author `Your request has been rejected by admin[: <comment>]`, and answer `200` with the
publication; no target and no rule SHALL be written.

#### Scenario: Nothing published
- **WHEN** an admin rejects the pending publication of `conversations/public/folder/conversation`
- **THEN** `GET /v1/conversations/public/folder/conversation` is answered `404` for every caller

### Requirement: List folder rules
On `POST /v1/ops/publication/rule/list` with `{"url":"public/<folder>/"}` Core SHALL answer `200` with
`{"rules":{"<folder url>":[<rules>]}}` for the folder and each ancestor that has rules, when the caller may read the
folder (else `403`). A URL that does not start with `public/` or does not end with `/` SHALL be answered `400`.

#### Scenario: Rules of a restricted folder
- **WHEN** `public/folder/` has the role `user` rule and a JWT with role `user` lists `{"url":"public/folder/"}`
- **THEN** Core answers `{"rules":{"public/folder/":[{"function":"EQUAL","source":"roles","targets":["user"]}]}}`, and
  `proxyKey1` gets `403`

### Requirement: List own published resources
On `POST /v1/ops/publication/resource/list` with `{"resourceTypes":[...]}` Core SHALL answer `200` with the metadata of
the source resources of the caller's `APPROVED` publications whose type is listed.

#### Scenario: Approved source listed
- **WHEN** `proxyKey1`'s publication of `conversations/<b1>/my/folder/conversation` was approved and it lists
  `{"resourceTypes":["CONVERSATION"]}`
- **THEN** the answer holds an item with `"url":"conversations/<b1>/my/folder/conversation"`

### Requirement: Complex files inherit resource-root access
For the new v1 routes and copy/move operations, Core SHALL evaluate access to complex files on their owning root.
An existing root or covering-folder share, publication or per-request grant SHALL apply without adding per-file sharing.
READ SHALL permit reading every file; WRITE SHALL permit file mutations subject to the resource's validation.

#### Scenario: Shared and published roots cover files
- **WHEN** a caller can read a shared or published skill/project root
- **THEN** the caller can read its new v1 file content and metadata; a READ-only recipient cannot PUT or DELETE its files
- **Test:** `UniversalFileApiTest.testSharedAndPublishedRootAccess`

#### Scenario: Per-request root grant covers files
- **WHEN** an application key has READ on a complex root or its covering folder
- **THEN** it can read the new file route but cannot write without root WRITE
- **Test:** `UniversalFileApiTest.testPerRequestRootAccess`

### Requirement: Key grants on a path inside a skill or project
Wherever Core checks access to a URL inside a skill or project, the URL SHALL hold the permissions on its root and
those the access rules give the URL itself, as a file in a files bucket does: an attachment or `perRequestSharedResources`
entry on that file or a folder above it. A grant on a path SHALL NOT cover other paths, the root or the `/v2` routes,
which check the root, and SHALL be matched by URL at request time.

#### Scenario: Grant inside a resource
- **WHEN** a key holds READ on `<root>/files/refs/a.txt`, READ on `<root>/files/refs/`, or READ and WRITE on that folder
- **THEN** the file grant reads that file and its metadata only; the folder grants read, or also write, every file below
  `refs/` and list it, and get `403` elsewhere
- **Test:** `UniversalFileApiTest.testGrantInsideResource`

#### Scenario: Grant follows the file URL
- **WHEN** the file under a grant is rewritten and then deleted
- **THEN** the key reads the new content, then gets `404`; a grant on an internal path gets `404`
- **Test:** `UniversalFileApiTest.testFileGrantFollowsTheFileUrl`

### Requirement: Passing on a path inside a skill or project
Attaching a file or folder inside a skill or project, or granting one with `per-request-permissions/grant`, SHALL need
the caller to hold the permissions on that path as the v1 file routes check them, else `403`. Core SHALL record the
canonical path alone, never the root, and a grant on the root SHALL keep its meaning.

#### Scenario: Own file attached to a model call
- **WHEN** the owner attaches `<root>/files/refs/a.txt` to a model call
- **THEN** the call succeeds and the model's key reads that file, and gets `403` for `refs/b.txt` and the listing
- **Test:** `UniversalFileApiTest.testOwnFileAttachedToModel`

#### Scenario: Shared file attached to a model call
- **WHEN** a user the root is shared with attaches `<root>/files/refs/a.txt` to a model call
- **THEN** the call succeeds and the model's key reads the file, and the rest of the resource through the user's share;
  attaching a file of a resource the user cannot read fails the call with `403`
- **Test:** `UniversalFileApiTest.testSharedFileAttachedToModel`

#### Scenario: Per-request grant inside a resource
- **WHEN** an application with READ on the root grants `<root>/files/refs/%61.txt`, `refs/` and the root, and an
  application with READ and WRITE on `refs/` grants `refs/a.txt`
- **THEN** Core stores the canonical URLs with the permissions granted; WRITE beyond the caller's permissions, a path
  outside its grant or a key without access gets `403`
- **Test:** `UniversalFileApiTest.testGrantPerRequestInsideResource`

### Requirement: New complex file APIs hide internal paths
After root authorization, the new complex file routes and file-operation targets SHALL return 404 for decoded path
segments `.dial-resource`, `.dial-folder` or `v` anywhere in the addressed complex path. Encoded names SHALL not bypass
this guard. Path decoding SHALL not let encoded separators, traversal or backslash aliases reach internal storage.
The existing v2 path-validation behavior SHALL remain unchanged.

#### Scenario: Internal paths and encoded variants
- **WHEN** an authorized caller uses any new content, metadata or ops path naming reserved segments at root or nested depth, including encoded variants
- **THEN** Core answers 404 for hidden segments and rejects invalid separator/traversal aliases without accessing internal storage
- **Test:** `UniversalFileApiTest.testHiddenPaths`; `ResourceOperationApiTest.testComplexFileHiddenPaths`

### Requirement: Extended single-file operations use root permissions
For operations involving a complex file, copy SHALL require source READ and destination WRITE; move SHALL require
source READ and WRITE and destination WRITE, without requiring SHARE. Complex sides SHALL be checked at their roots;
plain sides SHALL be checked at their file URLs. Permission checks SHALL precede resource/file existence reads.
Plain-file-only and whole-resource operations SHALL retain their existing permissions.

#### Scenario: READ and WRITE are enough for a complex file move
- **WHEN** a caller holds READ and WRITE but not SHARE on the complex source root and WRITE on the destination root
- **THEN** a valid file move succeeds, while a whole-resource move remains subject to its existing SHARE requirement
- **Test:** `ResourceOperationApiTest.testComplexFileMovePermissions`

#### Scenario: Denied destination is not inspected
- **WHEN** a caller lacks WRITE on the destination root of a complex file copy/move, whether the destination exists or not
- **THEN** Core answers 403 and changes neither source nor destination
- **Test:** `ResourceOperationApiTest.testComplexFileOperationAccessBeforeExistence`

### Requirement: File operations do not relocate complex root shares
Copying or moving one complex file SHALL NOT move or copy its owning root's shares, invitations or publications.
Destination access SHALL come from the destination root. When a plain file is moved into a complex resource, its
source shares and invitations SHALL be revoked after source deletion, not translated into per-file complex grants.
Failed source deletion SHALL retain source shares with the surviving source.

#### Scenario: Complex root shares remain at their roots
- **WHEN** a caller copies or moves a file between two shared complex resources
- **THEN** each root's recipients and invitations stay unchanged; destination readers gain the file only through destination-root access
- **Test:** `ResourceOperationApiTest.testComplexFileRootSharesStayPut`

#### Scenario: Plain source shares are not converted
- **WHEN** a caller successfully moves a shared plain file into a complex resource
- **THEN** source shares/invitations are removed and no per-file complex share is created
- **Test:** `ResourceOperationApiTest.testPlainFileMoveIntoComplexShareCleanup`

### Requirement: Extended file moves preserve org-unit ownership
A file move within the public shared space SHALL retain the existing prohibition on changing the owning org unit.
For a complex file, ownership SHALL be evaluated on its root. A prohibited move SHALL answer 409 before any mutation;
a copy SHALL remain possible when source and destination permissions permit it.

#### Scenario: Public file move across unit owners
- **WHEN** a caller moves a complex file within public space into, out of or between org units
- **THEN** Core answers 409 and keeps both sides unchanged; an authorized copy of the same file can succeed
- **Test:** `OrgUnitSkillApiTest.testComplexFileMoveAcrossUnitOwners`

### Requirement: Handing on a public folder
Handing on a public folder SHALL need the caller to pass the read rules of the folder and of every folder below it
that no org unit owns, a rule counting by its folder path: attaching it to a request or a response, granting `READ` on
it, a schema-rich application's file property, a resource dependency. Otherwise Core SHALL answer `403`, or leave the
folder out of a response's grants. Admins, global readers, a folder the key holds and write-only grants SHALL be
unaffected.

#### Scenario: Attachment over a folder the rules hide
- **WHEN** `public/pf/hidden/` has rules only admins match and a user attaches `files/public/pf/` to a chat completion,
  with org units off or on
- **THEN** Core answers `403`; attaching `files/public/pf/open/` succeeds, and so does an admin's attachment of
  `files/public/pf/`

#### Scenario: Grant over a folder the rules hide
- **WHEN** an application's key, issued for that user, grants `READ` on `files/public/pf/` to another application
- **THEN** Core answers `403` with body `Access to resource is forbidden: files/public/pf/`; a grant on
  `files/public/pf/open/` succeeds

#### Scenario: Folder in a deployment's response
- **WHEN** an application's key, issued for that user, calls a model whose response attaches `files/public/pf/`
- **THEN** the call succeeds, and the key gets `403` on `files/public/pf/hidden/h.txt`

#### Scenario: Folder in a schema-rich application's file property
- **WHEN** the user saves an application whose schema-declared file property is `files/public/pf/`
- **THEN** Core answers `403` with body `No read access to file: files/public/pf/`; with `files/public/pf/open/` the
  application is saved

#### Scenario: Rule with nothing behind it
- **WHEN** `public/pf2/team/` keeps its admins-only rule after its last file is deleted, and the user attaches
  `files/public/pf2/`
- **THEN** Core answers `403`, while the user still reads `files/public/pf2/open/o.txt`

#### Scenario: Rule left inside a unit
- **WHEN** org units are on, a rule nobody matches remains on `public/Acme/Risk/` inside unit `Acme/Risk`, and a user
  who holds roles in every unit attaches `files/public/`
- **THEN** the call succeeds

### Requirement: Admin rights of a key with a covered star
A per-request key with a covered star SHALL get `READ` only, within the star's rights, where the admin access reaches,
when its initiator matches a non-empty `access.admin.rules`; it is never admin for administrative actions
(resource-dependencies "The initiator's rights under the star", "Administrative actions stay with the user").

#### Scenario: Administrator's star key reads public content the rules hide
- **WHEN** an admin consented to the star of an application with `read` and `write`, and the folder rules let only role
  `team-x` read `prompts/public/star-admin/`
- **THEN** the application reads `prompts/public/star-admin/p` with its key and gets `403` writing it
