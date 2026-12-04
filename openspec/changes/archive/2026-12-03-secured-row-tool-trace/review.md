# Review

## What shipped

- Every MCP row has `mcp` (`method`, `tool` of a `tools/call`, and `outcome` and `error_code` from a `2xx` JSON-RPC
  answer of at most 4 MiB, JSON or event stream). Arguments, results and error messages are never written.
- A secured MCP row has its outcome read from its answer when it is queued, and is queued without bodies.
- Docs: `docs/dynamic-settings/analytics.md` ("Tool trace", linked from the secured-caller and secured-deployment
  sections), `docs/dynamic-settings/keys.md`.

## Verification

- `checkstyleMain checkstyleTest`: pass.
- `SecuredSubjectAnalyticsLogApiTest`, `SecuredDeploymentAnalyticsLogApiTest`, `GfLogStoreTest`, `LogStoreTest`,
  `ToolTraceTest`, `ToolSetMcpProxyControllerTest`: pass; after the review fixes and the `tool_calls` removal, the
  `log.*` tests and the two API test classes again.
- With `ToolTrace.of` forced to null, the new trace tests of the two API test classes fail, and the scenarios that
  expect no trace pass.
- `openspec validate --all --strict`: pass.

## Drift from design.md

- The trace is worked out at the start of `GfLogStore.append`, not in `doSave` before the log entry opens; the trace
  code logs nothing, which is what the rule needs. design.md D2 and the Code map are updated.
- The parsing lives in a new class, `ToolTrace`, with its own unit test, `ToolTraceTest`.
- The writer-cost measurement (task 2.3) was a one-off benchmark, not a test kept in `GfLogStoreTest`: a timing
  assertion would be flaky in CI.
- The API tests read `mcp` with `ToolTrace.mcp` on the captured row; the written JSON (no error message, no body) is
  checked in `GfLogStoreTest`.
- After the archive, D1 was revised (tasks section 4): `mcp` is written on every MCP row, because the analytics
  "failed" count reads only the HTTP status and misses a JSON-RPC error or a tool error answered with `200`, and the
  method and tool name cost nothing. A secured row is now decided in `GfLogStore.isSecured` (merged from
  `feat/issue-2425`).
- `tool_calls` (the names of the tool calls in a secured chat completions row) was implemented and then dropped:
  not needed for now. The requirement "Tool calls in a secured row" was removed from the spec.
- After review, the secured answer is no longer kept in the queue for the writer (design.md D2): it took the shared
  pending-body budget, lost the trace while the writer was behind, and kept secured content in the heap. `admit` reads
  the outcome and drops the bodies (`ToolTrace.readTrace`, replacing `keepAnswerOnly` and `traceOnly`). Answers over
  4 MiB are not parsed.

## Not done

- An MCP answer the origin compressed does not parse, so its row gets no `outcome` (documented).
- JSON-RPC batch requests (removed from MCP in 2025-06-18) get no `mcp`. Separately, and before this change, a batch
  is not checked against a toolset's allowed tools (`McpProxyController.isToolCallAllowed`); not changed here.
- Responses API, Anthropic Messages API and background jobs, as the proposal scopes out.
