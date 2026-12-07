## ADDED Requirements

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

### Requirement: The consent document skips what the caller cannot see
`GET /v1/consent/{id}` SHALL walk the declared chain without a dependency that is gone or that the caller cannot see,
leaving it out of `consent.deployments` too, and SHALL answer `200`.

#### Scenario: Deleted dependency
- **WHEN** a declares an application that was deleted, and the user reads `GET /v1/consent/applications/<own bucket>/a`
- **THEN** Core answers `200`, and the deleted application is not in `consent.deployments`

#### Scenario: Dependency the caller cannot see
- **WHEN** a declares a config application whose `userRoles` do not admit the caller
- **THEN** Core answers `200` without it, where it answered `403 Forbidden deployment` before

## MODIFIED Requirements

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
