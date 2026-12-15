# Tasks

Spec scenarios (`responses-api`): "Echoed reasoning goes back to its upstream":
`ResponsesApiTest.testEncryptedContentAffinityPinsSecondTurnToSameUpstream`. "Echoed agent message and compaction go
back to their upstream": `ResponsesApiTest.testAgentMessageAndCompactionAffinityPinsSecondTurnToSameUpstream`.
"Streamed encrypted content is stamped": `ResponsesApiTest.testStreamedEncryptedContentIsStamped`. "Reasoning from two
upstreams", "Stamped upstream no longer configured", "Only a removed upstream is stamped": the existing
`ResponsesApiTest.testReasoning*` tests. "Items of other types from two upstreams":
`ResponsesApiTest.testItemsOfOtherTypesFromAnotherUpstreamDropped`. "Reasoning with inconsistent stamps":
`EncryptedContentAffinityUtilTest.selfInconsistentItemIsDroppedAndDoesNotPickTheWinner`. "Agent message with parts from
two upstreams": `EncryptedContentAffinityUtilTest.itemWithPartsStampedByTwoUpstreamsIsDropped`.

## 1. Generic encrypted content affinity

- [x] 1.1 Tests in `EncryptedContentAffinityUtilTest` (compaction, agent_message parts, streamed part, drops) and
  `ResponsesApiTest` (the scenarios above).
- [x] 1.2 `EncryptedContentAffinityUtil.java:wrapOutputItem` stamps every `encrypted_content` at any depth and the
  `reasoning` `id`; `resolveAndUnwrap` restores and routes items of any type and removes the foreign ones.
- [x] 1.3 `EncryptedContentWrapFn.java:apply` stamps every `encrypted_content` of a streamed event, and only
  `response.output` of a `response.*` event; `logprobs` subtrees are skipped.
- [x] 1.4 `./gradlew :server:test --tests "com.epam.aidial.core.server.util.EncryptedContentAffinityUtilTest" --tests
  "com.epam.aidial.core.server.ResponsesApiTest"` passes.
- [x] 1.5 `./gradlew checkstyleMain checkstyleTest` passes.
