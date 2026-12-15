## ADDED Requirements

### Requirement: Plugin url on an interceptor
Core SHALL accept a plugin url on an interceptor wherever it accepts one on a model or an application ("Plugin url in
a base url"): the interceptor's `baseUrl`, an `interfaces.<type>.base_url` and a translator's `baseUrl`, inline or
named, on every write and on a reload. A name no `plugins` entry has SHALL be accepted, and a blank name SHALL be
rejected as "Plugin url with a blank name" states.

#### Scenario: Interceptor with a plugin interface base url
- **WHEN** an admin sends `PUT /v1/interceptors/platform/pi` with
  `{"interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://p1"}}}`
- **THEN** Core answers `200`, and `GET /v1/interceptors/platform/pi` returns
  `interfaces.openaiChatCompletions.base_url: dial-plugin://p1`

#### Scenario: Interceptor with a plugin baseUrl
- **WHEN** an admin sends `PUT /v1/interceptors/platform/pi` with `{"baseUrl": "dial-plugin://p1", "interfaces":
  {"openaiChatCompletions": {}}}`
- **THEN** Core answers `200` and stores the interceptor

#### Scenario: Interceptor with an inline translator plugin
- **WHEN** an admin sends `PUT /v1/interceptors/platform/pi` declaring `interfaces.openaiChatCompletions:
  {"mode": "translator", "translator": {"out": "openaiResponses", "baseUrl": "dial-plugin://p1"}}`
- **THEN** Core answers `200` and stores the interceptor

#### Scenario: Config file with a plugin interceptor
- **WHEN** a config file declares `interceptors.pi: {"interfaces": {"anthropicMessages": {"base_url":
  "dial-plugin://p1"}}}`
- **THEN** the config loads and `pi` is an interceptor of it

#### Scenario: Interceptor plugin not registered yet
- **WHEN** an admin sends `PUT /v1/interceptors/platform/pi` with
  `{"interfaces": {"openaiChatCompletions": {"base_url": "dial-plugin://later"}}}` and no `plugins.later` exists
- **THEN** Core answers `200` and stores the interceptor

#### Scenario: Interceptor plugin url with a blank name
- **WHEN** an admin sends `PUT /v1/interceptors/platform/pi` with `{"baseUrl": "dial-plugin:///v1", "interfaces":
  {"openaiChatCompletions": {}}}`
- **THEN** Core answers `422` with a body containing `A plugin name cannot be blank`, and
  `GET /v1/interceptors/platform/pi` answers `404`

### Requirement: Route rules for a plugin interceptor
On every route, Core SHALL run or skip an interceptor whose interface resolves to a plugin url by the rules it applies
to one with an HTTP url ("Interceptors on the Anthropic Messages route", "Interceptors on the other routes",
"Anthropic interface of an interceptor"). An interceptor whose plugin url names no `plugins` entry SHALL run, and its
pass SHALL fail as "Interceptor plugin failure" (deployment-origin) states.

#### Scenario: Chat-only plugin interceptor on the Responses API
- **WHEN** model `m` declares `interfaces.openaiChatCompletions.base_url: http://adapter`,
  `interfaces.openaiResponses.base_url: http://adapter` and `interceptors: ["pi"]`, `pi` declares only
  `interfaces.openaiChatCompletions: {"base_url": "dial-plugin://p1"}`, `plugins.p1` is of id `test-origin`, and a
  client sends `POST /openai/v1/responses` with `"model": "m"`
- **THEN** Core sends the request to `http://adapter/openai/v1/responses`, and the plugin receives nothing

#### Scenario: Translated Anthropic entry with a plugin is skipped
- **WHEN** model `m` declares `interfaces.anthropicMessages.base_url: http://adapter` and `interceptors: ["pi"]`, `pi`
  declares `interfaces.anthropicMessages: {"mode": "translator", "translator": {"out": "openaiChatCompletions",
  "baseUrl": "dial-plugin://p1"}}`, and a client sends `POST /anthropic/v1/messages` with body `model: m`
- **THEN** Core sends the request to `http://adapter/anthropic/v1/messages`, and the plugin receives nothing

## REMOVED Requirements

### Requirement: No embedded interceptors
**Reason**: an interceptor may now be served by a plugin: "Plugin url on an interceptor" accepts the plugin urls this
requirement rejected, and deployment-origin "Interceptor plugin request" serves the hop of an interceptor whose named
translator has one.
**Migration**: none; a config that loads today loads unchanged, and one rejected for a plugin url on an interceptor
now loads.
