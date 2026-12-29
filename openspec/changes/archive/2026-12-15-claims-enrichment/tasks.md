# Tasks

Spec scenarios (`identity-providers`), in `ClaimsEnrichmentApiTest` unless named otherwise:
"JWT caller of a provider with enrichment": `testSendsCallerAuthorization`. "Provider without enrichment":
`testProviderWithoutEnrichment`. "Default allowlist": `testDefaultAllowlist`. "Listed claim": `testListedClaim`.
"Email the token lacks": `testEmailNeverTaken`. "User id": `testUserIdNeverTaken`. "Union of arrays":
`testUnionOfArrays`. "Token string and service array": `testTokenStringAndServiceArray`. "Token string kept":
`testTokenStringKept`. "Value of another type": `testValueOfAnotherTypeDropped`. "Roles from both sources":
`testRolesFromBothSources`. "No content": `testNoContent`. "Service answers 401": `testServiceRejectsToken`.
"Service error, continue": `testServiceErrorContinue`. "Timeout, continue": `testTimeoutContinue` (and an answer over 64 KiB: `testOversizedAnswerContinue`). "Service error,
reject": `testServiceErrorReject`. "Second request within the TTL": `testSecondRequestWithinTtl`. "Request after the
TTL": `testRequestAfterTtl`. "Failure not kept": `testFailureNotKept`. "Opaque token": `testOpaqueTokenEnriched`.
"Missing endpoint": `IdentityProviderTest.testEnrichmentWithoutEndpointRefused`. "Function role path":
`IdentityProviderTest.testEnrichmentWithFunctionRolePathRefused`.

## 1. Enrichment settings and merge

- [x] 1.1 Tests first, in `IdentityProviderTest`: the two start-up scenarios above, plus an unknown `type` and an
  unknown `onFailure` (all expect `IllegalArgumentException` from the constructor naming the setting), and a provider
  without the block that builds as today.
- [x] 1.2 New `security/HttpClaimsEnricher.java` (design D1, D3, D4, D5, D7): settings (`endpoint`, `allowedClaims`
  default `["groups"]`, `timeoutMs` default 2000, `cacheTtlMs` default 60000, `onFailure` default `continue`), the
  `GET` with the caller's `Authorization` on the shared `HttpClient`, the timer reset, the 64 KiB body cap, the
  status handling (`200` object, `204`, `401`, other), the merge rules with the reserved names the provider passes in,
  and the per-user cache through `FutureUtil.shareLookup` with an expiry check on lookup and a periodic sweep.
- [x] 1.3 `IdentityProvider.java` constructor: read the block, check it (design D6), build the enricher, and compute
  the reserved names from the first segments of `userIdPath`, `userEmailPath`, `userDisplayName`, `costObjectPath` and
  `loggingKey` plus the standard token claims.
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest` and
  `./gradlew :server:test --tests "com.epam.aidial.core.server.security.IdentityProviderTest"`.

## 2. Hook for JWT and opaque-token providers

- [x] 2.1 Tests first: new `ClaimsEnrichmentApiTest` extending `ResourceBaseTest`. Its `validator` mock delegates
  `Bearer` headers to a real `AccessTokenValidator` built from settings with `disableJwtVerification: true` (tokens
  signed with `Algorithm.none()`) or `userInfoEndpoint`, and a `claimsEnrichment` endpoint on a `MockWebServer`; each
  test asserts `GET /v1/user/info` (`roles`, `userId`, `userClaims`) or the status, and the service's request count and
  `Authorization` header. `testEmailNeverTaken` also asserts `ExtractedClaims.userEmail()` from the real validator is
  null. The TTL tests use `cacheTtlMs: 300` and wait past it. Verify the enrichment tests fail before 2.2.
- [x] 2.2 `IdentityProvider.java:from(DecodedJWT)` and `IdentityProvider.java:from(String, JsonObject, Promise)`: call
  the enricher with the base claims map and the caller's token, then read roles, identity and claims from the merged
  map (design D2); `extractClaimsFromJwt` composes instead of maps.
- [x] 2.3 Existing tests stay green: `IdentityProviderTest`, `AccessTokenValidatorTest`,
  `AccessTokenValidatorProxyTest`, `GetUserRoleFunctionFactoryTest`, `UserInfoApiTest`.
- [x] 2.4 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
  "com.epam.aidial.core.server.ClaimsEnrichmentApiTest" --tests "com.epam.aidial.core.server.security.*"
  --tests "com.epam.aidial.core.server.UserInfoApiTest"`.

## 3. Docs

- [x] 3.1 New `docs/claims-enrichment.md`: the contract an enrichment service implements (request, answer, status
  codes, allowed and reserved claims, value types, merge, caching, failure), for the operator and the service author.
- [x] 3.2 `README.md` identity provider settings: rows for `identityProviders.*.claimsEnrichment` and its fields with
  their defaults, linking the new doc.
- [x] 3.3 `sample/aidial.settings.json`: a `claimsEnrichment` block on the Azure provider example, if one exists;
  otherwise only the README example.
- [x] 3.4 Check the docs against the spec delta, then
  `npx -y @fission-ai/openspec@1.14.3 validate claims-enrichment --strict`.
