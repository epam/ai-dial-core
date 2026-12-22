# Proposal

## Why

Google Workspace groups reach Core through `rolePath: "fn:getGoogleWorkspaceGroups"`, a second, private way to add
access data next to the claims enrichment hook. The groups become roles only: rules and org-unit role assignments that
match claims never see them, and a Google provider cannot use the enrichment block at all.

## What Changes

- A second enricher type, `claimsEnrichment.type: "googleWorkspaceGroups"`. After the opaque-token provider's
  userinfo endpoint accepts the token, Core asks Google Cloud Identity for the user's direct groups with the caller's
  token and the `email` claim, as today, and adds the group ids to the claim named by `claim` (default `groups`). The
  claim is merged like any enriched claim, so `rolePath`, rules and org-unit role assignments read it.
- Its settings: `claim`, `timeoutMs`, `cacheTtlMs` and `onFailure`, with the defaults of the `http` type, and an
  optional `endpoint`, the Cloud Identity base URL (default `https://content-cloudidentity.googleapis.com`, today's
  host), for a proxy and for tests; `allowedClaims` does not apply. A `claim` that is a reserved name is refused at
  start.
- `rolePath: "fn:getGoogleWorkspaceGroups"` becomes an alias for `rolePath: "groups"` plus that enricher with
  `onFailure: "reject"` and `timeoutMs: 10000`, so an existing Google configuration keeps its roles and still fails the
  login when the groups call fails.
- A provider with `fn:getGoogleWorkspaceGroups` and a `claimsEnrichment` block is still refused at start: a provider
  has one enricher.
- Visible difference for existing Google deployments: the groups now also appear in the caller's claims
  (`userClaims` of `GET /v1/user/info`), and a successful groups answer is kept per user for `cacheTtlMs`.

Out of scope: several enrichers on one provider; paging through more than one page of Cloud Identity groups and
encoding the email in the query (both as today).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `identity-providers`: adds the `googleWorkspaceGroups` enricher and the `fn:` alias, and changes the start-up check
  that refused every `fn:` role path together with enrichment.

## Impact

- Motivation: the claims enrichment design doc (Claude Doc "Claims enrichment for identity providers", section "JWT
  and opaque-token providers"), which plans this enricher and the alias. Depends on change `claims-enrichment`
  (stacked PR on `feat/claims-enrichment`).
- `server`: the enricher in `security` gets a second source; `GetUserRoleFn` and `GetUserRoleFunctionFactory` go
  away, so `IdentityProvider` and `AccessTokenValidator` lose the factory; tests in `IdentityProviderTest`,
  `GetUserRoleFunctionFactoryTest` (moved) and `ClaimsEnrichmentApiTest`.
- Docs: `docs/claims-enrichment.md`, `README.md` (`rolePath` and `claimsEnrichment` rows).
