# Spec Delta

## ADDED Requirements

### Requirement: Tool trace in a secured row
Core SHALL write a secured row (a secured caller's, or a row "Secured deployments" names) with `mcp` for an MCP pass
and `tool_calls` for a chat completions pass, unless the log writer is behind. `mcp` SHALL hold the JSON-RPC `method`,
the `tool` name of a `tools/call`, and from a 2xx answer the `outcome` and an error's `error_code`. `tool_calls` SHALL
list the names of the answer's tool calls. Neither field SHALL hold arguments, results or error messages.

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

#### Scenario: Secured chat completion that calls tools
- **WHEN** a secured caller sends model `m` a chat completion, and `m` answers with tool calls of `search` and then
  `lookup`
- **THEN** `m`'s row has `tool_calls` `["search", "lookup"]` and no `request.body`, `response.body` or
  `assembled_response`

#### Scenario: Secured streamed chat completion that calls a tool
- **WHEN** a secured caller sends model `m` a streamed chat completion, and `m` streams a tool call of `search`
- **THEN** `m`'s row has `tool_calls` `["search"]` and no `assembled_response`

#### Scenario: Secured chat completion with many tool calls
- **WHEN** a secured caller sends model `m` a chat completion, and `m` answers with 40 tool calls
- **THEN** `m`'s row has `tool_calls` with the names of the first 32

#### Scenario: Secured chat completion without tool calls
- **WHEN** a secured caller sends model `m` a chat completion, and `m` answers with text only
- **THEN** `m`'s row has no `tool_calls`

#### Scenario: Secured agent calls a model
- **WHEN** application `agent` has `analyticsSecured: true`, a caller that is not secured calls it, and `agent` calls
  model `m` with its per-request key, and `m` answers with a tool call of `search`
- **THEN** `agent`'s row and `m`'s row have no bodies, and `m`'s row has `tool_calls` `["search"]`

#### Scenario: Row that keeps its bodies
- **WHEN** a caller that is not secured sends toolset `t` a `tools/call` of tool `search`, and no deployment of the
  trace has `analyticsSecured: true`
- **THEN** `t`'s row has its `request.body` and `response.body`, and no `mcp`

#### Scenario: Secured row while the log writer is behind
- **WHEN** the bodies waiting to be written reach the limit, and a secured caller's `tools/call` of tool `search`
  writes its row
- **THEN** the row has no `mcp`, no `request.body` and no `response.body`
