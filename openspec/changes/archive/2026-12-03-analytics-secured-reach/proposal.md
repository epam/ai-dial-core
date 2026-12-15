## Why

A review of the secured deployments change (PR #2430) asked to close two gaps it left documented: the error rows and
MCP rows of a pass above a secured call keep their bodies, and so does a call its caller makes after the secured one,
though the caller has by then seen the secured answer and may forward it.

## What Changes

- The error rows (an error answer Core gives itself, a broken stream) and the MCP rows of a pass above a secured pass
  are written without bodies, as its other rows are.
- A pass whose caller's span is already marked by a secured pass when it starts is itself a secured pass: its row has no
  bodies, and the passes below it and above it follow the rule as for any secured pass. This covers a sibling, and the
  calls of any caller further up, made after the secured call started.
- Still not reached: siblings started before the secured call, rows written before it started, untraced requests.

## Capabilities

### Modified Capabilities
- `analytics-log`: requirement "Secured deployments".

## Impact

- Review of PR #2430 (`docs/dynamic-settings/analytics.md`, "Rows the rule does not reach"): covers the error and MCP
  rows and the later siblings; leaves out earlier siblings, rows already written and untraced requests.
- Supersedes: analytics-secured-deployments D3 (siblings were not covered).
- Server: `TokenStatsTracker`, `ProxyContext`, `BaseDeploymentPostController`, `McpProxyController`,
  `BaseInterceptorController`, `LogStore`. No new setting, config field or stored record.
- Per request: one more Redis read for an error row with bodies and for an MCP row of a toolset that gets a per-request
  key, when the pass is not already secured.
- Docs: `docs/dynamic-settings/analytics.md`.
