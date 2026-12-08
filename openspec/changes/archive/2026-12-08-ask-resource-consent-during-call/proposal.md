# Proposal

## Why

An application whose star the user has not consented to starts without it, and its first access to the user's data
gets a plain `403` that nobody acts on: the application cannot ask, and the user never learns that one consent would
fix it. Optional is the default for the star, so this is the common case once clients write the star.

## What Changes

- **A refusal the user can fix.** When an application's key reads, writes or lists one of the user's resources and is
  refused, and the user's consent to the star would allow it, Core answers `403` with the code
  `resource_consent_required` and the application's id, in the body of the refusal before the start. Only for a user's
  call made from a client that can be asked; copy, move, attachments, publications and sharing keep the plain `403`.
- **The key carries the root call's channel.** The key keeps the client channel of the user's request
  (`X-DIAL-CLIENT-CHANNEL-ID`) and passes it to the keys of the applications it calls; a called application's own
  header does not replace it.
- **The application asks through the channel.** `interact` with method `resource/consent`, sent with the application's
  key, reaches the root call's chat. Core sets the question's id (shared by the application's questions while one
  waits, new for a later one) and its parameters `{application, path}`; the application's own are dropped.
- **Every star no administrator covers is decided on use**, for an application with a list too, so a consent given
  and a call right lost during the call reach the running key.
- **No.** `POST /v1/consent/{id}` with `{"resourceDecline": true}` and the user's token records a No: for a period
  (setting `applications.resourceConsentDeclinePeriod`, default 10 minutes) the refusal is the plain `403` and
  `resource/consent` is answered `denied` without asking. A consent ends the period.

Out of scope: asking about explicit entries; asking on copy, move, attachments, publications, sharing and toolsets;
other `interact` methods (they keep the header); Chat, QuickApps.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: the refusal during the call, the channel on the key, `resource/consent`, the No, the star
  decided on use for an application with a list.

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930); design v2 §6.2, §6.4, §6.5 (C7 at
  access, C9, C10). Leaves out "revoke all" (C11).
- Depends on #2454 (`ask-resource-consent-before-start`): the coded refusal, the pending star.
- Code: `server` (`AccessControlBaseController`, `ComplexResourceMetadataController`, `AccessService`,
  `UserResourceConsentService`, `ResolveResourceDependenciesFn`, `ApiKeyData`, `ClientChannelController`,
  `ClientChannelService`, `ConsentController`, a new decline store, `ResourceDependencyAuditLog`).
  Settings: `applications.resourceConsentDeclinePeriod`. Docs: `docs/error_codes.md`,
  `docs/dynamic-settings/applications.md`, the settings doc; `docs/open_api_core.yaml` regenerated.
