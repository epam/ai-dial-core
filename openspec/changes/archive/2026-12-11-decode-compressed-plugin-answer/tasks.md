# Tasks

## 1. Decode a plugin's answer below `EmbeddedProxyResponse`

- [x] 1.1 Add `TestEncodings` (server test util) and `X-Test-Encode` in `TestOriginPluginProvider`: gzip, x-gzip,
  deflate, x-deflate, deflate-raw, snappy, gzip-truncated, gzip-invalid, gzip-concatenated, deflate-truncated, and any
  other value as is; verify the test classes below compile against it.
- [x] 1.2 Write `EmbeddedProxyRequestDecodingTest`, through `EmbeddedProxyRequest.send()` and the `ProxyResponse`
  interface only, per decoded encoding: headers without `Content-Encoding`/`Content-Length`, whole body, stream decoded
  as it arrives, `pause` holding the plugin back, `fetch(n)`, broken bodies failing the read and the stream, a failure
  reported to a late exception handler, an empty encoded body ending, `discard` cancelling once, other encodings read as
  given; verify they fail on `development` and pass after 1.3-1.5.
- [x] 1.3 Move the hop onto the request's context from `EmbeddedProxyResponse` into `RequestContextStream`, unchanged,
  with `rejectionHandler` for `body()`'s promise; verify every `EmbeddedProxyResponseTest` test of `development` passes
  unchanged.
- [x] 1.4 Add `DecodingStream` (gzip members and one deflate stream per D3, the reader's demand per D5, encodings per D4), with the
  headers dropped and `discard` releasing the decoder in `EmbeddedProxyResponse`; build plugin body, hop, decoder in the `EmbeddedProxyResponse`
  constructor, taking the plugin's body once; verify `EmbeddedProxyRequestDecodingTest` passes.
- [x] 1.5 Add decoded-path tests to `EmbeddedProxyResponseTest`: handlers inline on the loop, request context and class
  loader when the plugin emits on another context or thread, shutdown rejection failing `body()`, the plugin's body
  taken once; verify they pass.
- [x] 1.6 Write `EmbeddedOriginCompressionApiTest`, one test per scenario of "Embedded origin answer encoding":
  "Compressed streamed answer from a plugin" (`testCompressedStreamParsedAndCounted`), "Compressed answer from a plugin"
  (`testCompressedAnswerCounted`), "Encoding Core does not decode" (`testOtherEncodingRelayedAsIs`), "Compressed stream
  cut short" (`testCutStreamCutsTheClientOff`), "Second gzip member" (`testSecondGzipMemberParsedAndCounted`),
  "Second gzip member cut short" (`testCutSecondGzipMemberCutsTheClientOff`); verify
  they pass.
- [x] 1.7 State the decoding, the dropped headers, gzip member support, the deflate one-stream rule and the pass-through of other encodings in the
  `Response` javadoc (`aidial-core-plugin-api`) and in "What DIAL Core does with the answer" of
  `docs/dynamic-settings/plugins.md`; verify both say the same as the spec delta.
- [x] 1.8 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "*.proxy.embedded.*"
  --tests "*EmbeddedOriginCompressionApiTest" --tests "*EmbeddedOriginApiTest" --tests "*EmbeddedCallApiTest"
  --tests "*EmbeddedDecisionApiTest" --tests "*InterceptorPluginApiTest" --tests "*.server.plugin.*"
  --tests "*PluginContextApiTest"`; verify both succeed.

## Workflow follow-up

- Write `review.md`, archive the change, then `validate --specs --strict`.
