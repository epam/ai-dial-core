# Spec Delta

## MODIFIED Requirements

### Requirement: Interface keys
Core SHALL read `interfaces` as a map keyed by interface type: `openaiChatCompletions` (deployments-POST
`chat/completions` and `completions`, `/openai/v1/chat/completions`), `openaiEmbeddings` (`embeddings`),
`openaiResponses` (`/openai/v1/responses`, `/openai/responses`, item operations), `openaiDecisions`
(`/openai/v1/decisions`) and `anthropicMessages` (`/anthropic/v1/messages` and its `count_tokens`). A `null` entry
SHALL read as absent; an entry under an unknown key SHALL be kept and never routed or listed.

#### Scenario: Null entry reads as absent
- **WHEN** a model declares `baseUrl: http://adapter` and `interfaces: {"openaiChatCompletions": {}, "openaiResponses": null}`
  and a client sends `POST /openai/v1/responses` with `{"model": "<model>"}`
- **THEN** Core answers `503` and sends nothing to `http://adapter`

#### Scenario: Unknown key kept
- **WHEN** a model declares `interfaces` with `openaiChatCompletions`, `openaiResponses` and `geminiInteractions`,
  each with a `base_url`
- **THEN** the config loads, the model keeps all three entries, and no listing advertises `geminiInteractions`

#### Scenario: Decisions entry advertised
- **WHEN** a model declares `baseUrl: http://adapter` and `interfaces: {"openaiResponses": {}, "openaiDecisions": {}}`
- **THEN** its listing in `GET /v1/deployments` lists `openaiDecisions` in `interfaces`, and `interface_configs` has exactly
  the keys `openaiResponses` and `openaiDecisions`, with `chat_completion` and `responses_api` `false` under the second

### Requirement: Legacy endpoint fields
Core SHALL serve a type that has no `interfaces` entry, or a pass-through entry that resolves to no url, from the
pre-`interfaces` field (a `translator`-mode entry never falls back, see Interface mode): `endpoint`
for the whole deployments-POST family (`chat/completions`, `completions`, `embeddings`) and `responsesEndpoint` for the
Responses API, each used as the complete URL. No legacy field SHALL serve `anthropicMessages` or `openaiDecisions`.

#### Scenario: Endpoint serves embeddings next to a chat interface
- **WHEN** a model declares `endpoint: http://host/openai/deployments/ada/embeddings` and
  `interfaces.openaiChatCompletions.base_url: http://chat-adapter`, and a client sends
  `POST /openai/deployments/<model>/embeddings`
- **THEN** the origin receives `POST http://host/openai/deployments/ada/embeddings`

#### Scenario: Interface wins over the legacy field
- **WHEN** a model declares `endpoint: http://legacy/chat` and `interfaces.openaiChatCompletions.base_url: http://adapter`
- **THEN** a chat completion for it is sent under `http://adapter`, not to `http://legacy/chat`

#### Scenario: Endpoint does not serve Responses
- **WHEN** a model declares only `endpoint` and a client sends `POST /openai/v1/responses` for it
- **THEN** Core answers `503`

#### Scenario: Endpoints do not serve Decisions
- **WHEN** a model declares `endpoint` and `responsesEndpoint` and a client sends `POST /openai/v1/decisions` for it
- **THEN** Core answers `503`, and the listing does not advertise `openaiDecisions`

### Requirement: Defaults per interface
Core SHALL put in force for an interface `interfaces.<type>.defaults` when the entry declares any, replacing rather
than merging with the deployment-level set; otherwise `defaults` for `openaiChatCompletions` and `openaiEmbeddings`,
`responsesDefaults` for `openaiResponses`, and none for `anthropicMessages` and `openaiDecisions`. A key the request
body carries SHALL be kept.

#### Scenario: Interface defaults replace the model-level set
- **WHEN** a model declares `defaults: {"temperature": 1, "custom_fields": {"configuration": "foo.baz"}}` and
  `interfaces.openaiChatCompletions.defaults: {"temperature": 0.5}`, and a client sends
  `POST /openai/deployments/<model>/chat/completions` without `temperature`
- **THEN** the origin body carries `"temperature": 0.5` and no `custom_fields`

#### Scenario: Model-level defaults do not reach Responses
- **WHEN** the same model declares no `responsesDefaults` and `interfaces.openaiResponses: {}`
- **THEN** `interface_configs.openaiResponses.defaults` is `{}` and a Responses request gets no `temperature` added

#### Scenario: Decisions defaults come from the entry only
- **WHEN** a model declares `defaults: {"temperature": 1}` and `interfaces.openaiDecisions.defaults: {"prompt_cache_key": "k"}`,
  and a client sends `POST /openai/v1/decisions` without `prompt_cache_key`
- **THEN** the origin body carries `"prompt_cache_key": "k"` and no `temperature`

### Requirement: Override paths
Core SHALL replace the ingress path under a pass-through base url with `interfaces.<type>.overridePaths.<key>`
(alias `override_paths`), keyed `postAzureOpenaiChatCompletions`, `postAzureOpenaiEmbeddings`, `postOpenaiResponses`,
`getOpenaiResponsesById`, `deleteOpenaiResponsesById`, `postOpenaiResponsesCancel`, `postOpenaiDecisions`,
`postAnthropicMessages`, `postAnthropicMessagesCountTokens`, substituting only `{overrideName}` and `{id}`.

#### Scenario: Override path with tokens
- **WHEN** a model `foo-bar` with `overrideName: tst-name` declares
  `interfaces.openaiChatCompletions: {"base_url": "http://switchyard", "overridePaths":
  {"postAzureOpenaiChatCompletions": "/openai/deployments/{overrideName}/v1/{id}/chat"}}` and a client sends
  `POST /openai/deployments/foo-bar/chat/completions?api-version=1`
- **THEN** the origin receives `POST http://switchyard/openai/deployments/tst-name/v1/foo-bar/chat?api-version=1`

#### Scenario: Override name token falls back to the name
- **WHEN** a model `foo-bar` without `overrideName` declares
  `overridePaths.postAzureOpenaiEmbeddings: /openai/deployments/{overrideName}/v1/embeddings` under
  `interfaces.openaiEmbeddings` with `base_url: http://switchyard`
- **THEN** an embeddings request is sent to `http://switchyard/openai/deployments/foo-bar/v1/embeddings`

#### Scenario: Legacy completions action not overridden
- **WHEN** the model declares only `overridePaths.postAzureOpenaiChatCompletions: /v1/chat/completions` and a client
  sends `POST /openai/deployments/foo-bar/completions`
- **THEN** the origin receives `POST http://switchyard/openai/deployments/foo-bar/completions`

#### Scenario: Chat override not applied to the unified chat endpoint
- **WHEN** the same model is called with `POST /openai/v1/chat/completions`
- **THEN** the origin receives `POST http://switchyard/openai/v1/chat/completions`

#### Scenario: Not applied to the legacy endpoint
- **WHEN** chat completions is served by `endpoint: http://legacy/chat/completions` and only
  `interfaces.anthropicMessages` declares `overridePaths`
- **THEN** a chat completion is sent to `http://legacy/chat/completions`

#### Scenario: Decisions override path
- **WHEN** a model with `overrideName: tst-name` declares `interfaces.openaiDecisions: {"base_url": "http://switchyard",
  "overridePaths": {"postOpenaiDecisions": "/v1/{overrideName}/decisions"}}` and a client sends `POST /openai/v1/decisions`
- **THEN** the origin receives `POST http://switchyard/v1/tst-name/decisions`

### Requirement: Override path validation
Core SHALL reject a model, application or interceptor whose `overridePaths` sits under a `translator`-mode entry or
one served by a plugin url (its own `base_url`, or the deployment-level `baseUrl` when it declares none), names a known
key under an interface that does not own it, holds an empty template, or uses `{id}` for an operation with no id
(`postOpenaiResponses`, `postOpenaiDecisions`, `postAnthropicMessages`, `postAnthropicMessagesCountTokens`). An unknown
key SHALL be ignored.

#### Scenario: Key under the wrong interface
- **WHEN** a model declares `interfaces.openaiChatCompletions.overridePaths.postAnthropicMessages: /v1/messages`
- **THEN** the config is rejected with a message containing `Override path key 'postAnthropicMessages' belongs to interface 'anthropicMessages'`

#### Scenario: Id on an operation without one
- **WHEN** an application declares `interfaces.openaiResponses.overridePaths.postOpenaiResponses: /v1/{id}/responses`
- **THEN** the config is rejected with a message containing `The operation carries no id: {id} cannot render`

#### Scenario: Id on a Decisions override
- **WHEN** a model declares `interfaces.openaiDecisions.overridePaths.postOpenaiDecisions: /v1/{id}/decisions`
- **THEN** the config is rejected with a message containing `The operation carries no id: {id} cannot render`

#### Scenario: Unknown key ignored
- **WHEN** a model declares `interfaces.openaiChatCompletions: {"base_url": "http://adapter", "overridePaths":
  {"postSomethingNew": "/x"}}`
- **THEN** the config loads

#### Scenario: Override paths under an embedded entry
- **WHEN** an admin sends `PUT /v1/applications/platform/a` declaring `interfaces.openaiChatCompletions:
  {"base_url": "dial-plugin://p1", "overridePaths": {"postAzureOpenaiChatCompletions": "/x"}}`
- **THEN** Core answers `422` with a body containing `An interface with a plugin is served by its plugin: overridePaths has no effect`

#### Scenario: Override paths under the deployment's plugin url
- **WHEN** an admin sends `PUT /v1/applications/platform/a` declaring `baseUrl: dial-plugin://p1` and
  `interfaces.openaiChatCompletions: {"overridePaths": {"postAzureOpenaiChatCompletions": "/x"}}`
- **THEN** Core answers `422` with a body containing `An interface with a plugin is served by its plugin: overridePaths has no effect`
