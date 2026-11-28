# Proposal

## Why

Core rejects a request body above `resources.maxSize` (or `storage.maxUploadedFileSize` for uploads) before routing,
logging and tracing, with a plain `413 Request body is too large`. Two things follow.

- Nothing records it. The rejection leaves no log line, no analytics record and no span, so an operator sees it only
  in the HTTP server counters. On a production installation, oversized requests from long coding-agent sessions were
  found only by matching those counters with the sizes of the requests before them.
- A coding agent cannot recover from it. Measured with Claude Code against a local mock of the Messages API: on a
  `413` with the body `Request body is too large`, Claude Code stops the session with "Request too large ... compact
  the conversation". On a `413` whose plain-text body starts with `prompt is too long`, Claude Code 2.1.332
  compacts the conversation on its own, drops its images, sends the turn again, and the turn succeeds. (On a JSON
  `400` with the same words, 2.1.269 is the first version that compacts on its own.)

## What Changes

- On the Anthropic API routes (a path that starts with `/anthropic/`), the body of this `413` becomes
  `prompt is too long: request body <length> bytes > <limit> maximum`. Still plain text, still `413`.
- Every such `413`, on any route, logs one WARN line with the method, the path, the checked `Content-Length`, the
  limit and the trace id when the request has one.
- Docs: none; the static settings in `README.md` already describe both limits.

Out of scope:

- Any other route's body, and the status code.
- The same wording for size limits of an origin (the image limit of a model, its context window): adapters and
  translators answer those, and Core relays them.
- A span or an analytics record for the rejection.

## Capabilities

Modified: `request-routing` ("Request body size limit": its body moves to a new requirement). Added there: "Size
rejection body" and "Size rejection is logged".

## Impact

No issue. Motivated by the production finding and the measurement above; covers the body on the Anthropic routes and
the log line, and leaves out spans and analytics records for the rejection.

Related: the same wording for an origin's size limits in the Anthropic Messages translators of epam/ai-dial-sdk#505
and epam/ai-dial-model-provider-plugin#17. Neither change depends on the other.

Code: `server` (`Proxy`). No new setting, dependency or stored record.
