## ADDED Requirements

### Requirement: Admin rights of a key with a covered star
A per-request key with a covered star SHALL get `READ` only, within the star's rights, where the admin access reaches,
when its initiator matches a non-empty `access.admin.rules`; it is never admin for administrative actions
(resource-dependencies "The initiator's rights under the star", "Administrative actions stay with the user").

#### Scenario: Administrator's star key reads public content the rules hide
- **WHEN** an admin consented to the star of an application with `read` and `write`, and the folder rules let only role
  `team-x` read `prompts/public/star-admin/`
- **THEN** the application reads `prompts/public/star-admin/p` with its key and gets `403` writing it

## MODIFIED Requirements

### Requirement: Global reader access
Core SHALL grant `READ` on every resource, public or private, to a caller that does not use a per-request key and
matches `access.globalReader.rules` (default `[{"function":"CONTAIN","source":"roles","targets":["global-reader"]}]`).
An empty or absent list SHALL grant nobody. A per-request key SHALL get no global-reader grant, also with a covered
star.

#### Scenario: Global reader reads a user bucket
- **WHEN** a JWT with role `global-reader` sends `GET /v1/conversations/<b1>/folder/conversation`
- **THEN** Core answers `200`, and a `PUT` to the same URL is answered `403`

#### Scenario: Star key of a global reader
- **WHEN** a user with role `global-reader` consented to the star of an application with `read`, and the application
  sends `GET /v1/conversations/<b1>/folder/conversation` with its key
- **THEN** Core answers `403`, and the application reads `files/<user bucket>/a.txt` with the same key

### Requirement: Review bucket access
Core SHALL grant the publication author `READ` only on its review copies (bucket `<author bucket>publications/<id>/`)
and an admin `READ`, `WRITE` and `SHARE` on them; others SHALL get `403`, except a per-request key with `READ` that an
entry granted in it covers or that its covered star reaches (resource-dependencies "The initiator's rights under the
star").

#### Scenario: Author reads the review copy
- **WHEN** `proxyKey1` sends `GET` on its publication's `reviewUrl`
- **THEN** Core answers `200`, and its `PUT` or `DELETE` on that URL is answered `403`

#### Scenario: Other user
- **WHEN** a JWT with role `user` sends `GET` on that `reviewUrl`
- **THEN** Core answers `403`

#### Scenario: Administrator's star key reads a review copy
- **WHEN** an admin consented to the star of an application with `read` and `write`, and the application sends `GET`
  and `PUT` on a pending publication's `reviewUrl` with its key
- **THEN** the `GET` is answered `200` and the `PUT` `403`
