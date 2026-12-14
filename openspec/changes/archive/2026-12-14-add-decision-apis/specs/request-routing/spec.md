## MODIFIED Requirements

### Requirement: Deployment interfaces
Core SHALL route `POST /openai/deployments/{id}/(completions|chat/completions|embeddings)` to the deployment request
handler (deployment-origin), `POST /openai/v1/chat/completions` to the OpenAI chat completions API,
`POST /openai/v1/decisions`, `POST /gemini/v1beta/decisions` and `POST /typesafe/v1/systemone` to the decision APIs
(decision-apis), and
`POST /anthropic/v1/messages` and `POST /anthropic/v1/messages/count_tokens` to the Anthropic Messages API.

#### Scenario: Deployment chat completions
- **WHEN** an authenticated client sends `POST /openai/deployments/app1/completions`
- **THEN** the deployment request handler receives deployment id `app1`

#### Scenario: count_tokens is not a messages call
- **WHEN** an authenticated client sends `POST /anthropic/v1/messages/count_tokens`
- **THEN** Core selects the count-tokens handler, not the messages handler

#### Scenario: Decision API call
- **WHEN** an authenticated client sends `POST /openai/v1/decisions` or `POST /typesafe/v1/systemone`
- **THEN** Core selects the handler of `openaiDecisions` or `typesafeSystemOne`
