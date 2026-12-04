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
