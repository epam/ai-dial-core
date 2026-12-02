## What shipped

- `type` accepts `moderation` and `transcription`. Core serves both as `chat`: `ModelType.isServedAsChat(type)` replaces
  every `== ModelType.CHAT` check (the `chat` interface filter and interface names of `GET /v1/deployments`,
  per-character cost, the upstream cache warning, the listing). A model without a type is not served as chat.
- `GET /openai/models` and `GET /openai/models/<name>` keep `capabilities.chat_completion: true` for the new types and
  set `capabilities.moderation` or `capabilities.transcription`; both flags are on every model, `false` otherwise.
- `docs/dynamic-settings/models.md`: the two values and the rollout order.

## Verification

- `npx -y @fission-ai/openspec@1.14.3 validate add-moderation-transcription-model-types --strict` before the archive and
  `validate --specs --strict` after it: pass.
- `./gradlew checkstyleMain checkstyleTest` and the touched test classes (`ModelControllerTest`,
  `ModelCostCalculatorTest`, `DeploymentApiTest`): not run. The author's machine has JDK 21, and Gradle fails there
  before the build; the PR relies on CI.

## Drift from design.md

- The method is a static `ModelType.isServedAsChat(type)`, not an instance method: `Model.type` can be `null`.
- The deployment listing path in the spec is `GET /v1/deployments?interface_type=chat`, the route the code serves.
- The chat completions scenario became a per-character cost scenario: routing of a non-embedding model to chat
  completions is unchanged and needs no new test.

## Not done

- `docs/open_api_core.yaml`: CI regenerates it from `CapabilitiesData` and `ModelType`.
- Clients: Models Garden reads the new flags in its own change.
