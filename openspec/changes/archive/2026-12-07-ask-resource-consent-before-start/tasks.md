# Tasks

Scenarios kept word for word in a MODIFIED requirement keep their existing tests; each group lists the new and changed
ones.

## 1. Asked before the start

- [x] 1.1 Tests first, in a new `ResourceConsentBeforeStartApiTest`: `testRequiredStarOfTheCalledApplication`,
  `testCallAfterTheConsent`, `testRequiredStarOfDeclaredDependency`, `testDependencyAfterTheConsent`,
  `testRootAndDependencyTogether`, `testAnotherRequiredEntryFails`, `testServingApplicationFailsOtherwise`,
  `testOptionalOrApprovedStarOfDependency`,
  `testComponentTheChainDoesNotDeclare` ("Consent asked before the start"); `testThroughAnAlias`,
  `testBehindAnInterceptor`, `testRouterCandidate`, `testApiKey` ("The user's own call"); `testDependencyTheUserMayNotCall`,
  `testDependencyWithAnotherRequiredEntry`, `testRouterCandidateBehindTheRoutersLink`,
  `testMcpApplicationWithoutKeyForwarding`, `testTokenWithoutUserId`, `testMissingDependency` ("When a consent would
  fix the call"); `testMessages`, `testResponses`, `testMcp`, `testDeploymentRoute` ("The coded refusal");
  `testTokenWithoutUserIdAndCurrentUserEntry`.
- [x] 1.2 `UserResourceConsentApiTest.testRequiredStarWithoutCover` → a project API key on a public application ("Required
  star without cover").
- [x] 1.3 `ResolveResourceDependenciesFn`: on the user's own call (D5), walk the declared chain (skipping what the caller
  cannot see), collect the applications whose `required` star is not covered and a consent would fix (D2), and throw
  the coded refusal; compute the root's cover once. The chain check lives in `ConsentService`, which builds a cover for
  the status and the check in one place. Unit tests of the D5 rule for: a direct call, an alias target, the
  pass after interceptors, router → alias → interceptors, a decide request's key, an interceptor calling another
  deployment, a key an application minted, an API key, a token without a user id; behind global interceptors, a candidate
  on the router's pass, through an alias, with its own interceptor or as an alias, and a prefix that is not the router's chain.
- [x] 1.4 The coded refusal per route (D4): one exception carrying the ids; the OpenAI shape on chat completions (both
  paths), Responses and MCP; the Anthropic shape on Messages; `DeploymentPostController.handleRequestBody` and
  `McpProxyController.handleRequestBody` keep the exception's headers; audit lines `runtimeFail` / `denial` kept.
- [x] 1.5 Verify: `./gradlew checkstyleMain checkstyleTest` and `:server:test --tests` for the classes above,
  `UserResourceConsentApiTest`, `ResourceDependencyApiTest`, `ResourceDependencyConsentApiTest`, `DelegatedLinkApiTest`,
  `RouterDecisionApiTest`, and `com.epam.aidial.core.server.controller.*`, `com.epam.aidial.core.server.function.*`.

## 2. The chain in the consent document

- [x] 2.1 Tests first, in `ConsentApiTest`: `testChainResourceConsentStatus`, `testDependencyThroughAnAlias`,
  `testChainStatusLeavesOutAnApplicationTheCallerMayNotCall` ("The chain's resource consent status");
  `testDeletedDependency`, `testDependencyTheCallerCannotSee` (the document fails on them as before); in `UserResourceConsentApiTest`, `testRequiredEntryInTheStatus` ("Required entry in the status").
- [x] 2.2 `ConsentService.buildConsent`: the strict walk, failing on a missing or unseen dependency as before (D8); `dependencyResourceConsentStatus` keyed
  by the declared id, with `application` (D7); `ResourceConsentStatus.Entry.required`.
- [x] 2.3 Verify: checkstyle and `--tests` for `ConsentApiTest`, `UserResourceConsentApiTest`, `ConsentServiceTest`.

## 3. Measurement, docs, record and archive

- [x] 3.1 Count resource-service calls for a user's own call of an application with N declared dependencies, with and
  without `required` stars (Effect per request).
- [x] 3.2 Javadoc on `ReviewConsentResponse.dependencyResourceConsentStatus` (key, value) and `ResourceConsentStatus.Entry.required`;
  regenerate `docs/open_api_core.yaml`; `docs/error_codes.md` (403 `resource_consent_required`, its shapes and
  `applications`); `docs/dynamic-settings/applications.md` (when Core asks before the start, when it gives the plain
  `403` and why, and what a client does with `applications`).
- [x] 3.3 `review.md`; archive; `validate --specs --strict`.

## 4. The star of an application without a list (review of #2454, D11)

- [x] 4.1 `ApiKeyData.pendingStar`; the resolver reads no consent for an application without a list.
- [x] 4.2 `AccessService`: the filter of resources the star could add to; the pending star from the record, the creation
  time, the current list and the call right (`UserResourceConsentService`); the star not asked once the needed or all
  its rights are held; `resource_dependency_star_use`.
- [x] 4.3 Toolset guard and subscription check off the event loop for a pending star.
- [x] 4.4 Spec ("The star of an application without a list" and the requirements it qualifies), docs, tests.
