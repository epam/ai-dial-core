## MODIFIED Requirements

### Requirement: Delegated links of a router
A router MAY declare `resourceDependencies` (`resource_dependencies`): entries of the resource-dependencies shape
with `delegate: true`, `read` as the only access, and as `target.url` the encoded url of a config deployment
(`<models|applications|routers|aliases>/platform/<name>`) or a stored alias (`aliases/public/<name>`). Core SHALL reject,
with `Invalid resource dependencies`, a router with another entry or over 100 entries, and SHALL NOT check that a
target exists.

#### Scenario: Entry that is not a delegated link
- **WHEN** the config declares `routers.r1` with `mode: decision` and an entry of `resourceDependencies` without
  `delegate`, with `delegate: false`, with `access: ["read", "write"]`, without `linkId`, with a `linkId` another entry
  has, with a `kind` other than `dial.resourceLink`, or a `null` entry, or with 101 delegated links
- **THEN** each config is rejected with a message containing `Invalid resource dependencies`

#### Scenario: Target a router may not link
- **WHEN** an entry targets `toolsets/platform/search`, `applications/public/app`, `aliases/platform/` or
  `files/public/f`
- **THEN** each config is rejected with a message containing `Invalid resource dependencies`

#### Scenario: Link of a decision router to a router
- **WHEN** the config declares `routers.r1` with `mode: decision` and a delegated link to `routers/platform/r2`, and
  `r1` answers `{"candidates": ["r2"]}`
- **THEN** the config loads, and Core answers `502` and sends nothing to `r2`, as without the link

#### Scenario: Unknown target accepted
- **WHEN** an entry targets `models/platform/no-such-model`
- **THEN** the config loads

#### Scenario: Links of a proxy router
- **WHEN** the config declares `routers.r1` with `baseUrl: http://router`, a delegated link and no `mode`
- **THEN** the config loads

#### Scenario: Platform router
- **WHEN** an admin sends `PUT /v1/routers/platform/r-plt` with `mode: decision` and `resource_dependencies` that hold
  a delegated link to `models/platform/hidden-model`
- **THEN** Core answers `200`, `GET /v1/routers/platform/r-plt` returns the entry, and `r-plt` grants `hidden-model`
  on the next call
