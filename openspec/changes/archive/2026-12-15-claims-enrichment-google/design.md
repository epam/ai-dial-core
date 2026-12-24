# Design

## Context

A Google provider has `userInfoEndpoint` and `rolePath: "fn:getGoogleWorkspaceGroups"`. Google's tokens are opaque,
so Core sends the token to Google's userinfo endpoint and takes its `200` answer as the claims. Because of the `fn:`
role path, Core then calls Cloud Identity `searchDirectGroups` with the same token and the `email` claim and uses the
group ids as the roles; they never enter the claims. Any failure of that call fails the login, and the call has no
bound but the HTTP client's idle timeout (300 seconds by default). The roles are kept with the userinfo answer per
token for one to two minutes. Since change `claims-enrichment`, other providers add claims through a
`claimsEnrichment` block, and a block next to a `fn:` role path is refused at start.

After the change, for a provider with the Google enricher or the `fn:` alias:

```mermaid
sequenceDiagram
    participant C as Client
    participant Core
    participant U as Google userinfo
    participant G as Cloud Identity
    C->>Core: request with opaque token
    Core->>U: token
    U-->>Core: sub, email
    Core->>G: searchDirectGroups(email), same token (on a cache miss)
    G-->>Core: memberships
    Core->>Core: groups claim, merge, read roles, authorize
    Core-->>C: answer
```

## Decisions

### D1. One enricher with two request types; the role function goes away
The cache, timeout, body limit, failure handling and merge of change `claims-enrichment` stay in one enricher,
renamed `ClaimsEnricher`. Its `type` decides only the URL and how a `200` answer becomes claims: the answer's
allowed fields (`http`), or the Cloud Identity groups under one claim (`googleWorkspaceGroups`). `GetUserRoleFn` and
`GetUserRoleFunctionFactory` are removed; the Google request keeps today's URL and the parsing of
`memberships[].groupKey.id`.

**Rejected: keep the role function next to the hook** - two ways to add access data, and Google groups stay out of
the claims.
**Rejected: a separate enricher class per type** - the cache and failure rules would be written twice.
**Rejected: a source interface with a class per type** - two implementations that differ in a URL and three lines of
answer handling.

### D2. `fn:getGoogleWorkspaceGroups` is `rolePath: "groups"` plus the enricher with `reject` and 10 seconds
The alias keeps an existing Google configuration's roles: Google's userinfo answer has no `groups`, so the roles are
the group ids, as today, and a failed groups call still fails the login. The 10-second bound replaces the client's
idle timeout, which let a hanging call hold a login for minutes.

**Rejected: the block's defaults (`continue`, 2 seconds)** - a Google outage would let users in without their groups,
and a slow but working call would fail logins that work today.

### D3. The groups go into the claims, not only the roles
Once in the claims, rules and org-unit role assignments can match them, as for any other provider, and `/v1/user/info`
shows them in `userClaims`.

**Rejected: roles only, as today** - Google would stay the one provider whose groups rules cannot see.

### D4. One enricher per provider
A `fn:` role path together with a `claimsEnrichment` block is still refused at start: the alias is itself a block.

**Rejected: a list of enrichers** - a new settings shape and an order of merges to define; no deployment asks for it.

### D5. A caller without `email` fails without a request
Today Core sends `member_key_id=='null'` and Google answers an error. The new source fails before the request; with
the alias's `reject` the login fails as before.

**Rejected: send the request as today** - a request that cannot succeed.

### D6. The Cloud Identity base URL is a setting with today's host as default
`endpoint` lets a deployment reach Cloud Identity through a proxy and lets the full-stack tests use a `MockWebServer`.

**Rejected: a fixed URL** - the new scenarios could only be tested with a mocked HTTP client.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Google groups in the claims | Roles only | Roles and the `groups` claim; `userClaims` shows them | Function role path for Google groups, "Roles as today" |
| Bound of the groups call | Client idle timeout (300 s) | 10 s with the alias, `timeoutMs` with the block | Function role path for Google groups |
| Groups call per user | On every per-token userinfo cache miss | Once per user per `cacheTtlMs` on each instance | Enrichment answers are cached per user |
| Caller without `email` | Request with `'null'`, Google error, login fails | No request, failure, login fails with `reject` | Google Workspace groups enrichment, "Caller without email" |
| `fn:` role path with a block | Refused at start | Refused at start | Enrichment settings are checked at start |

## Effect per request

| Case | Today | After | Measured by |
|---|---|---|---|
| Google provider, userinfo cache miss, same user within `cacheTtlMs` | One Cloud Identity call | None | Count of requests the Cloud Identity `MockWebServer` path receives |
| Google provider, enrichment cache miss | One Cloud Identity call | One Cloud Identity call | - |
| Providers without Google groups | - | None: unchanged | - |

No Redis or blob round trip is added.

## Risks / Trade-offs

- The groups claim makes the Redis record of a per-request key larger by the size of the groups, as for any
  enriched claim.
- Users in more groups than one Cloud Identity page holds get the first page only, as today.
- An email with characters that need URL encoding is sent as is, as today.

## Migration Plan

None: an existing `fn:` configuration keeps working through the alias. Operators may replace it with `rolePath:
"groups"` and an explicit block.

## Code map

- `HttpClaimsEnricher.java` (from change `claims-enrichment`) - renamed `ClaimsEnricher.java`; the constructor reads
  the type, `call` builds the URL (the email check for Google), `readAnswer` turns a Google `200` into the groups
  claim.
- `GetUserRoleFunctionFactory.java:getGoogleWorkspaceGroups`, `GetUserRoleFunctionFactory.java:extractGroups` - the
  URL and `extractGroups` move into `ClaimsEnricher`; `GetUserRoleFn.java` and the factory are deleted.
- `IdentityProvider.java:IdentityProvider` (constructor) - read `rolePath`; map `fn:getGoogleWorkspaceGroups` to the
  alias, whose values `IdentityProvider` holds; build the enricher by `type`; drop the factory parameter and `getUserRoleFn`.
- `IdentityProvider.java:from(String, JsonObject, Promise)` - the `getUserRoleFn` branch goes; every provider takes
  the enrich-then-read path.
- `AccessTokenValidator.java:AccessTokenValidator` (constructor) - stops building the factory.
- Tests: `IdentityProviderTest` (constructor calls lose the factory; `testExtractClaims_FromUserInfo_03` becomes an
  alias test), `GetUserRoleFunctionFactoryTest.testExtractGroups` moves to a test of the source, and
  `ClaimsEnrichmentApiTest` gets a Cloud Identity path on its `MockWebServer`.
