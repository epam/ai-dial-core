# Review: encrypted-content-affinity

## What shipped

- For a model with `upstreams`, every `encrypted_content` string of a Responses answer item, at any depth (`reasoning`,
  `compaction`, `agent_message` parts, future types), is stamped in JSON and streamed answers, including streamed
  `part`s; echoed items of any type are restored, routed to their upstream, and removed when the chosen upstream cannot
  decrypt them. Streamed events are walked whole (only `response.output` of `response.*` events); `logprobs` are
  skipped. The `id` stamp stays on `reasoning` items.
- Spec: the three `responses-api` affinity requirements are renamed and widened from `reasoning` to every item.

## Verification

- `./gradlew :server:test` on `EncryptedContentAffinityUtilTest` and `ResponsesApiTest`: passed.
- `./gradlew checkstyleMain checkstyleTest`: passed.

## Drift from design.md

None

## Not done

- The full suite was not run locally; it runs in CI.
