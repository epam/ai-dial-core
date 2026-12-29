## What shipped

`claimsEnrichment` gets a second type, `googleWorkspaceGroups`: after the token is accepted, Core sends the Cloud
Identity `searchDirectGroups` request for the caller's `email` with the caller's token and puts the group ids under
`claim` (default `groups`), merged by the rules of change `claims-enrichment`. A caller without `email` fails without
a request. For a provider with `userInfoEndpoint`, `rolePath: "fn:getGoogleWorkspaceGroups"` is now an alias for
`rolePath: "groups"` plus this type with `onFailure: "reject"` and `timeoutMs: 10000`; a JWT provider reads the string
as a claim path, as before. `HttpClaimsEnricher` is renamed `ClaimsEnricher`; `GetUserRoleFn` and
`GetUserRoleFunctionFactory` are deleted. Docs: a "Google Workspace groups" section in `docs/claims-enrichment.md` and
the README `rolePath` and `claimsEnrichment` rows.

## Verification

- `ClaimsEnrichmentApiTest`: groups added, no memberships, groups failure with `continue`, caller without email. All
  four fail on the parent branch (the type is refused there) and pass here.
- `IdentityProviderTest`: the alias (Cloud Identity host, query, `Authorization`, roles and `groups` claim), the alias
  with a failed groups call, a JWT provider with the `fn:` string (no call, as before), and the string and array `fn:`
  + block refusals.
- `ClaimsEnricherTest` (the unit test of change `claims-enrichment`, renamed with the class): the Google request, the
  parsing of `memberships[].groupKey.id` (items without `groupKey` or `id` skipped), no memberships, a caller without
  email, the blank or reserved `claim` and endpoint refusals of the Google type.
- `./gradlew checkstyleMain checkstyleTest` and `:server:test` for `ClaimsEnricherTest` (29), `IdentityProviderTest`
  (55), `ClaimsEnrichmentApiTest` (25), `UserInfoApiTest` (5): pass.

## Drift from design.md

- The alias applies only to providers with `userInfoEndpoint`. The role function never ran for JWT providers, so a JWT
  provider with the `fn:` string keeps reading it as a claim path and makes no Cloud Identity call; the spec delta has
  a scenario for it.
- The start-up check of `endpoint` (an `http` or `https` URL with a host) applies to both types. A request URL that cannot be built fails like any other enrichment
  failure.
- The `fn:` + block refusal checks every entry of an array `rolePath`, as before the change.

## Not done

- Several enrichers on one provider, paging through Cloud Identity groups, URL-encoding of the email (as before).
- With the alias, a provider whose `userDisplayName`, `costObjectPath` or `loggingKey` starts with `groups` fails to
  start, because the alias's claim is then a reserved name.
- The endpoint check accepts unusual hosts such as `http://*/x`; such an endpoint fails at call time through
  `onFailure`.
