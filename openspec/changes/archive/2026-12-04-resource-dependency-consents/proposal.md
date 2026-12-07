# Proposal

## Why

An application gets the user's resources through `resource_dependencies` only when an administrator approved its exact
list, also for an application a user built for personal use, and existing applications cannot reach the user's projects
at all without an administrator. The user who owns the data cannot consent: the consent document shows the list, but
nothing grants from it.

## What Changes

- **The star.** A new entry with `target.url` `*` stands for everything the initiator can reach on resources ("The
  initiator's reach": administrator rights as read only, no global-reader rights), with the initiator's rights at the
  moment of access, limited to its `access`. `applications` and `toolsets` are read only under it, so an application
  cannot re-point what other users run. At most one star per list, never a delegated link. Administrative actions stay
  closed to per-request keys.
- **The user's consent.** `POST /v1/consent/{id}` takes `resourceConsent` with the entries the user consents to. The
  star may be consented to for any application, declared or not, so existing applications need no change of their
  stored data; other entries must be declared. Only a user's own token gives it.
- **Cover.** An entry is covered by the administrator's approval of the exact list, as today, or, for what that does not
  cover, by the user's consent with the rights both declared and consented, while the user may call the application
  with their own rights, directly or through the alias of the call. Consent survives edits of the application, as
  authorization does in Google Apps Script.
- **Listing and revoking.** `GET /v1/consent` lists the user's resource consents; `DELETE /v1/consent/{id}` revokes the
  consent to an application, or to one entry, by the name the list shows, also when the application is gone.
- **Resolution.** The cover is decided when the key is issued. A covered star is carried as `initiatorAccess`; on every
  request Core re-reads only the record that covered it, so a revocation or a narrowed consent reaches the next request.
  Explicit entries are granted as today.
- **Deployment consent** (`features.consentRequired`) stops treating a declaring application as never accepted and
  compares a stored consent without its `resources`, which `USER_RESOURCE_CONSENT` now owns; otherwise every stored
  consent of an application with a list would be asked again. The consent document carries `resourceConsent`.

Out of scope: asking the user when an access is refused or before the start (`resource_consent_required`, the
`interact` method `resource/consent`, the root channel id) — the next change; "revoke all" — a later change; removing
`applications.allowUserAuthoredDependencies` and widening the initiator's reach — two separate small changes; restricting the default reach of keys to shares and org-unit content; Chat, the Admin Panel and
QuickApps; per-project consent; lists on toolsets.

## Capabilities

### Modified Capabilities

- `resource-dependencies`: the star, its grants and the initiator's rights under it, administrative actions, the user's
  consent, both consents in one request, who may give it, the record path limit, cover, when it is decided, when a
  user's consent covers, listing and revoking; modified: the section of an application, the admin consent status and
  its withdrawal, the target grammar, resolution, entries that are not granted, the consent document.
- `resource-access-control`: added "Admin rights of a key with a covered star"; modified "Global reader access" (never
  for a per-request key) and "Review bucket access" (a key's granted entry or covered star).
- `org-units`: "Applications only read through unit roles" is replaced by "What applications do through unit roles".
- `app-to-model-accounting`: "Dependency grants in the key" (`initiatorAccess`), "Accepting consent refuses per-request
  keys" (a resource decision from a project API key).
- `request-routing`: "Bucket, user and schema routes" (`GET /v1/consent`, `DELETE /v1/consent/{id}`).

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930). Covers the star, the user's consent
  and its API, cover, resolution and access, and the deployment-consent change. Leaves out asking the user, the root
  channel id, "revoke all", the setting, the wider reach of explicit entries and the clients' work.
- Builds on #2445 (`initiator-reach-full-rights`): the star's rights are "The initiator's reach" it defines.
- Depends on #2421 (delegated links, merged): every rule counts only the entries that are not delegated links
  (`requestsOf`); a link's grant never counts as the user's right to call.
- Builds on #2405 (universal file API, merged): a path inside a skill or project holds its root's rights in every
  access check, so the star reaches the files of a project the user reaches.
- Code: `server` (`ResourceDependencyValidator`, `ResolveResourceDependenciesFn`, `AccessService`, `ConsentController`,
  `ConsentService`, a new `UserResourceConsentService`, `ApiKeyData`, `RouteTemplate`, `ControllerSelector`,
  `ResourceDependencyAuditLog`), `storage` (`ResourceTypes`). Docs: `docs/dynamic-settings/applications.md`,
  `docs/dynamic-settings/admin_consent_api.md`, `docs/error_codes.md`, `docs/open_api_core.yaml`.
- Supersedes: resource-dependencies D10, in the consent document never accepting a declaring application.
