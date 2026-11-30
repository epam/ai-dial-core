## MODIFIED Requirements

### Requirement: Limits of a call through an alias
The limits of the target pass of an alias call SHALL be those of the caller's roles that are in the alias's
`userRoles`. For an alias without `userRoles` they SHALL be those a direct call of the target has: the caller's roles
in the target's `userRoles`, or all the caller's roles when the target has none.

#### Scenario: Limit of a role the alias does not admit
- **WHEN** a caller has the roles `default-user` and `limited-user`, `limited-user` has a `day` token limit for
  `gpt-4-internal`, and `plain-alias-v1`, which targets `gpt-4-internal`, admits `default-user` only
- **THEN** the limit of `limited-user` does not apply: a call of `plain-alias-v1` after the limit is used up answers
  `200`

#### Scenario: Limits through an alias without userRoles
- **WHEN** a caller has the roles `power-user` and `limited-user`, `limited-user` has a `day` token limit for
  `gpt-4-internal`, whose `userRoles` are `power-user`, and `inherited-alias`, which targets it, has no `userRoles`
- **THEN** the limit of `limited-user` does not apply: a call of `inherited-alias` after the limit is used up answers
  `200`

### Requirement: Grant of the target in the per-request key
The per-request key of the target pass SHALL hold the right to call the target as the target's url in
`grantedDeployment`, with `READ` on that url in `perRequestSharedResources`: the url of a resource target, or
`<models|applications|toolsets|routers>/platform/<name>` for a config target. Core SHALL let the key's holder call that
deployment whatever its `userRoles` and `features.accessibleByPerRequestKey`. `READ` on a deployment's url alone SHALL
NOT give that right.

#### Scenario: Grant in the key
- **WHEN** a caller calls `assistant`, which targets the config model `gpt-4-internal`
- **THEN** the per-request key the model receives has `grantedDeployment` `models/platform/gpt-4-internal`,
  `perRequestSharedResources` `{"models/platform/gpt-4-internal": {"permissions": ["READ"]}}` and no `lentDeployment`

#### Scenario: Read share of a deployment closed to per-request keys
- **WHEN** `closed-model` declares `features.accessibleByPerRequestKey: false`, and `relay-app` calls it with a
  per-request key that holds `READ` on `models/platform/closed-model` in `perRequestSharedResources` and no
  `grantedDeployment`
- **THEN** Core answers `403` with body `Deployment closed-model is not accessible by relay-app`
