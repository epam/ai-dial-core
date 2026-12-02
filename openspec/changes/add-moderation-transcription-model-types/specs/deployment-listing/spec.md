## ADDED Requirements

### Requirement: Model capabilities follow the model type
In `GET /openai/models` and `GET /openai/models/<name>`, Core SHALL set a model's `capabilities` from its `type`:
`chat_completion` for `chat`, `completion` for `completion`, `embeddings` for `embedding`, `chat_completion` and
`moderation` for `moderation`, `chat_completion` and `transcription` for `transcription`. The other flags of these five
SHALL be `false`, and `moderation` and `transcription` SHALL be present on every model.

#### Scenario: Moderation model
- **WHEN** the config has model `guard` with `"type": "moderation"` and a user lists models
- **THEN** `guard` has `capabilities.chat_completion` `true`, `capabilities.moderation` `true`,
  `capabilities.transcription` `false` and `capabilities.embeddings` `false`

#### Scenario: Transcription model
- **WHEN** the config has model `whisper` with `"type": "transcription"` and a user gets `GET /openai/models/whisper`
- **THEN** its `capabilities.chat_completion` and `capabilities.transcription` are `true` and
  `capabilities.moderation` is `false`

#### Scenario: Chat model keeps its capabilities
- **WHEN** the config has model `gpt-4` with `"type": "chat"`
- **THEN** its `capabilities.chat_completion` is `true`, and `capabilities.moderation` and
  `capabilities.transcription` are `false`

### Requirement: Moderation and transcription models are served as chat models
Core SHALL serve a model of type `moderation` or `transcription` as it serves a `chat` model: through chat
completions, with the same per-character cost, and under the `chat` interface of `GET /v1/deployments`.

#### Scenario: Chat interface lists the new types
- **WHEN** the config has models `gpt-4` (`chat`), `guard` (`moderation`), `whisper` (`transcription`) and `ada`
  (`embedding`), and a user calls `GET /v1/deployments?interface_type=chat`
- **THEN** the answer has `gpt-4`, `guard` and `whisper`, each with `chat` in `interfaces`, and not `ada`

#### Scenario: Per-character cost of a moderation model
- **WHEN** `guard` has `"type": "moderation"`, is priced per character without whitespace, and serves a chat
  completions request
- **THEN** the cost counts the characters of the request's `messages` and of the answer's message, as for a `chat`
  model
