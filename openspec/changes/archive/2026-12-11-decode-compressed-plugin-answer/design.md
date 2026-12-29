# Design

## Context

Core reads every origin's answer through `ProxyResponse`: the relay, the SSE parse, usage, the analytics row, a
router's verdict and the Responses item operations all use its headers, its whole body or its stream. For an HTTP
origin the Vert.x HTTP client decodes the body below `HttpClientResponse`, so the `ProxyResponse` is already plain.
For a plugin, `EmbeddedProxyRequest` wraps the plugin's `Response` in `EmbeddedProxyResponse`, which passes headers and
body through as given. That adapter also moves the handlers Core sets onto the request's context, whatever thread the
plugin emits from, so Core's code keeps the request's class loader and context data.

## Decisions

### D1. Decode in a wrapper of the plugin's body, below the readers
`DecodingStream` wraps the plugin's body and decodes it; `DecodingStream.of` picks the decoder from the answer's
headers. `EmbeddedProxyResponse` reads that stream in place of the plugin's body, answers with the headers without
`Content-Encoding` and `Content-Length`, and its `discard` releases the decoder. Every reader of a `ProxyResponse`,
today's and later ones, sees a plain body without changing.
**Rejected: a `Response` wrapper between the plugin's answer and the adapter** - a class that only carries the
filtered headers, the decoding body and `cancel` to the adapter, which can hold them itself.
**Rejected: decode inside `EmbeddedProxyResponse`'s handlers** (the proof of concept) - mixes decoding into the thread
hop, and the two conflicted when the hop landed on `development`.
**Rejected: decode in each reader** - a dozen readers, and a new one would forget.
**Rejected: require plugins to answer uncompressed** - a plugin that forgets gives an empty, unbilled answer with no
error.

### D2. The thread hop comes first, as a stream of its own
The hop onto the request's context moves, unchanged, from `EmbeddedProxyResponse` into `RequestContextStream`, which
wraps the plugin's body before the decoder does: plugin body, then hop, then decoder, then Core. The decoder's state is
then only touched on the request's event loop, where Core also pauses and fetches it.
**Rejected: decoder first, hop after** - a plugin emitting off the loop would run the decoder on its thread while Core
pauses it from the loop.

### D3. Gzip follows HTTP decoding; deflate remains one compressed stream
Gzip uses `ZlibCodecFactory.newZlibDecoder(GZIP, 0)`, as the HTTP client does. It accepts concatenated members and validates
their headers, data and trailers while decoding; finishing detects truncated members. Its `isClosed()`
flag remains false between complete members, so it is not used as a whole-body completion check. The pinned Netty
4.2.22 decoder already tracks member boundaries and detects truncation; no gzip parser of our own is needed.
Deflate keeps `SingleStreamDeflateDecoder`: its one stream must end, and any trailing data fails. This remains stricter
than the HTTP client, which discards bytes after a deflate stream. An empty body (no bytes at all) ends normally.
**Rejected: retain the single-gzip-member restriction** - rejects valid HTTP-origin bodies. The original rationale
that concatenation prevents truncation detection does not hold for the pinned Netty decoder.
**Rejected: track gzip member boundaries around the decoder** - duplicates the decoder's own validation.

### D4. The encodings are the HTTP client's
`gzip`, `x-gzip`, `deflate`, `x-deflate` (zlib or raw, `ZLIB_OR_NONE`) and `snappy`, as Netty's
`HttpContentDecompressor` picks them without native libraries. As for an HTTP origin, the first `Content-Encoding`
header value selects the decoder, trimmed and matched case-insensitively as a whole. Later header entries are ignored
for selection; an unsupported first value, including a comma-separated list, leaves the headers and body as given.
**Rejected: also `br` and `zstd`** - native libraries Core does not carry, and HTTP origins would still not decode them.

### D5. The reader's demand is the plugin's body's
Netty decodes one compressed chunk to none or several buffers; `DecodingStream` joins them, so a chunk of the plugin's
body gives one decoded chunk at most. `pause`, `resume` and `fetch` go to the plugin's body as they are, and a chunk
that decodes to nothing (a gzip header) asks it for one more, unless the reader has paused since, so `fetch(n)` still
hands over n chunks.
**Rejected: a bounded queue of decoded buffers (`InboundBuffer`) between the decoder and the reader** - it reads up
to 16 chunks of the plugin's body ahead of the reader, where this holds the current chunk only, does not bound a chunk's
decoded size either, since a chunk is decoded whole, and adds demand, drain and end-marker state of its own.

### D6. Snappy uses the HTTP client's decoder unchanged
Use Netty's `SnappyFrameDecoder`, as the HTTP client does. An incomplete final frame is discarded, and decoding ends
normally with the complete frames already decoded; malformed snappy data still fails. The format has no end marker,
so truncation between frames cannot be detected either.
**Rejected: a custom decoder that fails on an incomplete final frame** - differs from HTTP origins and adds a custom
validation rule without guaranteeing that the whole answer was received.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Plugin answer with `Content-Encoding: gzip`, `deflate`, `snappy` (and `x-` forms) | Read compressed: a streamed answer reaches the client empty, no usage | Decoded; no `Content-Encoding`, `Content-Length` | Embedded origin answer encoding |
| Plugin's gzip or deflate body cut short | Relayed as given | Fails as a broken body | Embedded origin answer encoding |
| Plugin's body of two whole gzip members | Relayed as given | Decoded as an HTTP origin's; all members contribute to the same answer | Embedded origin answer encoding |
| Plugin answer with repeated `Content-Encoding` headers whose first value is supported | Relayed as given | Decoded using the first value; all `Content-Encoding` and `Content-Length` removed | Embedded origin answer encoding |
| Plugin answer whose first encoding value is `br`, `zstd`, unknown or a comma-separated list | Relayed as given | Same | Embedded origin answer encoding |

## Effect per request

None for an answer without a decoded encoding: one more wrapper object, no copy. A compressed answer: its body is
decoded once, chunk by chunk, with one copy of each compressed and each decoded chunk, the work the HTTP client does
for an HTTP origin. No Redis or blob round trip changes.

## Risks / Trade-offs

- [A plugin's deflate body with trailing data fails, where the HTTP client discards it] → the `Response` javadoc and
  `plugins.md` state the one-stream rule; this follow-up leaves the stricter deflate behaviour unchanged.
- [A gzip body cut exactly between complete members cannot reveal an omitted later member] → as for an HTTP origin;
  decoding validates received members, not whether all application content was sent.
- [A body that fails mid-stream has been partly relayed] → as for an HTTP origin whose connection breaks: the client's
  response is cut off and the plugin's answer cancelled.
- [An incomplete final snappy frame may contain final content or usage] → it is discarded without a decoding failure,
  as for an HTTP origin; complete frames are retained, but decoding success does not guarantee a complete answer.
- [A plugin that emits the compressed bytes from two threads at once] → the stream is corrupt and fails to decode; the
  plugin contract already forbids emitting off its context.

## Migration Plan

None.

## Code map

- `server/.../proxy/embedded/EmbeddedProxyRequest.java:toProxyResponse` - where the plugin's answer becomes a
  `ProxyResponse`; unchanged.
- `server/.../proxy/embedded/EmbeddedProxyResponse.java` constructor and `body` - builds plugin body, hop, decoder,
  filters the headers;
  takes the plugin's body once (`ScopedPlugins.ScopedResponse.body` wraps it anew on each call).
- `server/.../proxy/embedded/RequestContextStream.java` (new) - the hop from `EmbeddedProxyResponse.java:onRequestContext`
  on `development`, with `rejectionHandler` for `body()`'s promise.
- `server/.../proxy/embedded/DecodingStream.java` (new) - `of` picks the decoder; decoding, end-of-stream checks.
- `server/.../plugin/ScopedPlugins.java:ScopedResponse`, `ScopedReadStream` - the plugin's scope on Core's calls into
  its answer; relied on, unchanged.
- Netty `HttpContentDecompressor.java:newContentDecoder` - the encoding set and gzip/snappy decoders mirrored;
  `ZlibCodecFactory.newZlibDecoder(GZIP, 0)`, `SnappyFrameDecoder`. Deflate keeps `SingleStreamDeflateDecoder`.
- Vert.x `ContextInternal.emit`, `ContextImpl.runOnContext` - delivery on the request's context with
  its class loader.
- `aidial-core-plugin-api/.../Response.java` - the contract's javadoc.
- Tests: `EmbeddedProxyRequestDecodingTest` (the `ProxyResponse` contract per encoding), `EmbeddedProxyResponseTest`
  (context and class loader on the decoded path), `EmbeddedOriginCompressionApiTest` (the scenarios),
  `server/src/test/.../util/TestEncodings.java` and `TestOriginPluginProvider` `X-Test-Encode`.
