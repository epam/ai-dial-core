# Review

## What shipped

- `delegate: true` on a `resourceDependencies` entry makes it a delegated link. A router in either mode and an
  application of the config file or the platform bucket may hold links; a write of any other application with one
  answers `400`. A link names a config model, application, router or alias, or a stored alias, by url, with `read`
  access and no `required`; a section has at most 100 entries.
- A router in decision mode serves the candidates it has a link to, whatever the caller's rights on them. An
  application or a proxy router that calls Core back with its key reaches the deployment its link names: calls,
  feature requests, stored-response requests and the views of that deployment, never a listing, the MCP endpoint
  or a route. A link to an alias of type toolset grants nothing.
- The key Core mints while it serves a granted deployment holds `READ` on its url. The limits of a granted deployment
  that admits none of the caller's roles use the caller's roles in the `userRoles` of the deployment the client
  called first.
- Stored responses of a granted candidate, and Core's poll of a background response behind a linked alias.
- Links stay out of the admin consent and the user consent document. Core logs a warning at config load for a route
  with the name of a holder.
- Two refusals answer `403` instead of `500`: a stored-response request for a deployment the caller may not call, and
  a request to a route of an application the caller may not call.
- Docs: `docs/dynamic-settings/routers.md`, `applications.md`, `aliases.md`, `admin_consent_api.md`, and
  `docs/open_api_core.yaml` (regenerated).

## Verification

- `./gradlew checkstyleMain checkstyleTest`: pass.
- `RouterDecisionApiTest`, `DelegatedLinkApiTest`, `RouterApiTest`, `AdminApplyApiTest`, `ResourceDependencyApiTest`,
  `ResourceDependencyConsentApiTest`, `ConfigPostProcessorTest`, `ResourceDependencyValidatorTest`,
  `ResolveResourceDependenciesFnTest`, `AliasServiceTest`, `ApiKeyDataTest`, `DeploymentServiceTest`,
  `DeploymentServiceGrantTest`, `ResponseItemControllerTest`, `RateLimiterTest`: pass, except
  `RateLimiterTest.testRoundTripsOfKeyCalls` on Windows (a `:` in a file path), which passes in CI.
- The full suite in CI: green.
- `npx -y @fission-ai/openspec@1.14.3 validate delegated-links --strict` before the archive and
  `validate --specs --strict` after it: pass.

## Drift from design.md

None.

## Not done

- No deferred tasks. The follow-ups are the proposal's out-of-scope list. The nearest ones are the alias's name in
  the answer of every alias, a folder as a link target, and links that users create (they need a registry of links
  at the target, so its owner can revoke them).
- A deployment of a bucket, a public application for one, is not a link target; a public alias over it is.
