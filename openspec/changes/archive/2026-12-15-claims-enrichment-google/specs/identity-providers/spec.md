# Spec Delta

## ADDED Requirements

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

## MODIFIED Requirements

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
