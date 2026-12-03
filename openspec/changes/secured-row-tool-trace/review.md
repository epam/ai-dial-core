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
- The API tests read the trace with `ToolTrace.of` on the captured row; the written JSON (no error message, no body)
  is checked in `GfLogStoreTest`.

## Not done

- An MCP or chat completions answer the origin compressed does not parse, so its row gets no `outcome` or
  `tool_calls` (documented).
- Responses API, Anthropic Messages API and background jobs, as the proposal scopes out.
