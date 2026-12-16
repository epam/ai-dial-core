# Review: encrypted-argument-affinity

## What shipped

- For a model with `upstreams`, Core stamps the values of `function_call` arguments whose tool parameter is marked
  `"encrypted": true` (request `tools`, namespaces included, and the answer's `tools`), in JSON answers, streamed
  events and stored responses. Streamed deltas are stamped as they pass and join to the stamped `done` arguments.
- Echoed stamped arguments are restored and routed by; a foreign `function_call` is removed with its outputs.
- Spec: `responses-api` gains "Encrypted function call arguments stamped" and "Echoed encrypted function call arguments
  restored".

## Verification

- `./gradlew :server:test` on `EncryptedArgumentsStamperTest`, `EncryptedToolParametersTest`,
  `EncryptedContentAffinityUtilTest`, `ResponsesApiTest`, `ResponseItemControllerTest`: passed.
- `./gradlew checkstyleMain checkstyleTest`: passed. The full suite runs in CI.

## Drift from design.md

None

## Not done

- Task 1.6: the run against real Codex and two upstreams, to confirm Codex copies the stamped value unchanged.
- Out of scope per the proposal: nested encrypted parameters, tools from `tool_search_output`.
