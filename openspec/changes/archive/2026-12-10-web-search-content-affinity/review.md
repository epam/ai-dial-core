# Review: web-search-content-affinity

## What shipped

- `Model.webSearchAffinity` (default `false`, left out of the JSON when false). The config rules (422 on load, PUT,
  apply and validate) require an `id` on every upstream of a model that sets it, and the ids must differ.
- Stamping for such models, on the Messages API and on chat completions, streaming and not: each
  `web_search_result.encrypted_content` and each citation `encrypted_index` becomes
  `dialenc:<base64url({"u","d"})>;<original>`. `u` is the upstream id, as in the Responses stamps; a keyed hash was
  tried and taken out again; hiding the id in all stamps is not planned.
- Restoring for every model: stamps are removed before the request leaves Core. Content that the chosen upstream
  cannot read (stamp of another model, of an upstream no longer configured, or of another upstream) is dropped with
  its `server_tool_use` and its stamped citations, with one warning per request. A Messages message that a removal
  leaves without content is removed too, since the API rejects empty content. Unstamped content is kept.
- Upstream choice: `X-UPSTREAM-ID`, else the latest stamp whose upstream is available (weight above 0, not cooling
  down), with one attempt. A failed pinned attempt is not retried elsewhere: it answers 502 "No route" and the next
  request moves on.
- Docs: `docs/dynamic-settings/models.md`, `docs/open_api_core.yaml`.

## Verification

- `./gradlew checkstyleMain checkstyleTest` clean; `validate web-search-content-affinity --strict` valid.
- Test classes run: `EncryptedContentAffinityUtilTest`, `UpstreamRouteProviderTest`, `TieredBalancerTest`,
  `ConfigPostProcessorTest`, `MessagesApiTest`, `ChatCompletionApiTest`, `ModelWriteApiTest`. In
  `ModelWriteApiTest` only `testPutGetWithUrlEncodedName` fails, on `Illegal char <:>` in a Windows path; it does not
  touch this change.
- Manual check (task 6.1), 2026-12-10, Core from this branch, Vertex AI with two projects and a Bedrock deployment:
  - the encrypted content of one project gets `400` on the other and `200` on its own;
  - a stamped conversation without a header gets `200` on every try; with `X-UPSTREAM-ID` of either upstream it
    gets `200`, and on the other project Core removes the result pair and the citations;
  - a citation without its result and without a stamp gets `200` on its own project and `400` ("Invalid
    `encrypted_index`") on the other, so dropping stamped citations is needed;
  - Bedrock answers `200` for the stamped conversation after Core drops its content.

## Drift from design.md

None. The stamp carries the plain upstream id like the Responses stamps do, and `design.md` D1 says so; the keyed
hash that the first version had is a rejected option there.

## Not done

- Low review findings left: no end-to-end test for a drained stamped upstream or for the field turned off later
  (unit tests cover both); `TieredBalancer.isAvailable` repeats a lookup; `StampWebSearchContentFn` copies a
  non-streaming body to a String and handles two protocols.
- Web search with dynamic filtering (`web_search_20260209` and later, `caller` field) was not checked against a provider:
  Google-managed Vertex AI and Bedrock do not offer it. A unit test pins that Core restores such a history unchanged
  and, when it drops the nested search pair, keeps the code execution blocks; whether a provider accepts that is
  open. `docs/dynamic-settings/models.md` says so.
- Left to follow-up issues after the PR review: a signal of a removal beyond the log warning, such as a metric, an
  analytics field or a response header (#2566). Keeping the `url` and `title` of removed results as a text note, and an
  opt-in strict mode that answers with an error, are not planned. `models.md` now says that URLs and citations go with a removed block,
  that the loss lasts for the rest of the conversation, and that only the log shows it.
- The branch is merged with `development` (including #2529, which moved the affinity classes to the `encryption`
  package); CI must confirm the full suite.
