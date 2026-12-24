# Tasks

Spec scenarios (`responses-api`): "Child agent and parent go back to the issuer":
`ResponsesApiTest.testEncryptedFunctionArgumentsRouteChildAndParentToIssuer`. "Streamed argument deltas match done":
`ResponsesApiTest.testStreamedEncryptedArgumentDeltasMatchDone`. "Stored response stamped by the tools kept in its mapping":
`ResponsesApiTest.testStoredResponseStampedByTheToolsKeptInItsMapping`; the fallback to the echoed tools:
`ResponseItemControllerTest.testGetStampsEncryptedArgumentsByTheEchoedTools`. "Foreign function call removed with its
output": `EncryptedContentAffinityUtilTest.foreignFunctionCallIsDroppedWithItsOutput`.

## 1. Encrypted function call argument affinity

- [x] 1.1 Tests: `EncryptedArgumentsStamperTest` (every split of a text, nesting, escapes, escaped key),
  `EncryptedToolParametersTest` (namespaces, per-tool union, JSON), `EncryptedContentAffinityUtilTest` (round trip,
  escaped key, unmarked tool, malformed stamp, removal and its warning), `EncryptedContentWrapFnTest` (no item id,
  tools read once), and the scenarios above.
- [x] 1.2 `EncryptedToolParameters`, `JsonTopLevelStringScanner`, `EncryptedArgumentsStamper`, in package
  `encryption`.
- [x] 1.3 `EncryptedContentAffinityUtil`: `wrapArguments` on answers; `unwrapArguments` and the output removal in
  `resolveAndUnwrap`.
- [x] 1.4 `EncryptedContentWrapFn`: a stamper per call for deltas, keyed by `output_index`; `ResponsesController` and `ResponseItemController`
  pass the tools.
- [x] 1.5 `ResponseMapping.encryptedToolParameters`, written by `ResponsesController` and `ReplaceResponseIdFn`, read
  by `ResponseItemController`; unknown mapping fields ignored (`ResponseMappingServiceTest`).
- [x] 1.6 `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test` on the test classes above and
  `ResponsesApiTest`, `ResponseItemControllerTest`, `ResponsesControllerTest`, `ResponseMappingServiceTest` pass.
- [ ] 1.7 A native Codex multi-agent run through Core with two upstreams that do not share an encryption context
  (deferred: needs those upstreams and a Codex build).
