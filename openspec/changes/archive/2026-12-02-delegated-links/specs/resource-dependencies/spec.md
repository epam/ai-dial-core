# Spec Delta

## ADDED Requirements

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
