# Design

## Context

`Proxy.handleRequest` checks `Content-Length` against the size limits right after the HTTP version and method checks,
before the path is decoded and before any controller, credential check or analytics context exists. It answers `413`
with a fixed plain-text body and returns. Core answers its other early errors on the Anthropic routes in plain text too.
The span of the request already exists at that point: Vert.x opens it before `handleRequest`, names it after the route
template and ends it with `http.status_code` `413`, and `handleRequest` reads its context to put the trace headers on
the answer.

## Decisions

### D1. Plain text with the Anthropic wording, still `413`, only on the Anthropic routes

The body on a path that starts with `/anthropic/` (repeated leading slashes counting as one, as routing counts them)
is `prompt is too long: request body <length> bytes > <limit> maximum`. Measured with Claude Code 2.1.332: a
plain-text `413` with this body makes it compact and succeed, as a JSON Anthropic error does. With a JSON `400`,
versions 2.1.221 to 2.1.268 stop with "Prompt is too long" instead, which still tells the user what to do.

**Rejected: an Anthropic JSON error body** - Core answers no other early error in that shape, and the client reads the
phrase from plain text.
**Rejected: `400` in place of `413`** - `413` is the right status, clients and proxies know it, and Claude Code
compacts on it.
**Rejected: the same wording on every route** - "prompt is too long" means nothing to OpenAI-protocol clients or to a
file upload.

### D2. One WARN line per rejection, with the raw path

The line holds the method, the path as received (not decoded), the checked `Content-Length`, the limit and the trace
id when the span context is valid. A rejection comes from an oversized request, not from load, so from ordinary
clients the lines are rare; Risks / Trade-offs covers a client that sends them on purpose.

**Rejected: the route template instead of the path** - routes are matched only later, and the path is what an
operator searches for.
**Rejected: the size and the limit on the request's span** - the span already shows the `413` and the route, and the
WARN line carries its trace id.
**Rejected: an analytics record** - it needs the deployment and the caller, which Core resolves only after this check;
that is a larger change (out of scope).

## Differences from today

| What                                    | Today                       | After                                                                 | Requirement              |
|-----------------------------------------|-----------------------------|-----------------------------------------------------------------------|--------------------------|
| Body of the early `413` on the Anthropic routes | `Request body is too large` | `prompt is too long: request body <length> bytes > <limit> maximum` | Size rejection body      |
| Log line for the early `413`            | none                        | one WARN line: method, raw path, checked `Content-Length`, limit, trace id | Size rejection is logged |

## Effect per request

None for requests within the limits: the new code runs only on the rejection branch.

## Risks / Trade-offs

- The check runs before credentials, so any client can make Core write one WARN line per request by sending a large
  `Content-Length` and no body. Each line costs that client a request, as a line of an ingress access log does, and
  its path is at most the HTTP request line (4096 bytes by default in Vert.x).
- The numbers in the Anthropic body are bytes, where Anthropic's own message gives tokens. A client that reads them
  as token counts gets a wrong gap; Claude Code compacts on the phrase.

## Migration Plan

None.

## Code map

- `Proxy.java:handleRequest` - the two `413` branches (uploads and other bodies) call one new private method,
  `rejectTooLarge`, that logs the WARN line and answers with the body of D1.
- `RouteTemplate.java:LLM_MESSAGES_API`, `LLM_MESSAGES_API_COUNT_TOKENS`, `LLM_ANTHROPIC_MODEL`, `LLM_ANTHROPIC_MODELS`,
  `ANTHROPIC_OAUTH_USAGE` - every Anthropic route matches `^/+anthropic/`; the new method uses the same prefix.
- Tests: `ResourceApiTest.java:testMaxContentSize` (the body on other routes stays, through the real server). The new
  tests go to `ProxyTest.java`, which already covers both `413` branches with a mocked request: there the limit is
  `1024` as in the spec scenarios, and no test sends a 64 MiB body. The WARN line is read with
  `JsonLogCapture.java:attach`, as other server tests capture log lines.
