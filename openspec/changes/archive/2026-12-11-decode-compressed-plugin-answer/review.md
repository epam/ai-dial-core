## What shipped

- A plugin's answer whose first `Content-Encoding` header value is `gzip`, `x-gzip`, `deflate`, `x-deflate` (zlib or raw)
  or `snappy`, in any case, is decoded before any of Core reads it, without `Content-Encoding` and `Content-Length`:
  the relay, the SSE parse, usage and the analytics row see the plain body. The first header value is trimmed and matched
  as a whole; later entries do not select decoding. Any other first value, including a comma-separated list, leaves the
  headers and body as given.
- A gzip or deflate body must be one whole compressed stream: one cut short, or with data after its end such as a second
  gzip member, fails, and the client's response is cut off with the plugin's answer cancelled. An empty encoded body
  ends normally.
- The hop of the body's events onto the request's context moved, unchanged, into a stream of its own that sits before
  the decoder, so decoding runs on the request's event loop with its class loader; the plugin's body is taken once.
- Docs: the `Response` javadoc in `aidial-core-plugin-api` and "A compressed answer" in
  `docs/dynamic-settings/plugins.md`.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: passes.
- `./gradlew :server:test` with `*.proxy.embedded.*` (`EmbeddedProxyRequestDecodingTest`, `EmbeddedProxyResponseTest`
  and the other classes of the package), `EmbeddedOriginCompressionApiTest` (one test per scenario),
  `EmbeddedOriginApiTest`, `EmbeddedCallApiTest`, `EmbeddedDecisionApiTest`, `InterceptorPluginApiTest`,
  `*.server.plugin.*` and `PluginContextApiTest`: all pass.
- The decoding tests of `EmbeddedProxyRequestDecodingTest` and the cut-stream API tests fail on `development`; the
  guard tests (discard cancels once, other encodings read as given, an empty encoded body) pass there by design, and the
  late exception handler test was not run there.
- `npx -y @fission-ai/openspec@1.14.3 validate decode-compressed-plugin-answer --strict`: valid.

## Drift from design.md

None.

## Not done

- `EmbeddedCallApiTest.testClientGoneWhileCallStreams` failed once during the work (`404` expected, `200` got) and
  passed on `development` and in every later run here; it looks flaky, cause not confirmed.
- The full suite runs in CI.
