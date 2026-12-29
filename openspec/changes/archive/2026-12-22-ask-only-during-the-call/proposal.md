## Why

A client learns about a missing consent in two ways: a `403` before the call starts, and a question through the client
channel during the call. Chat has to build both, and only the second matches how it already shows sign-in to a toolset
or an external service. The application knows when it needs the data, so it should be the one to ask. Stopping the
call before the application starts, for a `required` star or a `required` explicit entry, takes that choice away. One
way to ask is simpler for every client and for the application author.

## What changes

- **Nothing is refused before the start.** The call goes on whatever the application declares. A star that nothing
  covers is decided on use of the application's key; an ungranted explicit entry is left out of the key.
- **Consent is asked during the call.** A refusal of one Resource API access that a user's consent to the star would fix
  carries the coded `403` `resource_consent_required`; the application asks through the client channel. Chat
  completions, Responses, Messages, MCP and the deployment routes answer no consent code.
- **`required` is gone from resource dependencies** (star, explicit entry, delegated link, router). Input with the
  property is accepted and the property is discarded, whatever its JSON value; it is not stored again, not returned, not
  shown in the consent status.
- **No chain walk on the call.** The chain's status stays in the consent document
  (`dependencyResourceConsentStatus`), for a client that lets the user consent in advance.
- **Legacy delegated links** that were invalid only because of `required: true` are valid and grant `read` on their
  one deployment (design D3).
- **Two guards in access checks** return an empty contribution, not a failure, when a per-request key has neither user
  nor project (design D5).

## Scope and impact

- Capabilities: `resource-dependencies`, `router-deployment`.
- Out of scope: the client channel and the client or application that asks the user; Chat, Admin Panel, QuickApps; any
  migration; duplicate-id hardening for config-file applications; the separate risks listed in design "Risks".
- Part of EPIC [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930). Builds on the question
  during the call of #2468.
- Code: `server` and `config`. Docs: `docs/error_codes.md`, `docs/dynamic-settings/applications.md`,
  `docs/dynamic-settings/admin_consent_api.md`; `docs/open_api_core.yaml` regenerated.
