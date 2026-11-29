# Proposal

## Why

Core rejects a request body above `resources.maxSize` (or `storage.maxUploadedFileSize` for uploads) before routing
and logging, with a plain `413 Request body is too large`. Two things follow.

- Nothing explains it. The rejection leaves no log line and no analytics record, and the request's span shows only the
  `413` and the route, not the size or the limit. On a production installation, oversized requests from long
  coding-agent sessions were found only by matching the HTTP server counters with the sizes of the requests before
  them.
- A coding agent cannot recover from it. Measured with Claude Code against a local mock of the Messages API: on a
  `413` with the body `Request body is too large`, Claude Code stops the session with "Request too large ... compact
  the conversation". On a `413` whose plain-text body starts with `prompt is too long`, Claude Code 2.1.332
  compacts the conversation on its own, drops its images, sends the turn again, and the turn succeeds. (On a JSON
  `400` with the same words, 2.1.269 is the first version that compacts on its own.)

## What Changes

- On the Anthropic API routes (a path that starts with `/anthropic/`, repeated leading slashes counting as one), the
  body of this `413` becomes `prompt is too long: request body <length> bytes > <limit> maximum`. Still plain text,
  still `413`.
- Every such `413`, on any route, logs one WARN line with the method, the path, the checked `Content-Length`, the
  limit and the trace id when the request has one.
- Docs: none; the static settings in `README.md` already describe both limits.

Out of scope:

- Any other route's body, and the status code.
- The same wording for size limits of an origin (the image limit of a model, its context window): adapters and
  translators answer those, and Core relays them.
- An analytics record for the rejection, and the size or the limit on the request's span: the span already shows the
  `413` and the route, and the log line carries its trace id.
- The `413` that `VertxHostDelegate` answers to a plugin's in-process call over the size limit: it goes to the plugin,
  which decides what its own client sees.

## Capabilities

Modified: `request-routing` ("Request body size limit": its body moves to a new requirement). Added there: "Size
rejection body" and "Size rejection is logged".

## Impact

No issue. Motivated by the production finding and the measurement above; covers the body on the Anthropic routes and
the log line, and leaves out an analytics record for the rejection.

Related: the same wording for an origin's size limits in the Anthropic Messages translators of epam/ai-dial-sdk#505
and epam/ai-dial-model-provider-plugin#17. Neither change depends on the other.

Code: `server` (`Proxy`). No new setting, dependency or stored record.
