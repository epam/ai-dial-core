## What shipped

An identity provider can have a `claimsEnrichment` block of `type: "http"`. After Core accepts the token, by JWT or by
`userInfoEndpoint`, it sends `GET {endpoint}` with the caller's token and merges the allowed claims of the answer
(default `groups`) into the token's claims before roles, identity and claims are read. Identity, billing and grant
claims (`sub`, `iss`, `aud`, `exp`, `iat`, `nbf`, `azp`, `scp`, `scope` and the provider's identity paths) are never
taken. A `401` from the service rejects the request; other failures continue with the token's claims unless
`onFailure` is `reject`. Answers are kept per user id on each instance for `cacheTtlMs`. Start-up refuses an invalid
block and a block next to a `fn:` role path. Docs: `docs/claims-enrichment.md`, a README settings row and an example
on the Azure provider in `sample/aidial.settings.json`.

## Verification

- `ClaimsEnrichmentApiTest` covers every scenario of the spec delta, plus an answer over 64 KiB. With the hook turned
  off, the tests that expect enriched claims, a `401` or a call count fail; the tests that expect the token's claims
  only pass either way.
- `HttpClaimsEnricherTest` covers the settings checks (endpoint, `type`, `onFailure`, `allowedClaims`, `timeoutMs`,
  `cacheTtlMs`), the uncached caller without a user id, the reserved names, a token value of another type and a
  non-JSON answer. `IdentityProviderTest` covers the `fn:` role path refusal and a provider without the block.
- `./gradlew checkstyleMain checkstyleTest` and `:server:test` for `ClaimsEnrichmentApiTest`, `security.*` and
  `UserInfoApiTest`: pass.

## Drift from design.md

- `scp` and `scope` joined the reserved names, and D4 says why `azp` is reserved (the `app_identity` check).
- The merge rule for existing claims now also covers a token array with a service string (added to the union) and a
  token value of another type (kept); the spec delta states both.

## Not done

- Moving `fn:getGoogleWorkspaceGroups` behind the hook is a later change.
- Concurrent requests of one user share one call made with the first request's token, so a `401` for that token
  rejects all of them; the failure is not kept. A reviewer should confirm this is acceptable.
