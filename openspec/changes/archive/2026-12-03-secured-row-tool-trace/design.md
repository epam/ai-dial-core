# Design

## Context

Each pass hands its row to the log writer, a single thread that turns the row into one JSON line. A secured row
(a secured caller, or a pass at, below or above an `analyticsSecured` deployment) has its bodies dropped when it is
queued, before that thread runs, so its heap is freed early. The MCP pass already parses its request body to read the JSON-RPC `method` and check `params.name` against the allowed tools. It parses the answer only for
`tools/list`, and passes any other answer through, JSON or an event stream, buffering a copy for the row. Whether an
MCP tool worked is in the answer: a JSON-RPC `error`, or `result.isError: true` in a `200`.

## Decisions

### D1. `mcp` on every MCP row
The MCP method and tool name are on the context of every MCP pass, so writing them costs nothing, and a row without
bodies (secured, or the writer is behind) has them too. The outcome takes one parse of an MCP answer, which is usually
small, and gives analytics a failure count the HTTP status misses: a JSON-RPC error or `isError: true` comes in a
`200`.
**Rejected: `mcp` on secured rows only** - a consumer would have to derive the same data from the bodies of the other
rows (an event-stream parser of its own), and rows without bodies would have no tool name.
**Dropped: `tool_calls` on secured chat completions rows** (the names of the tool calls a model asks for) - not needed
for now; a tool reached through a Core toolset already has its MCP row.

### D2. A secured row's trace is read when the row is queued
`GfLogStore.admit` parses the answer of a secured MCP row, keeps the outcome on the row, and queues it without
bodies, as any secured row. The
answer is released at once, takes nothing of `analytics.maxPendingBodyHeapPercent`, and the trace does not depend on
the writer's backlog. An answer over 4 MiB is not parsed. A row that is not secured is parsed for `mcp` by the writer,
from the body it keeps; when the writer is behind, it is queued without bodies and gets `mcp` without `outcome`.
**Rejected: keeping the secured answer in the queue for the writer** (the first version, revised after review) -
secured answers took the shared pending-body budget, so heavy secured traffic made unsecured rows lose their bodies;
over the limit a secured row lost its trace and was counted as skipped; and secured content stayed in the heap with the
backlog.
**Rejected: keeping trace-only bytes out of the budget** - leaves secured content in the heap, unbounded.
**Rejected: dropping the body and parsing nothing** - loses the outcome, which only the answer has.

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

### D5. `mcp` holds names and codes only
`mcp` is an object (`method`, `tool`, `outcome`, `error_code`). A name is cut at 256 characters, as span attributes
are.
**Rejected: the JSON-RPC error message** - servers echo arguments in it ("Unknown file: salary-2026.xlsx").

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| MCP row | no `mcp` | `mcp` with method, tool, and from a 2xx answer outcome and error code | MCP call in a row |
| Response body of a secured MCP row | dropped when queued | read for the outcome, then dropped when queued | MCP call in a row |

## Effect per request

| | Today | After | How measured |
|---|---|---|---|
| Request path, secured MCP row | - | one parse of the answer when the row is saved, about 1 µs per KiB, none over 4 MiB | a one-off benchmark of the parse |
| Request path, other rows | - | unchanged (two strings kept on an MCP pass's context) | code review |
| Heap while a secured row waits | no bodies | no bodies: the outcome only | `GfLogStoreTest` |
| MCP row that keeps its bodies, writer thread | - | one more parse of the answer, about 1 µs per KiB, none over 4 MiB | the same benchmark |
| Other rows | - | unchanged | - |

No Redis or blob round trips.

## Risks / Trade-offs

- [A tool name can itself be telling ("fire_employee")] → Names come from the toolset, not from the user's text.
  `analytics.md` says the names are kept.
- [The answer of a secured MCP row is parsed on the thread that saves it] → MCP answers are usually small, and one
  over 4 MiB is not parsed.
- [An answer the origin compressed (`Content-Encoding`) reaches the row as is and does not parse] → The row gets no
  `outcome`; `analytics.md` says so.

## Migration Plan

None. `mcp` is a new field on MCP rows; a consumer that ignores unknown fields reads the rows as before.
Rollback: deploy the previous Core.

## Code map

- `GfLogStore.java:admit` - where a secured row drops its bodies; a secured MCP row has its outcome read first (D2).
- `ToolTrace.java` (new) - `mcp` reads a row's fields, `isTraced` says which secured rows have an outcome to read,
  `readTrace` keeps it on the row (`tracedMcp`) and drops the bodies.
- `GfLogStore.java:append` - reads `mcp` first and writes it for every MCP row (`appendMcp`). `GfLogStore.java:truncate`
  cuts the names.
- `AnalyticsLogContext.java:from` takes the MCP method and tool name from the context.
- `AnalyticsLogContext.java:assembleStreamingChatCompletionsResponse` - how a stream is split into `data:` chunks; reuse
  its delimiter for the MCP event stream.
- `McpProxyController.java:handleRequestBody` - reads `method` and, in `keepMcpCall`, keeps it and `params.name` on
  the context (`ProxyContext.mcpCall`, a `McpCall` record) (D3). `McpProxyController.java:handleResponse` (both overloads) - where the answer is set on the context.
- `GfLogStore.java:isSecured` - what makes a row secured.
- Tests to extend: `GfLogStoreTest.java`, `SecuredSubjectAnalyticsLogApiTest.java`, `ToolTraceTest.java`.
