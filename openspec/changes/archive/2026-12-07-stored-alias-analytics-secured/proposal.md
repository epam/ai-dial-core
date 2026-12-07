# Proposal

## Why

#2430 gave every deployment type `analyticsSecured`, and the docs list aliases, but a stored alias cannot carry it:
`PUT /v1/aliases/public|platform/<name>` answers `400 Fields not supported for a stored alias`, and the platform reload
drops the field from a blob written around the API.

## What Changes

- A stored alias keeps `analyticsSecured` (or `analytics_secured`): `PUT` accepts it, the blob and `GET` have it when
  `true`, and the calls made through the alias are secured as for an alias of the config file.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-aliases`: "Alias in public storage" — a stored alias keeps `analyticsSecured` too.

## Impact

- **Code:** `StoredAliases` (server module). **API:** a `PUT` with the field answers `200`, not `400`.
- **Motivation:** frontend report on #2430 (this change covers all of it).
- **Out of scope:** admin-managed handling: only admins write stored aliases.
