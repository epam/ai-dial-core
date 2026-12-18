# Review: encrypted-argument-affinity

## What shipped

- For a model with `upstreams`, Core stamps the values of `function_call` arguments whose tool parameter is marked
  `"encrypted": true` (request `tools`, namespaces included, the mapping's and the answer's `tools`), in JSON answers,
  streamed events and stored responses; the response mapping keeps the request's encrypted parameters. In a stream,
  the argument deltas of such a call are held back and sent as one delta just before its `done`.
- Echoed stamped arguments are restored and routed by; a foreign `function_call` is removed with its outputs.
- A stream function can hold back or add events (`BaseResponseFunction.expand`).
- Spec: `responses-api` gains "Encrypted function call arguments stamped", "Echoed encrypted function call arguments
  restored" and "Encrypted tool parameters in the response mapping".

## Verification

- `./gradlew :server:test` on the classes of task 1.6: passed.
- `./gradlew checkstyleMain checkstyleTest`: passed. The full suite runs in CI.

## Drift from design.md

None

## Not done

- Task 1.7: the run against real Codex and two upstreams, to confirm Codex copies the stamped value unchanged.
- Out of scope per the proposal: nested encrypted parameters, tools from `tool_search_output`.
