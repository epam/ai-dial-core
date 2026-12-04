## MODIFIED Requirements

### Requirement: Plugin targets are a hint
Core SHALL NOT check a plugin url against the targets of the provider of the entry it names: a model, an application,
an interceptor, a router or a translator naming an entry SHALL be accepted and served whatever targets that provider
declares.

#### Scenario: Plugin url outside the declared targets
- **WHEN** the loaded provider `test-origin` declares only the target `router`, `plugins.p1` has
  `pluginId: test-origin`, and an admin sends `PUT /v1/models/platform/m` with `{"type": "chat", "baseUrl":
  "dial-plugin://p1", "interfaces": {"openaiChatCompletions": {}}}`
- **THEN** Core answers `200`, and the `test-origin` plugin answers a chat completion for `m`

#### Scenario: Interceptor naming an entry outside the declared targets
- **WHEN** the loaded provider `test-origin` declares only the target `router`, `plugins.p1` has
  `pluginId: test-origin`, and an admin sends `PUT /v1/interceptors/platform/pi` with
  `{"interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://p1"}}}`
- **THEN** Core answers `200`, and the `test-origin` plugin answers a chat completion for a model with
  `interceptors: ["pi"]`

### Requirement: Plugin providers listing
Core SHALL answer `GET /v1/admin/plugin-providers` from a caller with the admin role with a JSON array of the
providers loaded at start, ordered by `id`. Each item SHALL have `id` and `targets`, and, when the provider has them,
`directory` (its plugin directory `<group>/<plugin>`), `version` (its jar manifest's `Implementation-Version`),
`description` and `settingsSchema`. Any other caller SHALL get `403`.

#### Scenario: Plugin with its metadata
- **WHEN** `<plugins.dir>/custom/echo/` holds a jar whose manifest has `Implementation-Version: 1.2.0` and whose
  provider declares id `jar-echo`, the description `Echoes the greeting`, the targets `model` and `application`, and
  a settings schema, and an admin sends `GET /v1/admin/plugin-providers`
- **THEN** the answer has the item `{"id": "jar-echo", "directory": "custom/echo", "version": "1.2.0",
  "description": "Echoes the greeting", "targets": ["model", "application"], "settingsSchema": <that schema>}`

#### Scenario: Provider without metadata
- **WHEN** a provider on Core's classpath declares only its id `test-echo`, and an admin sends
  `GET /v1/admin/plugin-providers`
- **THEN** the answer has the item `{"id": "test-echo", "targets": ["model", "application", "router",
  "translator", "interceptor"]}`

#### Scenario: Excluded plugin directory not listed
- **WHEN** `<plugins.dir>/builtin/echo/` provides id `jar-echo`, `plugins.exclude` is `["builtin/echo"]`, and an
  admin sends `GET /v1/admin/plugin-providers`
- **THEN** no item has `id: "jar-echo"`

#### Scenario: Listed whatever the config holds
- **WHEN** no `plugins` entry names `jar-echo`, and an admin sends `GET /v1/admin/plugin-providers`, then writes
  `plugins/platform/p1` with `pluginId: jar-echo`, then deletes it, sending the same `GET` after each step
- **THEN** each answer is the same and has the item of `jar-echo`

#### Scenario: Not an admin
- **WHEN** a caller without the admin role sends `GET /v1/admin/plugin-providers`
- **THEN** Core answers `403`
