# Proposal

## Why

The client moving API-key automation from the deprecated Admin Backend API to Core needs to retain a project contact
point separately from the project used for cost attribution. Core keys have no dedicated field for that contact.

## What Changes

- Add an optional `owner` string to a key as caller-supplied contact information, independent of `project`.
- Accept and return it through key management, retain it in file-key migration and manifest writes, and keep existing
  keys usable without it. Document the mixed-version rollout and rollback.
- Keep `owner` informational: it does not grant access, identify the authenticated caller, or change cost attribution.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `config-store`: key contact metadata in Configuration API writes and reads, file configuration, and migration.

## Impact

- Motivation: [#2533](https://github.com/epam/ai-dial-core/issues/2533), based on the client email. This covers
  retaining the project contact point as `owner`; project cost attribution stays as it is.
- Out of scope: Admin UI changes, importing contacts from the deprecated backend, contact validation or discovery,
  notifications, filtering by owner, analytics changes, authorization based on owner, and generic metadata.
- Core configuration and Key schemas, the key API, manifest apply and file migration are affected. UI support, if
  wanted, is a separate change that depends on Core accepting and returning `owner`.
