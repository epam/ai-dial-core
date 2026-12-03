# Review

## What shipped

- A secured MCP row has `mcp` (`method`, `tool` of a `tools/call`, `outcome` and `error_code` from a `2xx` JSON-RPC
  answer, JSON or event stream); a secured chat completions row has `tool_calls`, the names of the answer's tool calls
  (at most 32, cut at 256 characters). Arguments, results, call ids and error messages are never written.
- A secured MCP or chat completions row keeps its response body in the log writer's queue, counted toward the pending
  limit, and drops its request body when queued. Over the limit it gets no trace.
- Docs: `docs/dynamic-settings/analytics.md` ("Tool trace in secured rows", linked from the secured-caller and
  secured-deployment sections), `docs/dynamic-settings/keys.md`.

## Verification

- `checkstyleMain checkstyleTest`: pass.
- `SecuredSubjectAnalyticsLogApiTest`, `SecuredDeploymentAnalyticsLogApiTest`, `GfLogStoreTest`, `LogStoreTest`,
  `ToolTraceTest`, `ToolSetMcpProxyControllerTest`: pass.
- With `ToolTrace.of` forced to null, the new trace tests of the two API test classes fail, and the scenarios that
  expect no trace pass.
- Writer cost, `GfLogStore.append` of a chat completions row with a 100 KiB answer and one tool call, 10,000 rows:
  secured before the change ~52 µs per row, secured after ~160 µs, a row that keeps the body ~297 µs.
- `openspec validate --all --strict`: pass.

## Drift from design.md

- The trace is worked out at the start of `GfLogStore.append`, not in `doSave` before the log entry opens; the trace
  code logs nothing, which is what the rule needs. design.md D2 and the Code map are updated.
- The parsing lives in a new class, `ToolTrace`, with its own unit test, `ToolTraceTest`.
- The writer-cost measurement (task 2.3) was a one-off benchmark, not a test kept in `GfLogStoreTest`: a timing
  assertion would be flaky in CI.
- The API tests read the fields with `ToolTrace.mcp` and `ToolTrace.toolCalls` on the captured row; the written JSON (no error message, no body)
  is checked in `GfLogStoreTest`.

- After the archive, D1 was revised (tasks section 4): `mcp` is written on every MCP row, because the analytics
  "failed" count reads only the HTTP status and misses a JSON-RPC error or a tool error answered with `200`, and the
  method and tool name cost nothing. `tool_calls` stays on secured rows: no consumer reads it from an unsecured row,
  and parsing every chat answer would cost the writer about a third more per row. The requirement was split into "MCP
  call in a row" and "Tool calls in a secured row". A secured row is now decided in `GfLogStore.isSecured` (merged
  from `feat/issue-2425`), so `admit` marks the row it keeps the answer of `traceOnly`.

## Not done

- An MCP or chat completions answer the origin compressed does not parse, so its row gets no `outcome` or
  `tool_calls` (documented).
- Responses API, Anthropic Messages API and background jobs, as the proposal scopes out.
