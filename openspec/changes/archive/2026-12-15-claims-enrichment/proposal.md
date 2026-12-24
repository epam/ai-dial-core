# Proposal

## Why

A deployment can keep part of a user's access data outside its identity provider, for example org-unit groups in a
database. Today the only way to bring such claims into Core is to point `userInfoEndpoint` at a custom service, which
turns off Core's own JWT check, makes that service the only validator, replaces every claim with its answer, and works
only when it is the sole identity provider.

## What Changes

- An identity provider can have an optional `claimsEnrichment` block of `type: "http"`. After Core has accepted the
  token and read its claims, as today, it sends `GET {endpoint}` with the caller's `Authorization` header to the
  enrichment service and merges the claims it answers into the token's claims.
- Merge: only claims listed in `allowedClaims` (default `["groups"]`) are taken; claims that identify or bill the user
  (`sub`, `iss`, `aud`, `exp`, `iat`, `nbf`, `azp`, `scp`, `scope` and the claims behind the provider's `userIdPath`, `userEmailPath`,
  `userDisplayName`, `costObjectPath` and `loggingKey`) are never taken; values must be strings or arrays of strings;
  a string the token already has is kept; arrays are unioned. Roles (`rolePath`) and the claims rules and org-unit
  role assignments match are read from the merged claims.
- Failure: a `401` from the service rejects the request with `401`. Any other failure (other status, invalid or
  oversized body, timeout) continues with the token's claims and logs a warning, unless `onFailure` is `reject`.
- Cache: a successful answer is kept per user id, in memory on each Core instance, for `cacheTtlMs`; concurrent
  requests of one user share one call; failures are not kept.
- Works for both kinds of provider: JWT providers after the signature check, opaque-token providers (`userInfoEndpoint`)
  after the userinfo endpoint accepts the token.
- Start-up refuses an invalid block: unknown `type`, missing `endpoint`, or the block together with a `fn:` `rolePath`.
- Without the block nothing changes.

Out of scope: moving `fn:getGoogleWorkspaceGroups` behind the enrichment hook (a later change that depends on this
one); enrichment of API-key and per-request-key callers; a cache shared between Core instances; metrics for
enrichment calls.

## Capabilities

### New Capabilities

- `identity-providers`: how Core resolves a caller with a token through the configured identity providers. No
  capability states it yet; this change adds the claims enrichment requirements only.

### Modified Capabilities

None. `user-info` already answers `roles` and `userClaims` from the resolved claims, so it shows the merged ones
without a requirement change.

## Impact

- Motivation: issue #2511, giving groups kept outside the identity provider to Core while keeping Core's token check.
  Covers the HTTP enrichment hook; leaves out the Google migration.
- `server`: `IdentityProvider`, `AccessTokenValidator`, a new enricher class in `security`, tests in
  `IdentityProviderTest` and a new full-stack API test.
- Docs: `README.md` (identity provider settings), new `docs/claims-enrichment.md` (the contract a service implements),
  `sample/aidial.settings.json` (an example).
