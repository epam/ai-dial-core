## MODIFIED Requirements

### Requirement: Deployment id uniqueness on write
A platform `PUT` of a model, interceptor, router, application, toolset or alias SHALL answer `409`
`Deployment ID '<name>' is already used by a different entity` when a deployment of another of those types already
has that name in the merged config. A public alias uses its full resource path and is not subject to this short-name check.

#### Scenario: Model name taken by an application
- **WHEN** the merged config has application `x` and an admin sends `PUT /v1/models/platform/x`
- **THEN** Core answers `409` and writes nothing

#### Scenario: Router name taken by a model
- **WHEN** the merged config has model `gpt-4` and an admin sends `PUT /v1/routers/platform/gpt-4`
- **THEN** Core answers `409` and writes nothing

#### Scenario: Model name taken by a router
- **WHEN** the merged config has router `r1` and an admin sends `PUT /v1/models/platform/r1`
- **THEN** Core answers `409` and writes nothing

#### Scenario: Platform alias name taken by a model
- **WHEN** the merged config has model `gpt-4-internal` and an admin sends `PUT /v1/aliases/platform/gpt-4-internal`
- **THEN** Core answers `409`, writes nothing and can reload the config

#### Scenario: Public alias name matches a model
- **WHEN** the merged config has model `gpt-4-internal` and an admin sends a valid `PUT /v1/aliases/public/gpt-4-internal`
- **THEN** Core answers `200` and stores the public alias
