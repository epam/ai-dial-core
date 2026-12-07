# Proposal

## Why

An application whose star is `required` does not start without it, but a user who calls it gets a plain `403` that no
client can act on, although one consent of the user would fix the call. The same holds for the `required` star of an
application the called one declares in `dependencies`, which today fails only mid-call, where nobody can be asked.

## What Changes

- **Asked before the start.** On a call the user starts with their own token, Core checks the `required` star of the
  application that serves it and of each application that application declares in `dependencies`. When some of them
  are not covered and a consent of the user would cover each of those, Core answers `403` with the code
  `resource_consent_required`, in the error shape of the route, with the ids to consent to, and does not call the
  application. Chat asks the user, posts the consents and sends the request again. The application that serves the
  call may be the one the user called, the target of the alias they called, the one behind the interceptors of that
  call, or the candidate a router chose for it.
- **The chain in the consent document.** `GET /v1/consent/{id}` adds `dependencyResourceConsentStatus`, the caller's
  status for each application of the chain they may call, by the id to post to; a status entry carries `required: true`
  when the application declares it so. The check before the start skips a dependency that is gone or that the caller
  cannot see; the document answers as today.
- **No consent read for an application without a list.** Core does not read the user's record when it issues the key
  of an application that declares nothing; the key holds `pendingStar`, and the star is decided when the key is used,
  only on a resource it could add to, with the user's right to call the application checked then.
- **Everything else stays.** A `required` explicit entry, an API-key initiator, a chained call, an application the user
  may not call with their own rights, an MCP application without key forwarding and a component the chain does not
  declare keep the plain `403` of today.

Out of scope: asking during the call (the `interact` method `resource/consent`, the root channel id) and a way to say
No with its 10-minute record; asking about explicit entries; a router falling back to its next candidate on this
refusal; Chat.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: the coded refusal before the start; the chain's status in the consent document.

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930). Covers asking the user about
  `required` stars before the start. Leaves out asking during the call, saying No (and the plain `403` for 10
  minutes after a No, which comes with it in the next change), the scheduled-task use of the document and the clients'
  work.
- Depends on #2446 (`resource-dependency-consents`): the star, the user's consent, `resourceConsentStatus`. The next
  change, asking during the call, builds on this one.
- Code: `server` (`ResolveResourceDependenciesFn`, a new `DependencyChainWalker` and `ResourceConsentRequiredException`,
  `ConsentService`, `ResourceConsentStatus`, `ReviewConsentResponse`, `ResourceDependencyValidator`,
  `ResourceDependencyAuditLog`, `AnthropicLimitResponses`, and the error writers of `DeploymentPostController`,
  `McpProxyController` and `MessagesBaseController`).
  Docs: `docs/error_codes.md`, `docs/dynamic-settings/applications.md`; `docs/open_api_core.yaml` regenerated.
