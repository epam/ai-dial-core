# Tasks

## 1. Tests first

- [ ] 1.1 One test per scenario of "Model capabilities follow the model type": the listing and single-model cases in
  `ModelControllerTest` (or the existing model listing `*ApiTest`), the interface case in the deployment listing test,
  and the chat completions and per-character cost case in `ModelCostCalculatorTest`. They fail before group 2.

## 2. Code

- [ ] 2.1 Add `MODERATION`, `TRANSCRIPTION` and `isChatCompletions()` to `ModelType`.
- [ ] 2.2 Replace every `== ModelType.CHAT` check with `isChatCompletions()` (`DeploymentController`,
  `ModelCostCalculator`, `UpstreamRoute`).
- [ ] 2.3 Add `moderation` and `transcription` to `CapabilitiesData` and set them in `ModelController`.

## 3. Docs and checks

- [ ] 3.1 Document the values in `docs/dynamic-settings/models.md` and the flags and enum in `docs/open_api_core.yaml`.
- [ ] 3.2 `./gradlew checkstyleMain checkstyleTest`, the touched test classes, and
  `npx -y @fission-ai/openspec@1.14.3 validate add-moderation-transcription-model-types --strict`.
