# identity-providers Specification

## Purpose
Describe how Core resolves a caller that sends a token: which identity provider accepts the token, and where the
caller's claims and roles come from, including the claims an enrichment service adds.

## Requirements

### Requirement: Claims enrichment request
When the identity provider that accepted a caller's token has a `claimsEnrichment` block, Core SHALL send
`GET {endpoint}` to the enrichment service with the caller's token as `Authorization: Bearer <token>`, whatever
scheme the caller used, and no body, after the token is
accepted and before the request is authorized. An identity provider without the block SHALL resolve the caller as
before, with no request to any enrichment service.

#### Scenario: JWT caller of a provider with enrichment
- **WHEN** a client sends `GET /v1/user/info` with `Authorization: Bearer <jwt>` and the provider that accepts the JWT
  has `claimsEnrichment` with `endpoint` pointing at the enrichment service
- **THEN** the enrichment service receives one `GET` on that endpoint whose `Authorization` header is
  `Bearer <jwt>`

#### Scenario: Provider without enrichment
- **WHEN** a client sends `GET /v1/user/info` with a JWT that a provider without `claimsEnrichment` accepts
- **THEN** no enrichment service receives a request and the answer is the same as without this feature

### Requirement: Allowed claims from the enrichment service
On a `200` answer whose body is a JSON object, Core SHALL take each top-level field named in the block's
`allowedClaims` (default `["groups"]`) and drop every other field. A field taken is added to the caller's claims when
the token has no claim of that name; when it has one, the rules of the requirement on existing claims apply.

#### Scenario: Default allowlist
- **WHEN** the token has no `groups` claim, `allowedClaims` is not set, and the service answers
  `{"groups": ["OU_A"], "department": "Sales"}`
- **THEN** `GET /v1/user/info` answers `userClaims` with `groups: ["OU_A"]` and without `department`

#### Scenario: Listed claim
- **WHEN** `allowedClaims` is `["groups", "department"]` and the service answers
  `{"groups": ["OU_A"], "department": "Sales"}`
- **THEN** `userClaims` has `groups: ["OU_A"]` and `department: ["Sales"]`

### Requirement: Identity claims are never taken
Core SHALL drop a field of the enrichment answer named `sub`, `iss`, `aud`, `exp`, `iat`, `nbf`, `azp`, `scp` or `scope`, or
named by
the first segment of the provider's `userIdPath`, `userEmailPath`, `userDisplayName`, `costObjectPath` or
`loggingKey`, even when `allowedClaims` lists it and even when the token has no such claim.

#### Scenario: Email the token lacks
- **WHEN** the provider's `userEmailPath` is `email`, the token has no `email` claim, `allowedClaims` is
  `["groups", "email"]`, and the service answers `{"groups": ["OU_A"], "email": "boss@example.com"}`
- **THEN** the caller has no email: a rule or role assignment on the `email` source does not match
  `boss@example.com`, and `userClaims` has no `email`

#### Scenario: User id
- **WHEN** the provider's `userIdPath` is `oid`, `allowedClaims` is `["groups", "oid"]`, and the service answers
  `{"oid": "other-user"}`
- **THEN** `GET /v1/user/info` answers the `userId` from the token, not `other-user`

### Requirement: Value types and existing claims
Core SHALL take only a string or an array of strings from the enrichment answer and drop any other value. When the
token already has the claim, Core SHALL keep the token's string when the service answers a string, and SHALL answer
the union when the service answers an array or the token has an array: the token's values first, then the service's
new ones, without duplicates. A token claim that is neither a string nor an array SHALL be kept as it is.

#### Scenario: Union of arrays
- **WHEN** the token has `groups: ["G1", "OU_A"]` and the service answers `{"groups": ["OU_A", "OU_B"]}`
- **THEN** `userClaims` has `groups: ["G1", "OU_A", "OU_B"]`

#### Scenario: Token string and service array
- **WHEN** the token has `groups: "G1"` and the service answers `{"groups": ["OU_A"]}`
- **THEN** `userClaims` has `groups: ["G1", "OU_A"]`

#### Scenario: Token string kept
- **WHEN** `allowedClaims` is `["title"]`, the token has `title: "Manager"` and the service answers
  `{"title": "Director"}`
- **THEN** `userClaims` has `title: ["Manager"]`

#### Scenario: Value of another type
- **WHEN** `allowedClaims` is `["groups", "level"]` and the service answers `{"groups": ["OU_A"], "level": 3}`
- **THEN** `userClaims` has `groups: ["OU_A"]` and no `level`

### Requirement: Delimited roles of the token are kept
When the provider's `rolePath` names a top-level claim that the token has as a string, `rolesDelimiter` is set, and the
service answers an array for that claim, Core SHALL split the token's string by the delimiter before the union.

#### Scenario: Delimited token roles
- **WHEN** the provider's `rolePath` is `groups` and its `rolesDelimiter` is `,`, the token has `groups: "admin,G1"` and
  the service answers `{"groups": ["OU_A"]}`
- **THEN** `GET /v1/user/info` answers `roles: ["admin", "G1", "OU_A"]`

### Requirement: Roles and rules read the merged claims
Core SHALL read the caller's roles from the provider's `rolePath` in the merged claims, and the claims that rules and
org-unit role assignments match SHALL be the merged claims.

#### Scenario: Roles from both sources
- **WHEN** the provider's `rolePath` is `groups`, the token has `groups: ["G1"]` and the service answers
  `{"groups": ["OU_A"]}`
- **THEN** `GET /v1/user/info` answers `roles: ["G1", "OU_A"]`

### Requirement: Empty enrichment answer
Core SHALL add nothing and continue with the token's claims when the enrichment service answers `204`, or `200` with
an empty JSON object.

#### Scenario: No content
- **WHEN** the service answers `204`
- **THEN** the request proceeds and `userClaims` holds only the token's claims

### Requirement: Enrichment service rejects the token
When the enrichment service answers `401`, Core SHALL reject the caller's request with `401`, whatever the block's
`onFailure` is and whatever the answer's body is.

#### Scenario: Service answers 401
- **WHEN** the service answers `401` to the enrichment request
- **THEN** the client's `GET /v1/user/info` is answered `401`

### Requirement: Enrichment failure
When the enrichment call fails in any other way (a status other than `200`, `204` and `401`, a body that is not a
JSON object or is larger than 64 KiB, a connection error, or no answer within `timeoutMs`, default 2000), Core SHALL
log a warning and continue with the token's claims when `onFailure` is `continue` (the default), and SHALL reject the
request with `401` when `onFailure` is `reject`.

#### Scenario: Service error, continue
- **WHEN** the service answers `500` and `onFailure` is not set
- **THEN** the client's request proceeds, `userClaims` holds only the token's claims, and roles come from the token

#### Scenario: Timeout, continue
- **WHEN** the service answers after `timeoutMs`
- **THEN** the client's request proceeds with the token's claims only

#### Scenario: Service error, reject
- **WHEN** the service answers `500` and `onFailure` is `reject`
- **THEN** the client's request is answered `401`

### Requirement: Enrichment answers are cached per user
Core SHALL keep a successful enrichment answer per identity provider and user id for `cacheTtlMs` (default 60000)
and use it for that user's requests instead of a new call, whatever token they carry. Concurrent requests of one
user SHALL share one call. A failed call SHALL NOT be kept. The cache SHALL be held by each Core instance.

#### Scenario: Second request within the TTL
- **WHEN** a user sends two requests within `cacheTtlMs`, the second with a different token for the same user id
- **THEN** the enrichment service receives one request

#### Scenario: Request after the TTL
- **WHEN** the same user sends a request after `cacheTtlMs` has passed
- **THEN** the enrichment service receives a new request

#### Scenario: Failure not kept
- **WHEN** the service answers `500` to a user's request and the user sends another request
- **THEN** the enrichment service receives a second request

### Requirement: Enrichment for opaque tokens
For an opaque-token provider (one with `userInfoEndpoint`: Core cannot check its tokens itself and has that endpoint
accept the token and return its claims), Core SHALL send the enrichment request after the endpoint has answered
`200`, and SHALL merge the enrichment answer into the claims of that answer by the same rules.

#### Scenario: Opaque token
- **WHEN** the only provider has `userInfoEndpoint` and `claimsEnrichment`, the userinfo endpoint answers
  `{"sub": "u1"}` and the enrichment service answers `{"groups": ["OU_A"]}`
- **THEN** `GET /v1/user/info` answers `userId: "u1"` and `userClaims` with `groups: ["OU_A"]`

### Requirement: Enrichment rejection with several opaque-token providers
When several providers have `userInfoEndpoint` and a provider's userinfo endpoint accepts the token but its enrichment
rejects the caller (`401`, or a failure with `onFailure: reject`), Core SHALL reject the request with `401`, even when
another provider accepts the same token.

#### Scenario: Another provider accepts the token
- **WHEN** providers `a` and `b` have `userInfoEndpoint`, both endpoints accept the token, only `a` has
  `claimsEnrichment` and its service answers `401`
- **THEN** `GET /v1/user/info` is answered `401`

### Requirement: Opaque-token claims kept per token
For an opaque-token provider, Core SHALL keep the caller's claims per token for one to two minutes, as it keeps the
userinfo endpoint's answers, including the claims of a request whose enrichment failed with `onFailure: continue`.

#### Scenario: Failure with continue, same token
- **WHEN** the only provider has `userInfoEndpoint` and `claimsEnrichment`, the service answers `500` to a request, and
  the same token is sent again within a minute after the service has recovered
- **THEN** the second request has the token's claims only and the enrichment service receives no second request

### Requirement: Enrichment settings are checked at start
Core SHALL refuse to start when an identity provider's `claimsEnrichment` block has an unknown `type`, an `http`
block has no `endpoint`, the `endpoint` is not an `http(s)` URL with a valid host and port, `allowedClaims` is not an array of claim
names, `timeoutMs` or `cacheTtlMs` is not positive, `onFailure` is not `continue` or `reject`, a
`googleWorkspaceGroups` block's `claim` is blank or reserved, or the block is set with a `fn:` `rolePath`.

#### Scenario: Missing endpoint
- **WHEN** an identity provider has `claimsEnrichment: {"type": "http"}`
- **THEN** Core does not start and names the provider's missing `endpoint`

#### Scenario: Function role path
- **WHEN** an identity provider has `rolePath: "fn:getGoogleWorkspaceGroups"` and a `claimsEnrichment` block
- **THEN** Core does not start

#### Scenario: Reserved groups claim
- **WHEN** an identity provider has `claimsEnrichment: {"type": "googleWorkspaceGroups", "claim": "email"}`
- **THEN** Core does not start and names the `claim`

### Requirement: Google Workspace groups request
For a `claimsEnrichment` block of `type: "googleWorkspaceGroups"`, Core SHALL send
`GET {endpoint}/v1/groups/-/memberships:searchDirectGroups?query=member_key_id=='<email>'` with the caller's
`Authorization` header, `<email>` being the caller's `email` claim and `endpoint` defaulting to
`https://content-cloudidentity.googleapis.com`. Without an `email` claim the enrichment SHALL fail with no request.

#### Scenario: Caller without email
- **WHEN** the userinfo endpoint answers `{"sub": "u1"}` and the block has `onFailure: "reject"`
- **THEN** Cloud Identity receives no request and the client's request is answered `401`

### Requirement: Google Workspace groups in the claims
On a `200` answer, Core SHALL put the `groupKey.id` of each item of `memberships` as an array of strings under the
claim named by the block's `claim` (default `groups`) and merge it by the rules of claims enrichment. Status codes,
failures and the cache SHALL follow the claims enrichment requirements, except that an answer is a failure only when it
is larger than 1 MiB; `allowedClaims` does not apply.

#### Scenario: Groups added to the claims
- **WHEN** the only provider has `userInfoEndpoint`, `rolePath: "groups"` and `claimsEnrichment: {"type":
  "googleWorkspaceGroups"}`, the userinfo endpoint answers `{"sub": "u1", "email": "u1@example.com"}` and Cloud
  Identity answers `{"memberships": [{"groupKey": {"id": "team-a@example.com"}}]}`
- **THEN** Cloud Identity receives one request for `member_key_id=='u1@example.com'` with the caller's token, and
  `GET /v1/user/info` answers `roles: ["team-a@example.com"]` and `userClaims` with `groups: ["team-a@example.com"]`

#### Scenario: Full page of groups
- **WHEN** Cloud Identity answers 200 memberships whose body is larger than 64 KiB and smaller than 1 MiB
- **THEN** `GET /v1/user/info` answers 200 roles

#### Scenario: No memberships
- **WHEN** Cloud Identity answers `{}`
- **THEN** the request proceeds with no `groups` claim and no roles from groups

#### Scenario: Groups failure, continue
- **WHEN** the block has no `onFailure` and Cloud Identity answers `403`
- **THEN** the client's request proceeds with the userinfo claims only

### Requirement: Function role path for Google groups
For a provider with `userInfoEndpoint`, Core SHALL treat `rolePath: "fn:getGoogleWorkspaceGroups"` as `rolePath:
"groups"` together with `claimsEnrichment: {"type": "googleWorkspaceGroups", "claim": "groups", "onFailure":
"reject", "timeoutMs": 10000}`. For a provider without `userInfoEndpoint`, Core SHALL read it as a claim path, as
before, and SHALL NOT call Cloud Identity.

#### Scenario: Roles as today
- **WHEN** the only provider has `userInfoEndpoint` and `rolePath: "fn:getGoogleWorkspaceGroups"`, the userinfo
  endpoint answers `{"sub": "u1", "email": "u1@example.com"}` and Cloud Identity answers one membership
  `team-a@example.com`
- **THEN** `GET /v1/user/info` answers `roles: ["team-a@example.com"]` and `userClaims` with
  `groups: ["team-a@example.com"]`

#### Scenario: Groups call fails
- **WHEN** the provider has `rolePath: "fn:getGoogleWorkspaceGroups"` and Cloud Identity answers `500`
- **THEN** the client's request is answered `401`

#### Scenario: JWT provider keeps reading it as a claim path
- **WHEN** the only provider has `jwksUrl`, no `userInfoEndpoint` and `rolePath: "fn:getGoogleWorkspaceGroups"`, and
  a caller sends a token Core accepts
- **THEN** Core sends no request to Cloud Identity and the caller has no roles from that path

### Requirement: Unknown role function refused
Core SHALL refuse to start when a provider with `userInfoEndpoint` has a `rolePath` entry that starts with `fn:`, other
than `rolePath: "fn:getGoogleWorkspaceGroups"` as the whole `rolePath`.

#### Scenario: Misspelt function
- **WHEN** a provider has `userInfoEndpoint` and `rolePath: "fn:getGoogleWorkspaceGroup"`
- **THEN** Core does not start
