# Tasks

## 1. Core
- [x] 1.1 `ResolveResourceDependenciesFn`: `required` on the star is ignored for every initiator; no chain check before
      the start.
- [x] 1.5 `ResourceDependencyValidator` shape: `required` on the star is a violation (`400` on every write path that
      checks the shape).
- [x] 1.6 `resourceConsentStatus`: no `required` on the star entry.
- [x] 1.2 Remove the walk on the call (`ConsentService.findDependenciesWithoutStarConsent`, the call-time use of
      `DependencyChainWalker`, `DeploymentService.isUsersOwnCall` if unused); keep the walk for
      `dependencyResourceConsentStatus`.
- [x] 1.3 Remove the coded refusal from chat completions, Responses, Messages, MCP and the deployment routes
      (`respondConsentRequired`, `AnthropicLimitResponses.consentRequired`, the OpenAPI descriptions).
- [x] 1.4 Audit: `resource_dependency_consent_required` only during the call.

## 2. Tests
- [x] 2.1 `ResourceConsentBeforeStartApiTest` becomes the tests of a call of a config-file application with a
      `required` star that goes on (user, API key), and of the `400` on a write with a `required` star.
- [x] 2.2 Unit tests of the removed paths go; the chain status tests stay.

## 3. Docs
- [x] 3.1 `applications.md` ("Asking before the start" goes; `required` on the star), `error_codes.md`,
      `admin_consent_api.md`; OpenAPI regenerated.
