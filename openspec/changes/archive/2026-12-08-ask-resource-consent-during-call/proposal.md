# Proposal

## Why

An application whose star the user has not consented to starts without it, and its first access to the user's data
gets a plain `403`: the application cannot tell that one consent of the user would fix it, so it does not ask, and a
consent given during the call would not reach its key anyway. Optional is the default for the star, so this is the
common case once clients write the star.

## What Changes

- **A refusal the user can fix.** When an application's key reads, writes or lists one of the user's resources and is
  refused, and the user's consent to the star would allow it, Core answers `403` with the code
  `resource_consent_required` and the application's id, in the body of the refusal before the start. Copy, move,
  attachments, publications and sharing keep the plain `403`.
- **Every star no administrator covers is decided on use**, for an application with a list too, so a consent given
  and a call right lost during the call reach the running key.
- **The application asks.** It asks the user through the client channel as it is: `interact` with the
  `X-DIAL-CLIENT-CHANNEL-ID` header it received, its own id and params. Core relays the question and the answer, as for
  any method; the client channel does not change.

Out of scope: asking about explicit entries; asking on copy, move, attachments, publications, sharing and toolset sign-in, sign-out and calls;
any change to the client channel; remembering a No (the client's); Chat, QuickApps.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: the refusal during the call, the star decided on use for every star no administrator covers.

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930); the refusal during the call, as in
  [#2446](https://github.com/epam/ai-dial-core/pull/2446). The client channel stays as it is (review of #2468); "revoke all" is not part of it.
- Depends on #2454 (`ask-resource-consent-before-start`): the coded refusal, the pending star.
- Code: `server` (`AccessControlBaseController`, `ComplexResourceMetadataController`, `AccessService`,
  `UserResourceConsentService`, `ResolveResourceDependenciesFn`, `ApiKeyData`, `ResourceDependencyAuditLog`).
  Docs: `docs/error_codes.md`, `docs/dynamic-settings/applications.md`, `docs/dynamic-settings/admin_consent_api.md`;
  `docs/open_api_core.yaml` regenerated.
