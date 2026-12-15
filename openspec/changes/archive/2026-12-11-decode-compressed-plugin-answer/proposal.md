# Proposal

## Why

A plugin that hands over its upstream's body as received may answer with `Content-Encoding: gzip`. Core reads such an
answer still compressed: a streamed answer reaches the client empty, and no usage is parsed or charged, streamed or
not. An HTTP origin's compressed answer works, because Core's HTTP client decodes it, so the plugin's answer breaks
"Embedded origin answer" in deployment-origin, which promises the plugin's answer is treated as an HTTP origin's.

## What Changes

- Core decodes a plugin's answer whose first `Content-Encoding` header value is `gzip`, `x-gzip`, `deflate`, `x-deflate`
  (zlib or raw deflate) or `snappy`, the encodings Core's HTTP client decodes for an HTTP origin, and drops `Content-Encoding` and
  `Content-Length` from it. Every part of Core that reads an origin's answer then reads it decoded: the relay, the SSE
  parse, usage, the analytics row, a router's decide verdict, an interceptor's answer, a Responses item operation.
- As for an HTTP origin, the first encoding header value is trimmed and matched case-insensitively as a whole; later
  header entries do not select decoding. Any other first value (`br`, `zstd`, unknown or a comma-separated list)
  leaves the headers and body as given.
- Gzip accepts concatenated members as an HTTP origin's body does; malformed or truncated members fail as broken bodies.
- One remaining difference from an HTTP origin: a deflate body must be one whole compressed stream, with no trailing
  data. Truncation or trailing data fails; the HTTP client discards bytes after a deflate stream.
- The `Response` javadoc in `aidial-core-plugin-api` and `docs/dynamic-settings/plugins.md` state the above.

Out of scope: decoding `br` or `zstd` (needs native libraries that Core does not carry, for HTTP origins too); what a
plugin gets back from `HostDelegate.call` (Core's own child pass, whose origin's answer this change already decodes);
compressed request bodies; MCP proxying.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-origin`: a new requirement on the encoding of an embedded origin's answer, next to "Embedded origin answer".

## Impact

- Motivated by the proof of concept on branch `fix/decode-compressed-embedded-plugin-response` (commit `afc1fda00`,
  "Plugins: support compressed responses from plugins"). This change covers its behaviour (decoding, headers dropped,
  a broken stream failing) and adds `snappy`; it leaves out the PoC's structure, which decoded inside
  `EmbeddedProxyResponse`.
- Code: `server` module, package `proxy.embedded` only. `EmbeddedProxyResponse` keeps its contract; the thread hop
  onto the request's context moves into a stream wrapper of its own, unchanged.
- API: no change to the HTTP API. The plugin API changes only in its javadoc.
- No new dependency: the decoders are Netty's, already on the classpath.
