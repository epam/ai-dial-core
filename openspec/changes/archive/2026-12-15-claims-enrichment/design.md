# Design

## Context

Core resolves a caller with a token once per request. For a JWT provider, the one whose `issuerPattern` matches
verifies the signature against its JWKS keys and Core reads the claims from the token; nothing about the token is
cached, only the keys. For an opaque-token provider (`userInfoEndpoint`), Core cannot check the token itself: it sends
it to the provider's userinfo endpoint, takes its `200` answer as the whole claims map and keeps the result per token
for one to two minutes on each instance. For both kinds the provider
then reads the user id, email, display name, cost object and roles (`rolePath`) from that map, and the whole map
becomes the claims that rules and org-unit role assignments match. Any failure ends the request with `401`. There is
no way to add claims from another source; Google's `fn:getGoogleWorkspaceGroups` fetches groups but writes them as
roles only.

After the change, for a provider with `claimsEnrichment`:

```mermaid
sequenceDiagram
    participant C as Client
    participant Core
    participant IdP as Identity provider
    participant S as Enrichment service
    C->>Core: request with Authorization
    Core->>IdP: JWKS keys (cached) or user info
    IdP-->>Core: keys or base claims
    Core->>Core: verify token, read base claims
    Core->>S: GET endpoint, same Authorization (on a cache miss)
    S-->>Core: extra claims
    Core->>Core: merge, read roles and identity, authorize
    Core-->>C: answer
```

## Decisions

### D1. The enrichment service is called over HTTP, not loaded as a plugin
The service owns the data (a database of groups) and runs where the customer runs it; Core only needs a documented
request and answer. DIAL already extends itself over HTTP (adapters, interceptors, applications), and an HTTP call
keeps customer code off the event loop of every authenticated request.

**Rejected: a provider SPI next to `PluginProvider`** - plugins serve deployment origins from the dynamic config;
identity providers live in static settings, and customer code would run on every authenticated request.
**Rejected: pointing `userInfoEndpoint` at the service** - that turns off Core's JWT check, makes the service the only
validator, replaces all claims, and works only with a single provider.

### D2. The hook runs inside the identity provider, between reading the base claims and reading roles
The provider owns the claims map and all the paths into it (`rolePath`, `userIdPath`, ...). Merging there means
roles, email and claims are read once, from the merged map, for both kinds of provider, and the reserved names come from the same
provider's settings.

**Rejected: merging in `AccessTokenValidator` after `ExtractedClaims` is built** - roles are already extracted then,
so the merge would have to repeat the provider's role logic.

### D3. The cache is keyed by provider and user id, kept on each instance, with a TTL sweep
A user refreshes tokens often; keying by user id makes one call per user per `cacheTtlMs`, not one per token. The
user id is read from the base claims before the call, and the identity claims cannot be changed by the answer (D4), so
the key cannot be steered by the service. Lookups go through `FutureUtil.shareLookup`, which shares a call in flight
and drops a failed one; a lookup ignores an expired entry, and a periodic sweep frees expired entries, as the JWKS and
user info caches do. A caller with
no user id is enriched on every request, without a cache entry.

**Rejected: per token, like the user info cache** - a new call on every token refresh.
**Rejected: Redis, shared between instances** - a Redis round trip on every request, and the claims stored outside
Core's memory; instances times users calls per TTL is acceptable for a first version.

### D4. Only listed claims are taken, and identity claims never
`allowedClaims` (default `["groups"]`) names what the service may add; the names behind the provider's identity and
billing paths, and the standard token claims, are always dropped. Without this, a service could supply an email or
user id the token lacks and so decide who the caller is, or a cost object and so decide who pays. `azp` is reserved
on its own account: `AppIdentityMatcher` compares it with an application's `app_identity`, so a service that could add
it would let a user's token act as that application's workload. `scp` and `scope` are reserved because they state
what the identity provider granted the client.

**Rejected: take any claim the token lacks** - see above.

### D5. A `401` always rejects; other failures follow `onFailure`, default `continue`
Enrichment only adds access, so a failure gives less access, never more; `continue` keeps logins working while the
service is down. A `401` means the service found the token invalid, and Core trusts that. `reject` is there for a
deployment where missing groups must not mean a login with fewer roles.

**Rejected: reject on every failure** - a service outage would block every login.

### D6. A `claimsEnrichment` block with a `fn:` role path is refused at start
With `fn:`, roles come from the function, not from the claims map, so enriched groups would not become roles and the
two sources would conflict. The Google function moves behind the hook in a later change.

**Rejected: run both** - which source the roles come from would depend on the order of two calls.

### D7. The whole call is bounded by `timeoutMs` and the body by 64 KiB
A Vert.x timer resets the request when `timeoutMs` (default 2000) passes, so a slow service delays the caller by at
most that; the client's idle timeout bounds only silence. A body over 64 KiB is a failure, so a broken service cannot
make Core hold large answers per user.

**Rejected: the shared client's connect and idle timeouts only** - they do not bound a slow trickle.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Provider with `claimsEnrichment` | Setting unknown, ignored | Enrichment call, merge, cache | Claims enrichment request and the requirements after it |
| Provider without the block | - | Unchanged | Claims enrichment request, scenario "Provider without enrichment" |

## Effect per request

| Case | Today | After | Measured by |
|---|---|---|---|
| Provider without the block | - | None: no new code runs beyond a null check | - |
| Enrichment cache hit | - | One map lookup and a copy of the claims map for the merge | - |
| Enrichment cache miss | - | One HTTP `GET` to the service, at most `timeoutMs` added to the request | Count of requests the service's `MockWebServer` receives in the cache scenarios |

No Redis or blob round trip is added. A per-request key copies the caller's claims, so enriched claims make its Redis
record larger by the size of the added claims.

## Risks / Trade-offs

- With `continue`, users lose the access that comes only from the service's claims while it is down; with `reject`,
  they cannot log in. The operator chooses per provider.
- Each instance calls the service once per user per `cacheTtlMs`: with N instances, up to N calls per user per TTL.
- A change in the service's data reaches Core within `cacheTtlMs`.
- The union turns a token's string claim into an array when the service adds values to it; rules already match
  arrays.
- The service receives the caller's token. For an opaque-token provider that token is opaque, and the service cannot check it
  itself; Core has already checked it with the identity provider.

## Migration Plan

None: the block is opt-in; without it Core behaves as today.

## Code map

- `IdentityProvider.java:IdentityProvider` (constructor) - parse and check the `claimsEnrichment` block next to
  `rolePath`; refuse it with a `fn:` role path (`GetUserRoleFunctionFactory.java:getUserRoleFn` returns the function).
- `IdentityProvider.java:extractClaimsFromJwt`, `IdentityProvider.java:from(DecodedJWT)` - the JWT path; `from`
  becomes asynchronous (`compose`) so it can wait for the enricher.
- `IdentityProvider.java:extractClaimsFromUserInfo`, `IdentityProvider.java:from(String, JsonObject, Promise)` - the
  opaque-token path; enrich after the `200` answer, before `toExtractedClaims`.
- `IdentityProvider.java:toExtractedClaims`, `IdentityProvider.java:extractUserRoles`,
  `IdentityProvider.java:extractStringClaim`, `IdentityProvider.java:extractUserClaims` - read from the merged map.
- `IdentityProvider.java:evictExpiredJwks` - the sweep pattern for the enrichment cache.
- New `security/HttpClaimsEnricher.java` - the call (shared `HttpClient`, `RequestOptions`, timer reset, body cap),
  the merge rules and the per-user cache.
- `FutureUtil.java:shareLookup` - shared in-flight call, failure not kept.
- `AccessTokenValidator.java:extractClaims`, `AccessTokenValidator.java:extractClaimsFromUserInfo` - unchanged; the
  user info cache keeps the enriched claims per token.
- `Proxy.java:authorizeRequest` - a failed claims future becomes `401`; no change.
- `ExtractedClaims.java`, `UserInfoController.java:handle` - what `GET /v1/user/info` answers from the claims.
- Tests: `IdentityProviderTest` (merge rules, settings checks); a new `ClaimsEnrichmentApiTest` extending
  `ResourceBaseTest`, whose `validator` mock delegates `Bearer` headers to a real `AccessTokenValidator` built with
  `disableJwtVerification` and a `claimsEnrichment` endpoint on a `MockWebServer`.
