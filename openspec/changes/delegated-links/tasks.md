# Tasks

## 1. Declaration

- [ ] 1.1 `Router.resourceDependencies` and `ResourceDependency.delegate` (D2): the fields only, so that the fixtures
  of groups 2 and 5 load. A config file with a field the entity does not know fails to load, and every test class of
  that fixture with it.
- [ ] 1.2 `ConfigPostProcessorTest`: `routerEntryThatIsNotADelegatedLinkRejected` ("Entry that is not a delegated
  link", each of its cases), `routerLinkToATargetARouterMayNotLinkRejected` ("Target a router may not link"),
  `routerLinkToAnUnknownTargetAccepted` ("Unknown target accepted"), `proxyRouterWithLinksLoads` ("Links of a proxy
  router"), `routerLinkToARouterAccepted` (the config of "Link of a decision router to a router" loads).
  `RouterApiTest`, which covers `PUT /v1/routers/platform/`: `platformRouterKeepsItsDelegatedLinks` ("Platform
  router"). `AdminApplyApiTest`, without a scenario: a router manifest with an entry that is not a delegated link
  fails as a router manifest with another invalid field does.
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
  `approvalWithdrawnWhenOnlyLinksAreLeft` ("Requests removed while a link stays"),
  `userConsentDocumentLeavesTheLinksOut` ("User consent document").
- [ ] 1.5 The checks of a router's entries in `ConfigPostProcessor.validateRouterInvariants` (D10); the rules of an
  application's links by its bucket in `ResourceDependencyValidator` and its callers (D3, D10); one view of an
  application's entries without the links for `AdminConsentService`, `ConsentService`,
  `ResolveResourceDependenciesFn` and the `declaresDependencies` of `ApplicationService` and
  `ExternalServiceService` (D11).
- [ ] 1.6 Run `./gradlew checkstyleMain checkstyleTest` and `ConfigPostProcessorTest`, `ResourceDependencyApiTest`,
  `ResourceDependencyValidatorTest`, `ResourceDependencyConsentApiTest`, `ResolveResourceDependenciesFnTest` and the
  `RouterApiTest`, `AdminApplyApiTest` with `--tests`.

## 2. Fixtures of the router cases

- [ ] 2.1 `dial-config/router-decision.json`: routers `r-grant` (no `userRoles`, with delegated links), `r-hidden`
  (`userRoles: []`, with delegated links) and `r-default` (admits `default-user` only, a link to `hidden-model`),
  all serving chat completions, Responses and Messages, `r-grant` embeddings too; a link per hidden deployment and
  alias of this task, by url (`models/platform/<name>`, `applications/platform/<name>`, `aliases/platform/<name>`),
  a link of `r-grant` to `aliases/public/hidden-v1`, which a test stores, and one to `routers/platform/r-hidden`; aliases `front` and `front-both` over `r-hidden` and
  `plain-front` over `r-grant`; `hidden-model` (the three interfaces), `hidden-b`, `hidden-embed` (an embedding
  model), `hidden-alias`, `open-as-target` (no `userRoles`, over `hidden-model`), `closed-model`,
  `hidden-translated`, the application `relay-app` (no `userRoles`) and the alias `relay-alias` over it (admits
  `default-user` only);
  roles `default-user`, which has no limit for `hidden-model`, and `limited-user`, which has a `day` token limit
  for it; keys for a caller with `default-user`, with `limited-user` and with both. The names `tier` and `app` are taken there; `private-model` and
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
  the chain"), `linkedRouterNamedAsACandidateStillRefused` ("Link of a decision router to a router": `r-grant`
  answers `r-hidden`).
- [ ] 3.2 `RouterDecisionApiTest` for "Grant of a candidate in the per-request key": `grantedModelKeyHoldsTheGrant`
  ("Grant in the key of a granted model"), `grantedCandidateKeyNamesNoAlias` ("Granted candidate of a router behind
  an alias"), `interceptorOfGrantedCandidateCallsBack` ("Interceptor in front of a
  granted candidate"), `translatorOfGrantedCandidateCallsBack` ("Translator call back of a granted candidate"),
  `keyHandedOnByGrantedCandidateDoesNotCarryTheGrant` ("Key handed on by a granted candidate"),
  `fallbackCandidateKeyHoldsNoGrant` ("Fallback to a candidate the router does not grant"),
  `decideKeysHoldNoCandidateGrant` ("Decide request key holds no candidate's grant", the first key and a re-decide
  key; behind `front` the key still holds the grant of the router, so the case asserts the `403`, not a key
  without entries). `aliasOverRouterAfterGlobalInterceptor` keeps "No alias name past a router's decision".
- [ ] 3.3 `RouterDecisionApiTest` for "Limits of a granted candidate":
  `grantedModelTakesTheRolesOfTheAliasTheClientCalled` ("Roles of the alias the client called" and
  deployment-aliases "Chosen deployment the router grants"), `targetOfGrantedAliasTakesTheRolesOfTheAliasTheClientCalled`
  ("Target of a granted alias" and deployment-aliases "Alias name behind a delegated link"),
  `grantedCandidateOfRouterWithoutUserRolesTakesAllRoles` ("Router without userRoles called directly"),
  `grantedCandidateOfRouterWithUserRolesTakesItsRoles` ("Router with userRoles called directly"),
  `grantedAliasBehindAliasWithoutUserRolesTakesAllRoles` ("Alias without userRoles in front of the router"),
  `grantedModelBehindAliasWithoutUserRolesTakesAllRoles` ("Model behind an alias without userRoles"),
  `grantedCandidateTakesTheRolesOfTheAliasInFrontOfTheCallingApplication` ("Router called by an application behind
  an alias"), `grantedCandidateBehindAnAliasCalledByAnOpenApplicationTakesAllRoles` ("Alias called by an application
  the client called directly"). `chosenDeploymentTheCallerMayNotCallThroughAnAlias` keeps "Chosen deployment the
  caller may not call".
- [ ] 3.4 `ApiKeyDataTest`: a key minted for the origin or the interceptors of the deployment the pass was granted
  gets the grant and no alias name, a key of another deployment gets nothing, a decide request key gets no
  candidate's grant, and an alias pass that a router granted records its own name and mints no grant of the alias
  itself. `DeploymentServiceGrantTest`:
  `isGranted` by the pass's grant on a root request, which has no per-request key, and not for a candidate the
  router has no link to. `DeploymentServiceTest`: the calling alias is read by the key's entry alone, so a deployment
  the pass was granted has none while the key names the alias in front of the holder; the deployment the client
  called is looked up only when the roles found leave the caller none. `RateLimiterTest`: a granted deployment that
  admits none of the caller's roles takes their roles in the `userRoles` of the deployment the client called, and
  all of them when that deployment has no `userRoles`, is gone or is not named; an alias without `userRoles` as that
  deployment gives the roles of its target; a deployment that is not granted, and
  one that admits a role of the caller, keep today's rule; one whose key names an alias that is gone is checked by
  its own `userRoles` and then by the same fallback. `AliasServiceTest`: a granted alias passes the check made when
  its target is resolved by the pass's grant, and a key with `READ` on the alias's url does not open it.
- [ ] 3.5 The pass's grant, set for the current candidate when the router has a delegated link to it, in all four
  deciding controllers, and read by `DeploymentService.isGranted` (D4, D5, D10).
- [ ] 3.6 `AliasService.hasAccess` lets a granted alias through when its target is resolved, whatever the alias
  takes from its target, by the pass's grant only and never by a `READ` entry of the key (D5).
- [ ] 3.7 `ApiKeyData.initFromContext`: the grant in the key of the granted deployment's origin and interceptors
  (D7); the alias pass branch and the decide request keys unchanged in what they grant.
- [ ] 3.8 The roles of the limits of a granted deployment (D8): `DeploymentService.findCallingAlias` and
  `RouterDecisionFlow.aliasCalled` read the key's entry alone; the deployment the client called, found in
  `DeploymentService.findCallableDeployment` when the roles found leave the caller none; the fallback in
  `RateLimiter.getLimitByUser`.
- [ ] 3.9 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `ApiKeyDataTest`,
  `DeploymentServiceGrantTest`, `DeploymentServiceTest`, `RateLimiterTest`, `AliasApiTest`, `AliasInProcessApiTest`,
  `AliasServiceTest` with `--tests`.

## 4. Stored responses

- [ ] 4.1 `RouterDecisionApiTest` for "Stored response of a granted candidate":
  `storedResponseOfUngrantedCandidateReadBackAsBefore` ("Response of a candidate the router does not grant"),
  `storedResponseOfGrantedCandidateReadBack` ("Read back"), `storedResponseOfGrantedAliasReadBackThroughTheChain`
  ("Read back through the chain"), `storedResponseOfGrantedCandidateReadBackBehindGlobalInterceptor` ("Read back
  behind a global interceptor"), `backgroundResponseThroughTheChain` ("Background response through the chain":
  the job of every pass ends through Core's own poll, shown by the model's row and by the rows of `front`,
  `hidden-alias` and the router),
  `storedResponseOfGrantedCandidateBehindInterceptorsStaysClosed` ("Candidate behind its own interceptors"),
  `storedResponseOfCandidateNoLongerGranted` ("Candidate no longer granted": a router stored with
  `PUT /v1/routers/platform/`, then stored again without the link).
- [ ] 4.2 `ResponseItemController.loadMapping`: the grant by the router the response was created through (D9), for
  the caller's key and for the key of a background job's poll. The router counts as reached by the caller's roles on
  the stored name or, when that name is an alias and no config route has it, by a key Core issued to a pass of it.
  A key that only holds the router's grant does not count, so the check reads the caller's roles and never the
  key's entry. A link of the key's holder to the stored name joins in 5.5, with the case of 5.3
  that needs it (`router-app`). The lookup only adds the grant: a request it does not open is checked as today.
- [ ] 4.3 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `ResponsesApiTest`,
  `ResponseItemControllerTest` with `--tests`.

## 5. Grant at a holder's request

- [ ] 5.1 Fixture `dial-config/delegated-links.json`: config applications `linked-app` (admits `default-user` only;
  links to `hidden-model`, `hidden-alias`, `closed-model`, `hidden-int`, `limited-model`, `tier-front`,
  `tools-alias`, `r-linked`, `r-bare` and `hidden-app`), `router-app` (admits `default-user` only; a link to
  `r-linked` and to nothing else), `hidden-app` (`userRoles: []`, with a route), `plain-app` (no links),
  `guarded-app` (`interceptors: ["i1"]`, a link to
  `hidden-model`), `broken-app` (a link to `hidden-model` with `access: ["read", "write"]` and `required: true`) and `shared-name` (a
  link to `hidden-model`), with a route `shared-name`; the aliases `app-front` (admits `default-user` only),
  `app-both` (admits `default-user` and `limited-user`) and `app-open` (no `userRoles`) over `linked-app`,
  `tier-front` (`userRoles: []`) over `r-linked`, and `tools-alias` (type `toolset`, `userRoles: []`); the routers
  `r-proxy` in proxy mode, without `userRoles`, with a link to `hidden-model`, and in decision mode `r-open` (no
  `userRoles`, no links), `r-bare` (`userRoles: []`, no links) and `r-linked` (`userRoles: []`, links to
  `hidden-model` and `hidden-alias`, serving chat completions and Responses); `hidden-model` (chat completions,
  Responses and Messages), `hidden-alias` (`userRoles: []`), `closed-model`, `private-model`, `limited-model` (admits
  `limited-user` only), the toolset `tools`, which `tools-alias` targets, the interceptors `i1` and `i2` and
  `hidden-int` behind `i2`; roles `default-user`, which has no limit for these models, and `limited-user`, which
  has a `day` token limit for `hidden-model` and for `limited-model`; keys for a caller with `default-user` and
  for one with both roles. `hidden-model` declares `features.tokenizeEndpoint`.
- [ ] 5.2 New `DelegatedLinkApiTest` for "Call through a delegated link", each case calling Core with the key the
  application received, as `AliasApiTest.keyHandedOnByTheTargetDoesNotCarryTheLending` does:
  `applicationCallsAHiddenModel` ("Application calls a hidden model"), `applicationNamesTheModelInTheBody` ("Model
  named in the body"),
  `applicationSendsAFeatureRequestForALinkedDeployment` ("Feature request for a linked deployment"),
  `applicationCallsAHiddenAlias` ("Hidden alias"), `applicationCallsADeploymentClosedToPerRequestKeys` ("Deployment
  closed to per-request keys"), `deploymentWithoutALinkStillForbidden` ("Deployment without a link"),
  `candidateOfARouterTheApplicationCallsIsNotGranted` ("Candidate of a router the application calls"),
  `keyOfAnotherApplicationGetsNothing` ("Key of another application"), `keyHandedDownGetsNothing` ("Key handed
  down"), `holderBehindItsOwnInterceptor` ("Holder behind its own interceptor"),
  `routeWithTheNameOfAHolderSwitchesItsLinksOff` ("Route with the name of a holder"),
  `interceptorOfLinkedDeploymentCallsBack` ("Interceptor in front of the linked deployment"),
  `removedLinkStopsGranting` ("Link removed", on a platform application),
  `applicationReadsBackItsStoredResponse` ("Stored response read back by the application"),
  `requestsALinkDoesNotCoverStayForbidden` ("Requests a link does not cover"),
  `brokenLinkOfAConfigFileApplicationGrantsNothing` (resource-dependencies "Link of a config-file application that
  breaks the entry rules"). One more case without a scenario: an application called on its MCP endpoint calls a
  linked deployment with the key it received. For "Views of a linked deployment":
  `applicationAsksAboutALinkedDeployment` ("Request about a linked deployment"),
  `applicationReadsTheSingleItemEndpointsOfALinkedModel` ("Single-item endpoints of a linked model"),
  `applicationReadsTheSingleItemEndpointsOfOtherLinkedDeployments`
  ("Single-item endpoints of a linked application, router and alias"),
  `listingsDoNotShowALinkedDeployment` ("Listing does not show a linked deployment").
- [ ] 5.3 `DelegatedLinkApiTest` for router-deployment "Delegated links of a proxy router":
  `proxyRouterCallsAHiddenModel` ("Proxy router calls a hidden model"),
  `proxyRouterWithoutALinkStillForbidden` ("Proxy router calls a deployment it has no link to"). For
  resource-dependencies "Limits of a granted deployment": `linkedDeploymentTakesTheRolesOfTheHolderCalledDirectly`
  ("Holder with userRoles called directly"), `linkedDeploymentTakesAllRolesWhenTheHolderHasNoUserRoles` ("Holder
  without userRoles called directly"), `linkedDeploymentTakesTheRolesOfTheAliasTheClientCalled` ("Holder behind an
  alias"), `linkedDeploymentTakesTheRolesOfTheTargetOfAnAliasWithoutUserRoles` ("Holder behind an alias without
  userRoles"), `linkedDeploymentThatAdmitsTheCallerKeepsItsOwnLimits` ("Linked deployment that admits the caller"),
  `keyOfALinkedDeploymentNamesNoAlias` ("Key of a deployment called through a link"),
  `limitsViewOfALinkedDeploymentShowsTheLimitsOfACall` ("Limits view of a linked deployment"). For "Links to routers and
  aliases": `applicationCallsAnAliasOverARouterThroughItsLink` ("Alias over a router"),
  `applicationCallsARouterThroughItsLink` ("Router"), `linkedRouterDoesNotGrantByTheApplicationsLinks` ("Router that
  does not grant its candidate"), `linkToAToolsetAliasGrantsNothing` ("Toolset alias"). For router-deployment
  "Stored response of a granted candidate": `applicationReadsBackThroughItsLinkToAnAliasOverTheRouter` ("Read back by
  an application through its link to an alias over the router"), `applicationReadsBackThroughItsLinkToTheRouter`
  ("Read back by an application through its link to the router", with `router-app`, so that only the link to the
  router can open the response), `decideKeyDoesNotOpenAStoredResponse` ("Decide request key does not open a stored
  response": the router calls Core with the decide request's key, as `decideKeysHoldNoCandidateGrant` does). For
  "Background response behind a delegated
  link": `backgroundResponseThroughALinkToAHiddenAliasEndsAsUsual` ("Background response through a link to a hidden
  alias"), `backgroundResponseThroughALinkToAnAliasOverARouterEndsAsUsual` ("Background response through a link to
  an alias over a router"), `storedResponseOfAHiddenAliasStaysClosedToAnotherKey` ("Stored response of a hidden
  alias asked for with another key"), `backgroundResponseEndsWhenTheAliasStopsAdmittingTheCaller` ("Alias that
  stops admitting the caller while the job runs", the alias stored through the API in the test); each background
  case compares the rows with those of the same request through an alias the caller may call.
- [ ] 5.4 `DeploymentServiceGrantTest`: the pass's grant by the links of the key's holder for an application and a
  proxy router, a link to a router included, and not for a router in decision mode, a holder that is gone, a holder
  whose name a route has, a key without a holder, an entry that breaks the link rules, or a pass that has a
  decision; and not on a lookup outside D6 (an application's routes, its MCP resources).
  `ApiKeyDataTest`: the decide request key of a router that a holder's link granted holds the router's grant and no
  candidate's. `ConfigPostProcessorTest.routeWithTheNameOfAHolderIsWarnedAbout`: a config route with the name of an
  application or a router that holds a link logs one warning, and a route with the name of a deployment without
  links logs none.
- [ ] 5.5 The pass's grant by the links of the deployment the key was issued to (D6): set in
  `DeploymentService.findCallableDeployment` and for the views (`DeploymentController.getDeploymentInfo`,
  `LimitController`, and the single-item endpoints `ModelController.getModel`,
  `DeploymentController.getDeployment`, `AnthropicModelController.getModel`, `RouterController.getRouter` and
  `ApplicationController.getApplication`, each for a deployment and for an alias; `AliasService.toView` for a
  granted alias), not inside `DeploymentService.findDeployment` and not for `McpProxyController`; in
  `ResponseItemController.loadMapping` the
  holder's link to the stored name (D9) and the grant of the alias whose pass the request's key was issued to
  (D12); the limits lookup of D8 for `LimitController`. `DeploymentServiceGrantTest`: the D12 grant for an alias
  the key names as its holder, and not for a model or an application so named, a name a config route has, or a
  mapping of another deployment. `ResponseItemControllerTest`: the third case of D9 does not hold for a stored
  name that a config route also has. The warning for a config route with the name of a holder, at the end of
  `ConfigPostProcessor.processSemantic` (D6).
- [ ] 5.6 Run `./gradlew checkstyleMain checkstyleTest` and `DelegatedLinkApiTest`, `DeploymentServiceGrantTest`,
  `ApiKeyDataTest`, `RouterDecisionApiTest`, `AliasApiTest`, `PerRequestPermissionsApiTest`,
  `ResponseItemControllerTest`, `LimitApiTest`, `DeploymentApiTest`, `RouterApiTest`, `ConfigPostProcessorTest` with
  `--tests`.

## 6. Docs

- [ ] 6.1 `docs/dynamic-settings/routers.md`: the delegated links of a router with an example entry, what a granted
  candidate skips, the two modes, the trust in the router's choice with the note on `defaultHeaders`, applications
  that call the router by their own link, the limits, stored responses, consent, the upgrade order.
- [ ] 6.2 `docs/dynamic-settings/applications.md`: a delegated link next to the other entries of
  `resource_dependencies`, which applications may hold one, what it may target, a router included, that it needs no
  approval, and that the key the application receives acts for it. `docs/dynamic-settings/aliases.md`: an alias
  behind a delegated link, and the limits of a target the caller holds no role for.
  `docs/dynamic-settings/admin_consent_api.md`: an approval lists the entries that are not delegated links, an
  application with links only is answered `400`, and adding or removing a link needs no new approval.
- [ ] 6.3 Run `./gradlew checkstyleMain checkstyleTest`.
