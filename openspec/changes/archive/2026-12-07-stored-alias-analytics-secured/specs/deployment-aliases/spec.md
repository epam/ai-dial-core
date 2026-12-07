# Spec Delta

## MODIFIED Requirements

### Requirement: Alias in public storage
Core SHALL serve aliases stored directly under `aliases/public/<name>` and SHALL call them by that url, as public
applications are called: the url is the alias's deployment name in every endpoint, the execution path and listings.
The bare name `<name>` SHALL NOT reach a stored alias. A stored alias SHALL keep only `presentAs`, `target`,
`userRoles`, `defaultHeaders` (none on an alias of type `toolset`), `analyticsSecured` and the display fields.

#### Scenario: Called by its url
- **WHEN** an admin stores `pub-v1` with target `models/gpt-4-internal`, and a caller with no role on `gpt-4-internal` sends a chat completion to `aliases/public/pub-v1`
- **THEN** the answer is `200` with the model's answer, the same caller gets `403` from `gpt-4-internal` directly, and the per-request key the model receives has `executionPath` `["aliases/public/pub-v1", "gpt-4-internal"]`

#### Scenario: Short name
- **WHEN** `pub-v1` is stored and a caller sends a chat completion to `pub-v1`
- **THEN** the answer is `404`; and when a stored alias `assistant` and a config alias `assistant` both exist, a call of `assistant` reaches the config alias's target

#### Scenario: Responses and Messages
- **WHEN** `multi-v1` is stored with target `models/multi-model` and a caller sends `/openai/v1/responses` or `/anthropic/v1/messages` with `model: aliases/public/multi-v1`
- **THEN** the target receives the request with `model` set to `multi-model`

#### Scenario: Toolset by url
- **WHEN** `tools-v1` is stored with `presentAs: toolset` and an MCP application as target, and a caller posts to `/v1/toolset/aliases/public/tools-v1/mcp`
- **THEN** the request reaches the application's MCP endpoint, and `/openai/toolsets` lists `aliases/public/tools-v1`

#### Scenario: Not directly in the public bucket
- **WHEN** a caller calls `aliases/<user bucket>/pub-v1` or `aliases/public/folder/pub-v1`
- **THEN** the answer is `404` and no target receives a request

#### Scenario: Secured stored alias
- **WHEN** an admin stores `sec-v1` under `/v1/aliases/public/` and `sec-plt` under `/v1/aliases/platform/`, each with
  target `models/m` and `analyticsSecured: true`, and a caller that is not secured calls `aliases/public/sec-v1`,
  `sec-plt` and `m`
- **THEN** every `PUT` answers `200`, `GET` of each alias answers `analyticsSecured: true`, `m`'s rows of the calls
  through the aliases have no `request.body` or `response.body`, and `m`'s row of the direct call has both
