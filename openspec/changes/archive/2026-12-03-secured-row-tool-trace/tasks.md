# Tasks

## 1. MCP rows

- [x] 1.1 Add tests to `SecuredSubjectAnalyticsLogApiTest.java` for `Secured tool call that succeeds`, `Secured tool
      call with a tool error`, `Secured tool call with a JSON-RPC error`, `Secured tool call answered as an event
      stream`, `Secured MCP call that is not a tool call`, `Secured tool call refused by the toolset's origin` and `Tool
      call row that keeps its bodies`. They read the row's MCP method and tool name from the captured row and the written
      fields from `GfLogStore` output (see 1.4). Verify they fail before 1.2.
- [x] 1.2 Keep the JSON-RPC `method` and `params.name` (text only) on the MCP pass's context in
      `McpProxyController.java:handleRequestBody`, and carry them into the row in `AnalyticsLogContext.java:from`;
      verify the method and tool name assertions of 1.1 pass.
- [x] 1.3 In `GfLogStore.java:admit`, queue a secured MCP row with its response body and without its request body
      (count the kept bytes); verify in `GfLogStoreTest.java` that the pending gauge counts them and drops back to 0
      after the row is written, and that `MCP row while the log writer is behind` holds.
- [x] 1.4 Work out the MCP outcome in `GfLogStore.java:doSave` before the log entry starts (JSON answer, or the last
      `data:` message of an event stream with `result` or `error`; `2xx` only), and write `mcp` in
      `GfLogStore.java:append`; verify in `GfLogStoreTest.java` the written JSON for each outcome, that no
      `response.body` and no error message is written, and that the tests of 1.1 pass.
- [x] 1.5 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests
      "*SecuredSubjectAnalyticsLogApiTest" --tests "*SecuredDeploymentAnalyticsLogApiTest" --tests "*GfLogStoreTest"
      --tests "*LogStoreTest" --tests "*ToolSetMcpProxyControllerTest"`; verify all pass.

## 2. Chat completions rows

- [x] 2.1 Add tests for `Secured chat completion that calls tools`, `Secured streamed chat completion that calls a
      tool`, `Secured chat completion with many tool calls` and `Secured chat completion without tool calls` to
      `SecuredSubjectAnalyticsLogApiTest.java`, and `Secured agent calls a model` to
      `SecuredDeploymentAnalyticsLogApiTest.java`; verify they fail before 2.2.
- [x] 2.2 In `GfLogStore.java:admit`, keep the response body and `assembled_response` of a secured chat completions
      row; in `doSave`, read the tool call names from `assembled_response` when there is one, else from the response
      body (all choices, in order, 32 names of at most 256 characters); write `tool_calls` in `append`. Verify the
      tests of 2.1 and new `GfLogStoreTest.java` cases pass, and that no `response.body` or `assembled_response` is
      written.
- [x] 2.3 Measure the writer cost: in `GfLogStoreTest.java`, write 10,000 secured chat completions rows with a 100 KiB
      answer before and after the change and record the time per row in review.md; verify it is under the time the
      writer spends on a row that keeps the same body.
- [x] 2.4 Run the checks of 1.5; verify all pass, `Key not secured` and `Secured key` of `analytics-log` included.

## 3. Docs

- [x] 3.1 In `docs/dynamic-settings/analytics.md`, describe `mcp` and `tool_calls` under "Secured deployments" and
      the secured-caller section (what a secured row keeps, that tool names are kept, which APIs are not covered); in
      `docs/dynamic-settings/keys.md`, say a secured key's rows keep the tool trace. Verify the links resolve and
      `npx -y @fission-ai/openspec@1.14.3 validate --all --strict` passes.

## 4. `mcp` on every MCP row

- [x] 4.1 Split `ToolTrace.of` into `ToolTrace.mcp` (every row with an MCP method; the outcome from a 2xx answer the
      row still has) and `ToolTrace.toolCalls`; in `GfLogStore.java:append`, write `mcp` for every MCP row and
      `tool_calls` only for a row `admit` marked `traceOnly`. Verify in `ToolTraceTest.java`, `GfLogStoreTest.java`
      and `SecuredSubjectAnalyticsLogApiTest.java` that `Tool call row that keeps its bodies`, `MCP row while the log
      writer is behind` and `Chat completion row that keeps its bodies` hold.
- [x] 4.2 Update `docs/dynamic-settings/analytics.md` and `keys.md`; run the checks of 1.5.

## 5. Review fixes

- [x] 5.1 Read the trace of a secured row in `GfLogStore.java:admit` (`ToolTrace.readTrace`) and queue it without
      bodies, so it takes nothing of the pending-body budget and keeps its outcome while the writer is behind; do not
      parse an answer over 4 MiB. Verify in `GfLogStoreTest.java` and `ToolTraceTest.java`.
- [x] 5.2 Drop `tool_calls` (tasks 2.x): remove it from `ToolTrace`, `GfLogStore`, the tests, the docs and the spec.
      Run the checks of 1.5.

## Workflow follow-up

- Open a draft PR with `proposal.md` and the spec delta for review before applying, stacked on PR #2430.
- After apply: review.md, archive, `validate --specs --strict`, one commit.
