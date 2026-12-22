# Tasks

Spec scenarios (`identity-providers`), in `ClaimsEnrichmentApiTest` unless named otherwise: "Groups added to the
claims": `testGoogleGroupsAdded`. "No memberships": `testGoogleNoMemberships`. "Groups failure, continue":
`testGoogleGroupsFailureContinue`. "Caller without email": `testGoogleCallerWithoutEmail`. "Roles as today":
`IdentityProviderTest.testFunctionRolePathAlias`. "Groups call fails":
`IdentityProviderTest.testFunctionRolePathGroupsFailure`. The alias always calls Google's host, which a full-stack test
cannot reach, so its two scenarios run against `IdentityProvider` with a mocked `HttpClient`; that a failed claims
future answers `401` is already covered by `ClaimsEnrichmentApiTest.testServiceErrorReject`. "Missing endpoint":
`IdentityProviderTest.testEnrichmentWithoutEndpointRefused` (exists). "Function role path":
`IdentityProviderTest.testEnrichmentWithFunctionRolePathRefused` (exists). "Reserved groups claim":
`IdentityProviderTest.testGoogleGroupsReservedClaimRefused`.

## 1. Enricher sources and the alias

- [x] 1.1 Tests first: `IdentityProviderTest.testGoogleGroupsReservedClaimRefused` and an unknown `type` still
  refused; `testExtractClaims_FromUserInfo_03` replaced by `testFunctionRolePathAlias` (a mocked `HttpClient` answers
  userinfo, then Cloud Identity; roles and the `groups` claim are the group ids, and the request goes to
  `https://content-cloudidentity.googleapis.com/...member_key_id=='u1@example.com'`) and
  `testFunctionRolePathGroupsFailure` (Cloud Identity answers `500`; the claims future fails); the
  `extractGroups` cases of `GetUserRoleFunctionFactoryTest` moved to the new source's test.
- [x] 1.2 Turn `HttpClaimsEnricher` into `ClaimsEnricher` with a `type` (design D1); add the Cloud Identity request with
  `endpoint` (default `https://content-cloudidentity.googleapis.com`), `claim` (default `groups`, refused when
  reserved) and the no-email failure (D5).
- [x] 1.3 `IdentityProvider` constructor: build the enricher by `type`, map `fn:getGoogleWorkspaceGroups` to
  `rolePath: "groups"` plus the enricher with `onFailure: "reject"` and `timeoutMs: 10000` (D2), keep the refusal of
  `fn:` with a block (D4); remove the `getUserRoleFn` branch in `from(String, JsonObject, Promise)`; delete
  `GetUserRoleFn`, `GetUserRoleFunctionFactory`, and the factory parameter in `IdentityProvider` and
  `AccessTokenValidator` and in the test constructor calls.
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.security.*"`.

## 2. Full-stack scenarios

- [x] 2.1 Tests first: the four `ClaimsEnrichmentApiTest` tests named above, with a `/v1/groups/` path on the
  existing `MockWebServer` and the block's `endpoint` set to the server's base URL. Each asserts `GET /v1/user/info`
  or the status, and the Cloud Identity request count, query and `Authorization` header.
- [x] 2.2 Existing tests stay green: `ClaimsEnrichmentApiTest`, `UserInfoApiTest`, `security.*`.
- [x] 2.3 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.ClaimsEnrichmentApiTest" --tests "com.epam.aidial.core.server.security.*" --tests
  "com.epam.aidial.core.server.UserInfoApiTest"`.

## 3. Docs

- [x] 3.1 `docs/claims-enrichment.md`: a section on the `googleWorkspaceGroups` type (request, settings, the alias and
  its values, the groups now in `userClaims`); remove the sentence that refuses every `fn:` role path with a block in
  favour of the one-enricher rule.
- [x] 3.2 `README.md`: the `rolePath` row names the `fn:getGoogleWorkspaceGroups` alias; the `claimsEnrichment` row
  lists the `googleWorkspaceGroups` type and its settings.
- [x] 3.3 Check the docs against the spec delta, then
  `npx -y @fission-ai/openspec@1.14.3 validate claims-enrichment-google --strict`.
