# Tasks

## 1. Declaration

- [ ] 1.1 `Router.resourceDependencies` and `ResourceDependency.delegate` (D1): the fields only, so that the fixtures
  of groups 2 and 5 load. A config file with a field the entity does not know fails to load, and every test class of
  that fixture with it.
- [ ] 1.2 `ConfigPostProcessorTest`: `routerEntryThatIsNotADelegatedLinkRejected` ("Entry that is not a delegated
  link", each of its cases), `routerLinkToATargetARouterMayNotLinkRejected` ("Target a router may not link"),
  `routerLinkToAnUnknownTargetAccepted` ("Unknown target accepted"), `proxyRouterWithLinksLoads` ("Links of a proxy
  router"). `RouterApiTest`, which covers `PUT /v1/routers/platform/`:
  `platformRouterKeepsItsDelegatedLinks` ("Platform router").
- [ ] 1.3 `ResourceDependencyApiTest`: `delegatedLinkInAPublicApplicationRefused` (resource-dependencies "Delegated
  link in an application of the public bucket"), `entryWithoutDelegateReadAsBefore` ("Entry without the field"),
  `platformApplicationKeepsItsDelegatedLink` ("Platform application"), `delegatedLinkInAUserApplicationRefused`
  ("Application of a user"), `platformApplicationLinkThatBreaksTheRulesRefused` ("Link that breaks the entry rules"),
  `requestAndLinkInOneSection` ("Request and link in one section"), `entryShapeWithDelegateStoredAndReturned`
  (MODIFIED "Resource dependencies in an application"). `ResolveResourceDependenciesFnTest`: a delegated link is
  not resolved as a request. `ResourceDependencyValidatorTest`: the rules by bucket, `required` on a link refused.
  `AdminApplyApiTest`: `applicationManifestWithABrokenLinkFails` ("Manifest with a link that breaks the entry
  rules").
- [ ] 1.4 `ResourceDependencyConsentApiTest`: `approvalNamesOnlyTheRequests` ("Approval of an application with a
  request and a link"), `applicationWithLinksOnlyNeedsNoApproval` ("Application with links only"),
  `approvalWithdrawnWhenOnlyLinksAreLeft` ("Requests removed while a link stays").
- [ ] 1.5 The checks of a router's entries in `ConfigPostProcessor.validateRouterInvariants` (D9); the rules of an
  application's links by its bucket in `ResourceDependencyValidator` and its callers (D2, D9); one view of an
  application's entries without the links for `AdminConsentService`, `ConsentService`,
  `ResolveResourceDependenciesFn` and the `declaresDependencies` of `ApplicationService` and
  `ExternalServiceService` (D10).
- [ ] 1.6 Run `./gradlew checkstyleMain checkstyleTest` and `ConfigPostProcessorTest`, `ResourceDependencyApiTest`,
  `ResourceDependencyValidatorTest`, `ResourceDependencyConsentApiTest`, `ResolveResourceDependenciesFnTest` and the
  `RouterApiTest`, `AdminApplyApiTest` with `--tests`.

## 2. Fixtures of the router cases

- [ ] 2.1 `dial-config/router-decision.json`: routers `r-grant` (open, with delegated links) and `r-hidden`
  (`userRoles: []`, with delegated links), both serving chat completions, Responses and Messages, `r-grant`
  embeddings too; a link per hidden deployment and alias of this task, by url (`models/platform/<name>`,
  `applications/platform/<name>`, `aliases/platform/<name>`); aliases `front` and `front-both` over `r-hidden` and
  `plain-front` over `r-grant`; `hidden-model` (the three interfaces), `hidden-b`, `hidden-embed` (an embedding
  model), `hidden-alias`, `open-as-target` (no `userRoles`, over `hidden-model`), `closed-model`,
  `hidden-translated`, the application `relay-app` and the alias `relay-alias` over it (admits `default-user` only);
  roles `default-user` and `limited-user` with a `day` token limit for `hidden-model`; keys for a caller with
  `default-user`, with `limited-user` and with both. The names `tier` and `app` are taken there; `private-model` and
  `gpt-4` exist.
- [ ] 2.2 `dial-config/router-decision-interceptors.json`: the interceptor `i2`, `hidden-int` behind it, a hidden
  model for the global interceptor case, and a router that grants both.
- [ ] 2.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest` with `--tests`: the existing cases
  pass with the new fixtures.

## 3. Grant in the deciding pass

- [ ] 3.1 `RouterDecisionApiTest` for "Granted candidates": `grantedHiddenModelServed` ("Hidden model served", on
  deployments POST), `grantedHiddenModelServedByTheBodyModel` ("Model named in the body"),
  `grantedEmbeddingModelServed` ("Embeddings"), `candidateWithoutALinkStillForbidden` ("Candidate the router does not
  grant"), `fallbackPastGrantedCandidateStillForbidden` ("Fallback past a granted candidate"),
  `grantedHiddenAliasServesItsTarget` ("Hidden alias over a hidden model"), `grantedStoredAliasServed` ("Stored
  alias", the alias stored through the API in the test), `grantedAliasWithoutUserRolesServed`
  ("Granted alias without userRoles"), `onlyTheFirstNameOfTheChainIsOpen` ("Only the first name of a chain is open"),
  `grantedCandidateClosedToPerRequestKeysServed` ("Candidate closed to per-request keys"),
  `steeredChoiceAmongTheLinksServed` ("Choice the caller steered"), `tokenCountThroughTheChain` ("Token count through
  the chain").
- [ ] 3.2 `RouterDecisionApiTest` for "Grant of a candidate in the per-request key": `grantedModelKeyHoldsTheGrant`
  ("Grant in the key of a granted model"), `interceptorOfGrantedCandidateCallsBack` ("Interceptor in front of a
  granted candidate"), `translatorOfGrantedCandidateCallsBack` ("Translator call back of a granted candidate"),
  `keyHandedOnByGrantedCandidateDoesNotCarryTheGrant` ("Key handed on by a granted candidate"),
  `fallbackCandidateKeyHoldsNoGrant` ("Fallback to a candidate the router does not grant"),
  `decideKeysHoldNoCandidateGrant` ("Decide request key holds no candidate's grant", the first key and a re-decide
  key; behind `front` the key still holds the grant of the router, so the case asserts the `403`, not a key
  without entries). `aliasOverRouterAfterGlobalInterceptor` keeps "No alias name past a router's decision".
- [ ] 3.3 `RouterDecisionApiTest` for "Limits of a granted candidate": `grantedModelTakesTheLimitsOfTheCallingAlias`
  ("Roles of the alias in front of the router" and deployment-aliases "Chosen deployment the router grants"),
  `grantedAliasPassesTheCallingAliasOn` ("Roles passed on by a granted alias" and deployment-aliases "Alias name past
  a granted candidate"), `grantedCandidateOfRouterCalledDirectlyTakesAllRoles` ("Router called directly"),
  `grantedAliasBehindAliasWithoutUserRolesTakesAllRoles` ("Alias without userRoles in front of the router"),
  `grantedModelBehindAliasWithoutUserRolesTakesAllRoles` ("Model behind an alias without userRoles"),
  `grantedCandidateOfRouterCalledByAnApplicationTakesAllRoles` ("Router called by an application behind an alias").
  `chosenDeploymentTheCallerMayNotCallThroughAnAlias` keeps "Chosen deployment the caller may not call".
- [ ] 3.4 `ApiKeyDataTest`: a key minted for the origin or the interceptors of the deployment the pass was granted
  gets the grant, a key of another deployment gets nothing, a decide request key gets no candidate's grant, and an
  alias pass that a router granted records the calling alias's name only when that alias has `userRoles`.
  `DeploymentServiceGrantTest`: `isGranted` by the pass's grant on a root request, which has no per-request key, and
  not for a candidate the router has no link to. `DeploymentServiceTest`: the calling alias of a granted candidate
  is the decision's, not the incoming key's (an application reached through one alias calls the router), and none
  when that alias has no `userRoles`. `RateLimiterTest`: a deployment granted with no alias named takes all the
  caller's roles; one whose key names an alias that is gone keeps its own `userRoles`.
- [ ] 3.5 The pass's grant, set for the current candidate when the router has a delegated link to it, in all four
  deciding controllers, and read by `DeploymentService.isGranted` (D3, D4, D9).
- [ ] 3.6 `AliasService.hasAccess` lets a granted alias through when its target is resolved, whatever the alias
  takes from its target (D4).
- [ ] 3.7 `ApiKeyData.initFromContext`: the grant in the key of the granted deployment's origin and interceptors
  (D6); the alias pass branch and the decide request keys unchanged in what they grant.
- [ ] 3.8 The calling alias of a granted candidate and the roles of its limits: `DeploymentService.findCallingAlias`,
  the `aliasName` of the keys of 3.7 and of a granted alias's target, `RateLimiter.getLimitByUser` (D7).
- [ ] 3.9 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `ApiKeyDataTest`,
  `DeploymentServiceGrantTest`, `DeploymentServiceTest`, `RateLimiterTest`, `AliasApiTest`, `AliasInProcessApiTest`,
  `AliasServiceTest` with `--tests`.

## 4. Stored responses

- [ ] 4.1 `RouterDecisionApiTest` for "Stored response of a granted candidate":
  `storedResponseOfUngrantedCandidateReadBackAsBefore` ("Response of a candidate the router does not grant"),
  `storedResponseOfGrantedCandidateReadBack` ("Read back"), `storedResponseOfGrantedAliasReadBackThroughTheChain`
  ("Read back through the chain"), `storedResponseOfGrantedCandidateReadBackBehindGlobalInterceptor` ("Read back
  behind a global interceptor"), `backgroundResponseThroughTheChain` ("Background response through the chain": the
  job ends through Core's own poll, shown by the usage in the model's row),
  `storedResponseOfGrantedCandidateBehindInterceptorsStaysClosed` ("Candidate behind its own interceptors"),
  `storedResponseOfCandidateNoLongerGranted` ("Candidate no longer granted": a router stored with
  `PUT /v1/routers/platform/`, then stored again without the link).
- [ ] 4.2 `ResponseItemController.loadMapping`: the grant by the router the response was created through (D8), for
  the caller's key and for the key of a background job's poll. The lookup only adds the grant: a request it does not
  open is checked as today.
- [ ] 4.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `ResponsesApiTest` with
  `--tests`.

## 5. Grant at a holder's request

- [ ] 5.1 Fixture `dial-config/delegated-links.json`: config applications `linked-app` (admits `default-user`, links
  to `hidden-model`, `hidden-alias`, `closed-model` and `hidden-int`), `plain-app` (no links), `guarded-app`
  (`interceptors: ["i1"]`, a link to `hidden-model`), `broken-app` (a link to `hidden-model` with
  `access: ["read", "write"]`) and `shared-name` (a link to `hidden-model`), with a route `shared-name`; the alias
  `app-front` (admits `default-user` only) and `app-open` (no `userRoles`) over `linked-app`, `tier-front`
  (`userRoles: []`) over `r-open` and `tools-alias` (type `toolset`, `userRoles: []`), both linked by `linked-app`;
  the routers `r-proxy` in proxy mode with a link to
  `hidden-model` and `r-open` in decision mode without links; `hidden-model` (chat completions, Responses and
  Messages), `hidden-alias`, `closed-model`, `private-model`, the interceptors `i1` and `i2` and `hidden-int` behind
  `i2`; roles `default-user` and `limited-user` with a `day` token limit for `hidden-model`.
- [ ] 5.2 New `DelegatedLinkApiTest` for "Call through a delegated link", each case calling Core with the key the
  application received, as `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheLending` does:
  `applicationCallsAHiddenModel` ("Application calls a hidden model"), `applicationNamesTheModelInTheBody` ("Model
  named in the body"), `applicationAsksAboutALinkedDeployment` ("Request about a linked deployment"),
  `applicationCallsAHiddenAlias` ("Hidden alias"), `applicationCallsADeploymentClosedToPerRequestKeys` ("Deployment
  closed to per-request keys"), `deploymentWithoutALinkStillForbidden` ("Deployment without a link"),
  `candidateOfARouterTheApplicationCallsIsNotGranted` ("Candidate of a router the application calls"),
  `keyOfAnotherApplicationGetsNothing` ("Key of another application"), `keyHandedDownGetsNothing` ("Key handed
  down"), `holderBehindItsOwnInterceptor` ("Holder behind its own interceptor"),
  `routeWithTheNameOfAHolderSwitchesItsLinksOff` ("Route with the name of a holder"),
  `interceptorOfLinkedDeploymentCallsBack` ("Interceptor in front of the linked deployment"),
  `removedLinkStopsGranting` ("Link removed", on a platform application),
  `applicationReadsBackItsStoredResponse` ("Stored response read back by the application"),
  `brokenLinkOfAConfigFileApplicationGrantsNothing` (resource-dependencies "Link of a config-file application that
  breaks the entry rules"). One more case without a scenario: an application called on its MCP endpoint calls a
  linked deployment with the key it received.
- [ ] 5.3 `DelegatedLinkApiTest` for router-deployment "Delegated links of a proxy router":
  `proxyRouterCallsAHiddenModel` ("Proxy router calls a hidden model"),
  `proxyRouterWithoutALinkStillForbidden` ("Proxy router calls a deployment it has no link to"). For "Limits of a
  deployment called through a delegated link": `linkedDeploymentTakesAllRolesWhenTheHolderIsCalledDirectly` ("Holder
  called directly"), `linkedDeploymentTakesTheRolesOfTheAliasInFrontOfTheHolder` ("Holder behind an alias"),
  `linkedDeploymentTakesAllRolesBehindAnAliasWithoutUserRoles` ("Holder behind an alias without userRoles"). For
  "Links to aliases": `linkToAnAliasOverARouterGrantsNothing` ("Alias over a router"),
  `linkToAToolsetAliasGrantsNothing` ("Toolset alias").
- [ ] 5.4 `DeploymentServiceGrantTest`: the pass's grant by the links of the key's holder for an application and a
  proxy router, and not for a router in decision mode, a holder that is gone, a holder whose name a route has, a key
  without a holder, an entry that breaks the link rules, or a pass that has a decision.
- [ ] 5.5 `DeploymentService.findDeployment`: the pass's grant by the links of the deployment the key was issued to
  (D5), with the calling alias of D7 for such a request.
- [ ] 5.6 Run `./gradlew checkstyleMain checkstyleTest` and `DelegatedLinkApiTest`, `DeploymentServiceGrantTest`,
  `RouterDecisionApiTest`, `AliasApiTest`, `PerRequestPermissionsApiTest` with `--tests`.

## 6. Docs

- [ ] 6.1 `docs/dynamic-settings/routers.md`: the delegated links of a router with an example entry, what a granted
  candidate skips, the two modes, the trust in the router's choice with the note on `defaultHeaders`, applications
  that call the router, the limits, stored responses, consent, the upgrade order.
- [ ] 6.2 `docs/dynamic-settings/applications.md`: a delegated link next to the other entries of
  `resource_dependencies`, which applications may hold one, that it needs no approval, and that the key the
  application receives acts for it. `docs/dynamic-settings/aliases.md`: an alias behind a delegated link and the
  limits behind another alias.
- [ ] 6.3 Run `./gradlew checkstyleMain checkstyleTest`.
