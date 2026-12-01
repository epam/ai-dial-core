# Spec Delta

## ADDED Requirements

### Requirement: Delegated links
An entry with `delegate: true` is a delegated link: a right its holder gives its callers, whatever their rights on
the target. Only a deployment that an admin alone can write SHALL hold such entries: a router (router-deployment
"Delegated links of a router") and an application of the config file or the platform bucket ("Delegated links of an
application"). The other requirements of this capability SHALL apply only to entries that are not delegated links.
`delegate` defaults to `false`.

#### Scenario: Delegated link in an application of the public bucket
- **WHEN** an admin sends `PUT /v1/applications/public/resource-dependency-app` with an entry targeting
  `models/platform/hidden-model` (`read`) and `delegate: true`
- **THEN** Core answers `400` with a message starting `Invalid resource dependencies`

#### Scenario: Entry without the field
- **WHEN** an application declares an entry without `delegate`, or with `delegate: false`
- **THEN** the entry is read as before, and `GET` of the application returns it without `delegate`

### Requirement: Delegated links of an application
An application of the config file or of the platform bucket MAY hold delegated links, under the entry rules of
router-deployment "Delegated links of a router". Core SHALL answer `400` `Invalid resource dependencies: ` to a write
of a platform application whose link breaks those rules, and to a write of an application of another bucket that
holds a link, an admin's included. A link that breaks the rules, or whose application is of another bucket, SHALL
grant nothing.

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
  `required: true`, or targets `files/public/policies/`, `routers/platform/r1` or `applications/public/some-app`
- **THEN** each write is answered `400`

#### Scenario: Link of a config-file application that breaks the entry rules
- **WHEN** the config-file application `broken-app` declares a delegated link to `models/platform/hidden-model` with
  `access: ["read", "write"]`, a caller calls it, and `broken-app` calls `hidden-model` with the key it received
- **THEN** the config loads, and that call answers `403`

#### Scenario: Request and link in one section
- **WHEN** a platform application declares `files/public/policies/` with `read` and no `delegate`, and a delegated
  link to `models/platform/hidden-model`
- **THEN** Core answers `200`, and the first entry is resolved as before

### Requirement: Call through a delegated link
When a request with a per-request key issued to an application or a proxy-mode router names a deployment that
holder has a delegated link to, Core SHALL treat it as a granted candidate of router-deployment: no check that the
caller may use it, and the grant in the keys minted for it. The link SHALL grant that deployment only, not what its
pass goes on to, and SHALL be read when the request arrives. A key issued to another deployment or to a route, and a
decide request key, SHALL get nothing.

#### Scenario: Application calls a hidden model
- **WHEN** the config application `linked-app` admits `default-user` and has a delegated link to
  `models/platform/hidden-model`, `hidden-model` has `userRoles: []`, a caller with `default-user` calls `linked-app`,
  and `linked-app` sends `POST /openai/deployments/hidden-model/chat/completions` with the key it received
- **THEN** that call answers `200` with the model's answer, and the same caller gets `403` from `hidden-model`
  directly

#### Scenario: Model named in the body
- **WHEN** `linked-app` sends `POST /anthropic/v1/messages` with `"model": "hidden-model"` and the key it received
- **THEN** that call answers `200`

#### Scenario: Request about a linked deployment
- **WHEN** `linked-app` sends `GET /openai/deployments/hidden-model` and `GET /v1/deployments/hidden-model/limits` with
  the key it received
- **THEN** both answer `200`, and the same caller gets `403` for each directly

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
- **WHEN** `linked-app` calls the router `r-open`, which is in decision mode and has no delegated links, with the key
  it received, and `r-open` answers `{"candidates": ["hidden-model"]}`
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
- **THEN** that call answers `403`, and so does the application's own call of `hidden-model`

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
  `GET /openai/v1/responses/{id}`, both with the key it received
- **THEN** both answer `200`

### Requirement: Limits of a deployment called through a delegated link
The limits of a deployment called through a delegated link SHALL be those of router-deployment "Limits of a granted
candidate", with the holder in place of the router: the caller's roles in the `userRoles` of the alias the holder
was called through, or all the caller's roles when it was called directly or through an alias without `userRoles`.

#### Scenario: Holder called directly
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `hidden-model` that is used up, the caller calls `linked-app`, and `linked-app` calls `hidden-model` with the key
  it received
- **THEN** that call answers `429`

#### Scenario: Holder behind an alias
- **WHEN** `app-front`, which admits `default-user` only, targets `linked-app`, the same caller calls `app-front`, and
  `linked-app` calls `hidden-model` with the key it received
- **THEN** that call answers `200`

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

## MODIFIED Requirements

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
