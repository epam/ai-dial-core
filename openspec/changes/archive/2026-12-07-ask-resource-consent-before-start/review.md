# Review

## What shipped

- On the user's own call (direct, through an alias, behind interceptors, a router's candidate), a `required` star of
  the serving application or of an application it declares in `dependencies` at any depth that no approval or consent
  covers, and that a consent of the user would fix, is refused before the start with `403` `resource_consent_required`
  in the route's error shape, listing in `applications` the ids to post consents to. Every other `required` refusal
  keeps the plain `403`; a `required` failure of the serving application that a consent would not fix comes first.
- The user's own call is told from the request and the key's own fields (`executionPath`, `aliasName`,
  `interceptors`/`interceptorIndex`, `initialDeployment`/`initialDeploymentApi`), with no new stored field.
- One walk of the declared chain (`DependencyChainWalker`) for the check and the consent document; the check skips a
  dependency that is gone or that the caller cannot see, the document fails on it as before (review of #2454).
- The consent document carries `dependencyResourceConsentStatus` (keyed by the id to post to, with `application`) and
  `required: true` on status entries.
- `/openai/deployments/{id}/…` and MCP keep the refusal's `Content-Type`.
- A token without a user id or project no longer fails resolution with `500`: a `{current-user}` target resolves to
  nothing for it.
- Docs: `docs/error_codes.md`, `docs/dynamic-settings/applications.md` ("Asking before the start"); `docs/open_api_core.yaml`
  regenerated.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for `ResourceConsentBeforeStartApiTest`, `UserResourceConsentApiTest`, `ConsentApiTest`,
  `ResourceDependency*ApiTest`, `DelegatedLinkApiTest`, `RouterDecisionApiTest`, `ResourceStarApiTest`, `Alias*ApiTest`,
  `CustomApplicationApiTest`, `ApplicationDeploymentApiTest`, and `com.epam.aidial.core.server.controller.*`,
  `function.*`, `service.*`: pass.
- Mutation checks: the user's-own-call rule, the serving application failing first, the chain walk, a decide request's
  key and a dependency's other `required` entry each fail their test when broken.
- Cost (task 3.1): call counts asserted in `ResolveResourceDependenciesFnTest.testCostOf…` (the root) and
  `ConsentServiceDependenciesTest.testCostOf…` (the chain).
- `npx -y @fission-ai/openspec@1.14.3 validate ask-resource-consent-before-start --strict`: valid.

## Drift from design.md

- The router entry counts only for a router in decision mode (D5); a decide request's key through an alias stays
  indistinguishable and is a Risk.
- The check skips only what is gone or unseen; other failures fail the call with `500` (D8, review of #2454). A dependency with
  more than one star is not named (D2). The walk follows the `dependencies` of every deployment found, as the deployment
  consent walk does.

## Not done

- Asking during the call and saying No: the next change.
