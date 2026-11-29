# Tasks

## 1. Declaration

- [ ] 1.1 `ConfigPostProcessorTest`: `routerGrantsBlankEntryRejected` ("Blank entry rejected"),
  `routerGrantsWithoutDecisionModeRejected` ("Grants without decision mode rejected").
- [ ] 1.2 `Router.Decision.grants` (D1); `ConfigPostProcessor.validateDecision` rejects a blank entry (D7).
- [ ] 1.3 Run `./gradlew checkstyleMain checkstyleTest` and `ConfigPostProcessorTest` with `--tests`.

## 2. Tests of the grant (they fail until groups 3 and 4)

- [ ] 2.1 Fixture `dial-config/router-decision.json`: routers `r-grant` (`grants`) and `r-hidden` (`userRoles: []`,
  `grants`); aliases `front` and `front-both` over `r-hidden` and `plain-front` over `r-grant`; `hidden-model`,
  `hidden-b`, `hidden-alias`, `closed-model`, `hidden-translated` and the application `app`; roles `default-user` and
  `limited-user` with a `day` token limit for `hidden-model`. The name `tier` is taken there by an alias over `r-tier`.
  `dial-config/router-decision-interceptors.json`: `hidden-int` behind `i2` and a router that grants it.
- [ ] 2.2 `RouterDecisionApiTest` for "Granted candidates": `grantedHiddenModelServed` ("Hidden model served"),
  `candidateOutsideGrantsStillForbidden` ("Candidate the router does not grant"), `grantedHiddenAliasServesItsTarget`
  ("Hidden alias over a hidden model"), `onlyTheFirstNameOfTheChainIsOpen` ("Only the first name of a chain is open"),
  `grantedCandidateClosedToPerRequestKeysServed` ("Candidate closed to per-request keys"),
  `steeredChoiceInsideGrantsServed` ("Choice the caller steered"), `tokenCountThroughTheChain` ("Token count through
  the chain"), `resourceNamedInGrantsStillForbidden` ("Resource named in grants").
- [ ] 2.3 `RouterDecisionApiTest` for "Grant of a candidate in the per-request key": `grantedModelKeyHoldsTheGrant`
  ("Grant in the key of a granted model"), `interceptorOfGrantedCandidateCallsBack` ("Interceptor in front of a
  granted candidate"), `translatorOfGrantedCandidateCallsBack` ("Translator call back of a granted candidate"),
  `keyHandedOnByGrantedCandidateDoesNotCarryTheGrant` ("Key handed on by a granted candidate"),
  `decideKeyHoldsNoGrant` ("Decide request key holds no grant"). `aliasOverRouterAfterGlobalInterceptor` keeps "No
  alias name past a router's decision".
- [ ] 2.4 `RouterDecisionApiTest` for "Limits of a granted candidate": `grantedModelTakesTheLimitsOfTheCallingAlias`
  ("Roles of the alias in front of the router" and deployment-aliases "Chosen deployment the router grants"),
  `grantedAliasPassesTheCallingAliasOn` ("Roles passed on by a granted alias" and deployment-aliases "Alias name past
  a granted candidate"), `grantedCandidateOfRouterCalledDirectly` ("Router called directly"),
  `grantedAliasBehindAliasWithoutUserRolesKeepsItsName` ("Alias without userRoles in front of the router").
  `chosenDeploymentTheCallerMayNotCallThroughAnAlias` keeps "Chosen deployment the caller may not call".
- [ ] 2.5 `RouterDecisionApiTest` for "Stored response of a granted candidate":
  `storedResponseOfGrantedCandidateReadBack` ("Read back"), `storedResponseOfGrantedAliasReadBackThroughTheChain`
  ("Read back through the chain"), `backgroundResponseThroughTheChain` ("Background response through the chain"),
  `storedResponseOfCandidateNoLongerGranted` ("Candidate no longer granted"),
  `storedResponseOfGrantedCandidateBehindInterceptorsStaysClosed` ("Candidate behind its own interceptors").
- [ ] 2.6 `ApiKeyDataTest`: a key minted with a decision set gets the grant only for a granted candidate, an alias
  pass that a router granted records the calling alias's name only when that alias has `userRoles`, and a decide
  request key gets nothing. `DeploymentServiceGrantTest`: `isGranted` by the pass's grant on a root request, which
  has no per-request key. `DeploymentServiceTest`: the calling alias of a granted candidate is the decision's, not
  the incoming key's (an application reached through one alias calls the router).
- [ ] 2.7 Run `./gradlew checkstyleMain checkstyleTest`.

## 3. Grant in the deciding pass

- [ ] 3.1 The pass's grant, set for the current candidate and read by `DeploymentService.isGranted` (D2, D3).
- [ ] 3.2 `AliasService.hasAccess` lets a granted alias through when its target is resolved (D3).
- [ ] 3.3 `ApiKeyData.initFromContext`: the grant in the key of a granted candidate and of its interceptors (D4); the
  alias pass branch and the decide request key unchanged in what they grant.
- [ ] 3.4 The calling alias of a granted candidate: `DeploymentService.findCallingAlias` and the `aliasName` of the
  keys of 3.3 and of a granted alias's target (D5).
- [ ] 3.5 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest`, `ApiKeyDataTest`,
  `DeploymentServiceGrantTest`, `DeploymentServiceTest`, `AliasApiTest`, `AliasInProcessApiTest`, `AliasServiceTest`
  with `--tests`.

## 4. Stored responses

- [ ] 4.1 `ResponseItemController.loadMapping`: the grant by the router the response was created through (D6).
- [ ] 4.2 Run `./gradlew checkstyleMain checkstyleTest` and `RouterDecisionApiTest` with `--tests`.

## 5. Docs

- [ ] 5.1 `docs/dynamic-settings/routers.md`: `decision.grants`, what a granted candidate skips, the trust in the
  router's choice with the note on `defaultHeaders`, applications that call the router, the limits, stored responses,
  consent, the upgrade order. `docs/open_api_core.yaml`: the field.
- [ ] 5.2 `docs/dynamic-settings/aliases.md`: an alias as a granted candidate and the limits behind another alias.
- [ ] 5.3 Run `./gradlew checkstyleMain checkstyleTest`.
