# Proposal

## Why

A secured row (a secured caller, or a pass at, below or above an `analyticsSecured` deployment) has no bodies, so it
no longer says which tools an agent used or whether they worked. Analytics for sensitive users and agents needs that
trace, without the tools' inputs and outputs.

## What Changes

- Every MCP row, secured or not, gets a new field, `mcp`:
  - the JSON-RPC `method` of the request, for example `tools/call`;
  - the `tool` name, from `params.name` of a `tools/call`;
  - the `outcome`: `success`, `tool_error` (a result with `isError: true`) or `error` (a JSON-RPC error), and the
    JSON-RPC `error_code` for an error, when the row still has a 2xx answer.

  The JSON-RPC error message, the arguments and the result are never written. A row that keeps its bodies gets `mcp`
  too: the method and tool name are already on the context, and the outcome fixes the analytics "failed" count, which
  reads only the HTTP status and misses a JSON-RPC error or a tool error answered with `200`.
- A chat completions row written without bodies because it is secured gets a new field, `tool_calls`: the names of the
  tool calls in the answer, in order, for a streamed answer too. Their ids and arguments are never written.
- A chat completions row that keeps its bodies gets no `tool_calls`: the bodies hold them, no consumer reads them, and
  a parse of every chat answer would cost the single log writer thread about a third more per row.

Out of scope:
- The Responses API and the Anthropic Messages API (`function_call`, `mcp_call` and `tool_use` items). Background
  Responses jobs are left out with them.
- Whether a function tool succeeded. The caller sends the result back as a `tool` message, which has no status.
- Tool names and outcomes in OpenTelemetry spans.
- `tool_calls` for rows that lose their bodies because the log writer is behind, alias rows and router rows. Their MCP
  rows get `mcp` without `outcome`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: two new requirements, "MCP call in a row" and "Tool calls in a secured row".

## Impact

- Motivation: issue #2425. The owner asked to keep "a trace of which tools were called and their status (success or
  failure), but not the values of their inputs and outputs" for secured users. This change covers MCP tools (name and
  outcome) and the tool calls in a chat completion (names). It leaves out the APIs listed above.
- Depends on PR #2430 (`analytics-secured-deployments`, stacked on PR #2388 `secured-subject`), which must merge
  first: this change works on the rows those changes secure.
- Server: the MCP pass keeps the method and tool name it already parses. A secured row keeps its response body until
  the log writer has read the outcome or the tool calls from it. The log writer writes `mcp` on every MCP row and
  `tool_calls` on a secured chat completions row.
- Docs: `docs/dynamic-settings/analytics.md`, `docs/dynamic-settings/keys.md` (what a secured row keeps).
- Per request: none on the request path. For a secured MCP or chat completions row, the response body waits in the
  log writer's queue instead of being dropped, and the log writer parses it once. The log writer also parses the
  answer of every MCP row that keeps its bodies.
