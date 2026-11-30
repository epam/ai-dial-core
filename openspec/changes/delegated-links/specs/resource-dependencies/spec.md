# Spec Delta

## ADDED Requirements

### Requirement: Delegated links
An entry with `delegate: true` is a delegated link: a right its holder gives its callers, whatever their rights on
the target. Only a deployment that an admin alone can write SHALL hold such entries: a router (router-deployment
"Delegated links of a router") and an application of the config file or the platform bucket ("Delegated links of an
application"). Their rules stand in place of "Target of a resource dependency" and "Declarable targets". `delegate`
defaults to `false`.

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
of a platform application whose delegated link breaks those rules, and to a write of an application in any other
bucket that holds a delegated link, an admin's write included. A delegated link of a config-file application that
breaks the rules SHALL grant nothing.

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
  `files/public/policies/`, `routers/platform/r1` or `applications/public/some-app`
- **THEN** each write is answered `400`

#### Scenario: Link of a config-file application that breaks the entry rules
- **WHEN** an approved config-file application declares `files/public/policies/` with `read` and `delegate: true`, and
  the user can read that folder
- **THEN** the config loads, and the key the application receives carries nothing for `files/public/policies/`

#### Scenario: Request and link in one section
- **WHEN** a platform application declares `files/public/policies/` with `read` and no `delegate`, and a delegated
  link to `models/platform/hidden-model`
- **THEN** Core answers `200`, and the first entry is resolved as before

### Requirement: Call through a delegated link
When a deployment is called with a per-request key that Core issued to an application, or to a router in proxy
mode, which has a delegated link to it, Core SHALL NOT check whether the caller may call it (router-deployment
"Granted candidates"), and the keys Core mints for it SHALL hold the grant ("Grant of a candidate in the per-request
key"). The holder's links SHALL be read when the call arrives. A key issued to another deployment, and a decide
request key, SHALL get nothing from them.

#### Scenario: Application calls a hidden model
- **WHEN** the config application `linked-app` admits `default-user` and has a delegated link to
  `models/platform/hidden-model`, `hidden-model` has `userRoles: []`, a caller with `default-user` calls `linked-app`,
  and `linked-app` sends `POST /openai/deployments/hidden-model/chat/completions` with the key it received
- **THEN** that call answers `200` with the model's answer, and the same caller gets `403` from `hidden-model`
  directly

#### Scenario: Model named in the body
- **WHEN** `linked-app` sends `POST /anthropic/v1/messages` with `"model": "hidden-model"` and the key it received
- **THEN** that call answers `200`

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

#### Scenario: Key of another application
- **WHEN** the same caller calls `plain-app`, which has no delegated links, and `plain-app` calls `hidden-model` with
  the key it received
- **THEN** that call answers `403`

#### Scenario: Key handed down
- **WHEN** `linked-app` calls `plain-app` with the key it received, and `plain-app` calls `hidden-model` with its own
  key
- **THEN** the call of `hidden-model` answers `403`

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
links.

#### Scenario: Approval of an application with a request and a link
- **WHEN** `linked-app` declares `files/public/policies/` with `read` and a delegated link to
  `models/platform/hidden-model`, and an admin sends `POST /v1/admin-consent/linked-app` naming the first entry only
- **THEN** Core answers `200`; naming both entries answers `409`

#### Scenario: Application with links only
- **WHEN** an application declares only delegated links, and an admin sends `POST /v1/admin-consent/<id>` for it
- **THEN** Core answers `400`, as for an application that declares nothing, and the links work without an approval
