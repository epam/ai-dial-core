# Spec Delta

## ADDED Requirements

### Requirement: MCP call in a row
Core SHALL write every MCP row with `mcp`, secured or not, with or without bodies. `mcp` SHALL hold the JSON-RPC
`method`, the `tool` name of a `tools/call`, and, for a 2xx answer of at most 4 MiB that a secured row had or that the
row keeps, the `outcome` and an error's `error_code`. A secured row SHALL have its outcome read when it is queued, so
it does not depend on the log writer. It SHALL NOT hold arguments, results or error messages.

#### Scenario: Secured tool call that succeeds
- **WHEN** a secured caller sends toolset `t` `{"method": "tools/call", "params": {"name": "search", "arguments":
  {"q": "board minutes"}}}` and `t` answers `200` with a `result` that has no `isError: true`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`, no `request.body`
  and no `response.body`

#### Scenario: Secured tool call with a tool error
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with a `result`
  that has `isError: true`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "tool_error"}`

#### Scenario: Secured tool call with a JSON-RPC error
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with
  `{"error": {"code": -32602, "message": "Unknown tool: search"}}`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "error", "error_code": -32602}`,
  and the row holds no error message

#### Scenario: Secured tool call answered as an event stream
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `200` with
  `text/event-stream`, a progress notification and then a message with a `result`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`

#### Scenario: Secured MCP call that is not a tool call
- **WHEN** a secured caller sends toolset `t` `{"method": "tools/list"}` and `t` answers `200` with a `result`
- **THEN** `t`'s row has `mcp` `{"method": "tools/list", "outcome": "success"}`

#### Scenario: Secured tool call refused by the toolset's origin
- **WHEN** a secured caller sends toolset `t` a `tools/call` of tool `search`, and `t` answers `500`
- **THEN** `t`'s row has `mcp` `{"method": "tools/call", "tool": "search"}` and `response.status` `500`

#### Scenario: Tool call row that keeps its bodies
- **WHEN** a caller that is not secured sends toolset `t` a `tools/call` of tool `search`, no deployment of the trace
  has `analyticsSecured: true`, and `t` answers `200` with a `result`
- **THEN** `t`'s row has its `request.body` and `response.body`, and `mcp`
  `{"method": "tools/call", "tool": "search", "outcome": "success"}`

#### Scenario: MCP row while the log writer is behind
- **WHEN** the bodies waiting to be written reach the limit, and a caller that is not secured sends a `tools/call` of
  tool `search`
- **THEN** the row has `mcp` `{"method": "tools/call", "tool": "search"}`, no `request.body` and no `response.body`

#### Scenario: Secured MCP row while the log writer is behind
- **WHEN** the bodies waiting to be written reach the limit, and a secured caller sends a `tools/call` of tool
  `search` that `t` answers `200` with a `result`
- **THEN** the row has `mcp` `{"method": "tools/call", "tool": "search", "outcome": "success"}`, and the row is not
  counted in `dial_analytics_log_bodies_skipped_total`
