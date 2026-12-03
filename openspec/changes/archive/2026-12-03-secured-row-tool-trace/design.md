# Design

## Context

Each pass hands its row to the log writer, a single thread that turns the row into one JSON line. A secured row
(a secured caller, or a pass at, below or above an `analyticsSecured` deployment) has its bodies dropped when it is
queued, before that thread runs, so its heap is freed early. The MCP pass already parses its request body to read the JSON-RPC `method` and check `params.name` against the allowed tools. It parses the answer only for
`tools/list`, and passes any other answer through, JSON or an event stream, buffering a copy for the row. A chat
completions pass merges a streamed answer into one JSON string for the row (`assembled_response`) and keeps a plain
answer as bytes; it does not parse a model's plain answer. Tool calls sit in the answer: `choices[].message.tool_calls[].function.name`,
or `delta` in a stream. Whether an MCP tool worked is in the answer too: a JSON-RPC `error`, or `result.isError: true`
in a `200`.

## Decisions

### D1. `mcp` on every MCP row, `tool_calls` on secured rows only
The MCP method and tool name are on the context of every MCP pass, so writing them costs nothing, and a row without
bodies (secured, or the writer is behind) has them too. The outcome takes one parse of an MCP answer, which is usually
small, and gives analytics a failure count the HTTP status misses: a JSON-RPC error or `isError: true` comes in a
`200`. Tool calls take a parse of every chat answer, about 108 µs for a 100 KiB answer on the single writer thread, for
names no consumer reads from an unsecured row; its bodies hold them.
**Rejected: both fields on every row** - the chat answer parse on every chat row, and `tool_calls` still cannot say
"no tools": the Responses and Anthropic Messages APIs, rows written while the writer is behind and compressed answers
have none.
**Rejected: both fields on secured rows only** - a consumer of `mcp` would have to derive the same data from the
bodies of the other rows (an event-stream parser of its own), and rows without bodies would have no tool name.

### D2. The log writer reads the trace from the response body, off the request path
A secured MCP or chat completions row keeps its response body (and `assembled_response`) when it is queued, and
drops the request body as today. The writer parses the answer, writes the two fields, and never writes the body. The
kept bytes count toward `analytics.maxPendingBodyHeapPercent` like any other waiting body; when the writer is behind,
the row is queued with no bodies, as today, and gets `mcp` without `outcome` and no `tool_calls`. The trace is worked out at the start of writing the
row and logs nothing, because nothing may log while a log entry is open.
**Rejected: parsing the answer on the request path** - one more parse of every secured answer on the worker threads
that serve requests, and the MCP pass would need a new response hook for event streams.
**Rejected: dropping the body and parsing nothing** - loses the outcome and the tool calls, which only the answer has.

### D3. The MCP method and tool name come from the parse the MCP pass already makes
The pass keeps `method` and `params.name` (as text, when they are text) on its context while it reads them, and the
row takes them from there. The request body, which holds the arguments, is still dropped when the row is queued.
**Rejected: parsing the request body again in the writer** - keeps the arguments in memory longer for nothing.

### D4. The outcome comes from the last JSON-RPC message in the answer that has `result` or `error`
In an event stream that is the answer to the POST: the notifications and server requests before it have a `method`
and neither key. A `2xx` answer without such a message (a `202` for a notification, a body that does not parse) gets
no `outcome`; a non-`2xx` answer gets none either, and `response.status` says what happened.
**Rejected: matching the message by the request's `id`** - one more value to carry from the request for a case the
MCP transport already rules out: the stream of a POST answers that POST.

### D5. Two fields, `mcp` and `tool_calls`, with names and codes only
An MCP row is one call with an outcome; a chat completion asks for several calls that have no outcome yet. So `mcp`
is an object (`method`, `tool`, `outcome`, `error_code`) and `tool_calls` a list of names in answer order, across all
choices. A name is cut at 256 characters and the list at 32 names, as span attributes are.
**Rejected: one `tools` list for both** - mixes calls made with calls asked for, and an MCP row would hold a list of
one.
**Rejected: the JSON-RPC error message** - servers echo arguments in it ("Unknown file: salary-2026.xlsx").

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| MCP row | no `mcp` | `mcp` with method, tool, and from a 2xx answer outcome and error code | MCP call in a row |
| Secured chat completions row | no trace of tool calls | `tool_calls` with the names | Tool calls in a secured row |
| Response body of a secured MCP or chat completions row | dropped when queued | kept until written, never written | MCP call in a row, Tool calls in a secured row |

## Effect per request

| | Today | After | How measured |
|---|---|---|---|
| Request path | - | unchanged (two strings kept on an MCP pass's context) | code review |
| Secured MCP or chat completions row, writer thread | ~52 µs per row | ~160 µs per row; a row that keeps the body: ~297 µs | a one-off benchmark of `GfLogStore.append`, 100 KiB answer |
| Heap while a secured row waits | no bodies | its response body, counted in `dial_analytics_log_pending_body_bytes` | `GfLogStoreTest` |
| MCP row that keeps its bodies, writer thread | - | one more parse of the answer, about 1 µs per KiB | the same benchmark |
| Other rows | - | unchanged | - |

No Redis or blob round trips.

## Risks / Trade-offs

- [A tool name can itself be telling ("fire_employee")] → Names come from the toolset or the model's tool list, not
  from the user's text. `analytics.md` says the names are kept.
- [Secured answers now wait in the heap] → They count toward the existing limit, and over it the row is written
  without a trace, as rows without bodies are today.
- [An answer the origin compressed (`Content-Encoding`) reaches the row as is and does not parse] → The row gets no
  `outcome` or `tool_calls`; `analytics.md` says so.
- [A large streamed answer is parsed twice: merged on the request path, parsed again by the writer] → Only for secured
  rows; the merge already happens today.

## Migration Plan

None. The two fields are new: `mcp` on MCP rows, `tool_calls` on secured chat completions rows; a consumer that
ignores unknown fields reads the rows as before.
Rollback: deploy the previous Core.

## Code map

- `GfLogStore.java:admit` - where a secured row drops its bodies; keep the response body of an MCP or chat
  completions row (D2). `countBodyBytes` and `release` count what it keeps.
- `ToolTrace.java` (new) - `mcp` and `toolCalls` read a row's fields, `isTraced` says which secured rows keep their
  response body, `keepAnswerOnly` marks such a row `traceOnly`.
- `GfLogStore.java:append` - reads the fields first, writes `mcp` for every MCP row and `tool_calls` for a `traceOnly`
  row (`appendToolTrace`); `withBodies` keeps the body of a `traceOnly` row out. `GfLogStore.java:truncate` cuts the names.
- `AnalyticsLogContext.java:withoutBodies` - `ToolTrace.java:keepAnswerOnly` keeps only the answer the trace reads (the merged stream of a streamed answer, nothing for a non-2xx one); `AnalyticsLogContext.java:from`
  takes the MCP method and tool name from the context.
- `AnalyticsLogContext.java:assembleStreamingChatCompletionsResponse` - how a stream is split into `data:` chunks; reuse
  its delimiter for the MCP event stream.
- `McpProxyController.java:handleRequestBody` - reads `method` and, in `keepMcpCall`, keeps it and `params.name` on
  the context (`ProxyContext.mcpMethod`, `mcpTool`) (D3). `McpProxyController.java:handleResponse` (both overloads) - where the answer is set on the context.
- `ProxyContext.java:assembledChatCompletionsResponse` - the merged stream the row already carries.
- `BaseChatCompletionController.java:completeProxyResponse` - where a chat completions row is saved.
- `GfLogStore.java:isSecured` - what makes a row secured.
- Tests to extend: `GfLogStoreTest.java`, `SecuredSubjectAnalyticsLogApiTest.java`,
  `SecuredDeploymentAnalyticsLogApiTest.java`.
