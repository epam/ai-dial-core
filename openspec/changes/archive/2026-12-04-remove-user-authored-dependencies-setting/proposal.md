# Proposal

## Why

`applications.allowUserAuthoredDependencies` lets an operator refuse users' writes of `resource_dependencies`. It was
added while only an administrator could approve a list. With the user's consent (`resource-dependency-consents`), every
entry still needs an administrator's approval or the user's own consent and never exceeds the user's reach, so the gate
protects nothing, and with it off applications are created without a list and keep the default reach.

## What Changes

- The setting is removed: a user's write that changes the list passes the same shape rules as an admin's; a value still
  configured is ignored with a warning at startup.
- Inheritance of an omitted list no longer mentions the setting; it behaves as today with the setting on.

Out of scope: the consent itself (`resource-dependency-consents`).

## Capabilities

### Modified Capabilities

- `resource-dependencies`: "Who may declare resource dependencies" removed; "An omitted or unchanged section is
  inherited" replaced by "Inheritance of the section".

## Impact

- Issue: [epam/ai-dial-core#1930](https://github.com/epam/ai-dial-core/issues/1930). Lands after
  `resource-dependency-consents`: before it, a user's entry could only be approved by an administrator.
- Code: `server` (`ApplicationService`). Docs: `README.md`, `docs/error_codes.md`,
  `docs/dynamic-settings/applications.md`; settings `aidial.settings.json` (built-in and sample).
- Supersedes: user-authored-dependencies-on-by-default D1, in the setting.
