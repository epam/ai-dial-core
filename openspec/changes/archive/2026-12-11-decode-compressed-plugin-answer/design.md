# Design

## Context

Core reads every origin's answer through `ProxyResponse`: the relay, the SSE parse, usage, the analytics row, a
router's verdict and the Responses item operations all use its headers, its whole body or its stream. For an HTTP
origin the Vert.x HTTP client decodes the body below `HttpClientResponse`, so the `ProxyResponse` is already plain.
For a plugin, `EmbeddedProxyRequest` wraps the plugin's `Response` in `EmbeddedProxyResponse`, which passes headers and
body through as given. That adapter also moves the handlers Core sets onto the request's context, whatever thread the
plugin emits from, so Core's code keeps the request's class loader and context data.

## Decisions

### D1. Decode below the adapter, in wrappers of the plugin's answer and body
`DecodedAnswer` wraps the plugin's `Response`: same status, headers without `Content-Encoding` and `Content-Length`,
a decoding body, and a `cancel` that releases the decoder. `DecodingStream` is that body. `EmbeddedProxyResponse` reads
whichever answer it gets and stays a pass-through, as `HttpProxyResponse` is. Every reader of a `ProxyResponse`, today's
and later ones, sees a plain body without changing.
**Rejected: decode inside `EmbeddedProxyResponse`** (the proof of concept) - mixes decoding into the adapter and its
thread hop, and the two conflicted when the hop landed on `development`.
**Rejected: decode in each reader** - a dozen readers, and a new one would forget.
**Rejected: require plugins to answer uncompressed** - a plugin that forgets gives an empty, unbilled answer with no
error.

### D2. The thread hop comes first, as a stream of its own
The hop onto the request's context moves, unchanged, from `EmbeddedProxyResponse` into `RequestContextStream`, which
wraps the plugin's body before the decoder does: plugin body, then hop, then decoder, then Core. The decoder's state is
then only touched on the request's event loop, where Core also pauses and fetches it.
**Rejected: decoder first, hop after** - a plugin emitting off the loop would run the decoder on its thread while Core
pauses it from the loop.

### D3. A gzip or deflate body is one whole compressed stream
The zlib decoder decodes one stream (`decompressConcatenated` false). At the end of the body, a stream that has not
ended fails the body; data after the stream's end fails it too. An empty body (no bytes at all) ends normally.
**Rejected: decode concatenated gzip members, as the HTTP client does** - its end then cannot tell a whole stream from
a cut one, and a plugin whose upstream broke off would be relayed and charged as complete.
**Rejected: track gzip member boundaries around the decoder** - full detection, but a gzip header and footer parser of
our own for a case upstreams rarely produce.

### D4. The encodings are the HTTP client's
`gzip`, `x-gzip`, `deflate`, `x-deflate` (zlib or raw, `ZLIB_OR_NONE`) and `snappy`, as Netty's
`HttpContentDecompressor` picks them without native libraries, case-insensitive, for a single header value.
**Rejected: also `br` and `zstd`** - native libraries Core does not carry, and HTTP origins would still not decode them.

### D5. Back-pressure through a bounded queue
One compressed chunk decodes to none or several buffers. Decoded buffers wait in an `InboundBuffer` of 16 for the
reader's demand; the plugin's body is paused while it is full and resumed when it drains. The plugin's body starts
flowing once Core reads the answer.
**Rejected: pass the reader's demand straight to the plugin's body** - `fetch(n)` would hand over the decoded output of
n compressed chunks, not n buffers, and a gzip header chunk decodes to nothing.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Plugin answer with `Content-Encoding: gzip`, `deflate`, `snappy` (and `x-` forms) | Read compressed: a streamed answer reaches the client empty, no usage | Decoded; no `Content-Encoding`, `Content-Length` | Embedded origin answer encoding |
| Plugin's gzip or deflate body cut short | Relayed as given | Fails as a broken body | Embedded origin answer encoding |
| Plugin's body of two gzip members | Relayed as given | Fails as a broken body; an HTTP origin's is decoded | Embedded origin answer encoding |
| Plugin answer in `br`, `zstd`, unknown, several values | Relayed as given | Same | Embedded origin answer encoding |

## Effect per request

None for an answer without a decoded encoding: one more wrapper object, no copy. A compressed answer: its body is
decoded once, chunk by chunk, with one copy of each compressed and each decoded chunk, the work the HTTP client does
for an HTTP origin. No Redis or blob round trip changes.

## Risks / Trade-offs

- [A plugin whose upstream sends several gzip members gets a failed answer, where an HTTP origin's is decoded] → the
  `Response` javadoc and `plugins.md` state it; such upstreams are rare, and the failure is loud.
- [A body that fails mid-stream has been partly relayed] → as for an HTTP origin whose connection breaks: the client's
  response is cut off and the plugin's answer cancelled.
- [A plugin that emits the compressed bytes from two threads at once] → the stream is corrupt and fails to decode; the
  plugin contract already forbids emitting off its context.

## Migration Plan

None.

## Code map

- `server/.../proxy/embedded/EmbeddedProxyRequest.java:toProxyResponse` - where the plugin's answer becomes a
  `ProxyResponse`; unchanged.
- `server/.../proxy/embedded/EmbeddedProxyResponse.java` constructor and `body` - builds plugin body, hop, decoder;
  takes the plugin's body once (`ScopedPlugins.ScopedResponse.body` wraps it anew on each call).
- `server/.../proxy/embedded/RequestContextStream.java` (new) - the hop from `EmbeddedProxyResponse.java:onRequestContext`
  on `development`, with `rejectionHandler` for `body()`'s promise.
- `server/.../proxy/embedded/DecodedAnswer.java:of` (new) - picks the decoder, filters the headers.
- `server/.../proxy/embedded/DecodingStream.java` (new) - decoding, queue, end-of-stream checks.
- `server/.../plugin/ScopedPlugins.java:ScopedResponse`, `ScopedReadStream` - the plugin's scope on Core's calls into
  its answer; relied on, unchanged.
- Netty `HttpContentDecompressor.java:newContentDecoder` - the encoding set and decoders mirrored;
  `JdkZlibDecoder(ZlibWrapper, int)`, `SnappyFrameDecoder`.
- Vert.x `InboundBuffer`, `ContextInternal.emit`, `ContextImpl.runOnContext` - delivery on the request's context with
  its class loader.
- `aidial-core-plugin-api/.../Response.java` - the contract's javadoc.
- Tests: `EmbeddedProxyRequestDecodingTest` (the `ProxyResponse` contract per encoding), `EmbeddedProxyResponseTest`
  (context and class loader on the decoded path), `EmbeddedOriginCompressionApiTest` (the scenarios),
  `server/src/test/.../util/TestEncodings.java` and `TestOriginPluginProvider` `X-Test-Encode`.
