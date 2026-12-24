# Proposal

## Why

A secured row (a secured caller, or a pass at, below or above an `analyticsSecured` deployment) has no bodies, so it
no longer says which MCP tools an agent used or whether they worked. Analytics for sensitive users and agents needs
that trace, without the tools' inputs and outputs.

## What Changes

- Every MCP row, secured or not, gets a new field, `mcp`:
  - the JSON-RPC `method` of the request, for example `tools/call`;
  - the `tool` name, from `params.name` of a `tools/call`;
  - the `outcome`: `success`, `tool_error` (a result with `isError: true`) or `error` (a JSON-RPC error), and the
    JSON-RPC `error_code` for an error, for a 2xx answer of at most 4 MiB.

  The JSON-RPC error message, the arguments and the result are never written. A row that keeps its bodies gets `mcp`
  too: the method and tool name are already on the context, and the outcome fixes the analytics "failed" count, which
  reads only the HTTP status and misses a JSON-RPC error or a tool error answered with `200`.

Out of scope:
- The tool calls a model asks for in a chat completion (`tool_calls` names on secured chat rows): dropped from this
  change, not needed for now.
- The Responses API and the Anthropic Messages API (`function_call`, `mcp_call` and `tool_use` items). Background
  Responses jobs are left out with them.
- Tool names and outcomes in OpenTelemetry spans.
- The outcome of rows that are not secured and lose their bodies because the log writer is behind, and of alias and
  router rows. Their MCP rows get `mcp` without `outcome`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: a new requirement, "MCP call in a row".

## Impact

- Motivation: issue #2425. The owner asked to keep "a trace of which tools were called and their status (success or
  failure), but not the values of their inputs and outputs" for secured users. This change covers MCP tools (name and
  outcome) and leaves out the APIs listed above.
- Depends on PR #2430 (`analytics-secured-deployments`, stacked on PR #2388 `secured-subject`), which must merge
  first: this change works on the rows those changes secure.
- Server: the MCP pass keeps the method and tool name it already parses. A secured MCP row has its outcome read from
  its answer when it is queued, then drops its bodies as today. The log writer writes `mcp` on every MCP row.
- Docs: `docs/dynamic-settings/analytics.md`, `docs/dynamic-settings/keys.md` (what a secured row keeps).
- Per request: one parse of the answer of a secured MCP row when it is saved; MCP answers are usually small. The log
  writer also parses the answer of every MCP row that keeps its bodies.
