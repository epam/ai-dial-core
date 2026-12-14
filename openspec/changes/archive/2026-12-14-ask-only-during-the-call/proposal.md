# Proposal

## Why

A client learns about a missing consent in two ways today: a `403` on the user's own call before the start, for a
`required` star (#2454), and a question through the client channel during the call (#2468). Chat has to build both,
and the first one is a pattern no other interruption in Chat uses: sign-in to a toolset or an external service already
comes through the channel. One way is simpler for every client and for the application author.

## What Changes

- **No refusal before the start for the star.** On a user's call, a `required` star that nothing covers no longer
  refuses the call: the application starts, its star is decided on use, and it asks through the client channel when it
  needs the data ("Consent asked during the call").
- **`required` on the star is gone.** A write of an application whose star has `required` is answered `400`; where it
  is still stored (a config-file application, a record written before), it is ignored and the status shows no
  `required` on the star. A `required` explicit entry keeps its plain `403`.
- **No chain walk on the call.** Core no longer walks the `dependencies` of the called application on each user's call.
- **The chain's status stays in the consent document** (`dependencyResourceConsentStatus`): a client can show it and
  let the user consent in advance where nobody can be asked during the call, such as a scheduled task.
- **The coded refusal stays only on the Resource API** (during the call); chat completions, Responses, Messages, MCP
  and the deployment routes answer as before #2454.

Out of scope: any change to the client channel; explicit entries; Chat, Admin Panel, QuickApps.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: no consent asked before the start; `required` rejected on the star; the coded refusal only
  during the call.

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930). Undoes the refusal before the
  start of #2454 (not released yet) and keeps its star decided on use and the chain's status in the consent document.
- Depends on #2468 (`ask-resource-consent-during-call`).
- Code: `server` (`ResolveResourceDependenciesFn`, `ConsentService`, `DependencyChainWalker`, `DeploymentService`,
  `ResourceConsentRequiredException`, `ResourceDependencyValidator`, `ConsentService` status, `ResourceDependencyAuditLog`, the error writers of the deployment, MCP and
  Messages controllers, `AnthropicLimitResponses`). Docs: `docs/error_codes.md`,
  `docs/dynamic-settings/applications.md`, `docs/dynamic-settings/admin_consent_api.md`; `docs/open_api_core.yaml`
  regenerated.
