## What shipped

- A pass started while its caller's span is already marked by a secured pass is secured; the deployment and interceptor
  keys take the flag after the span starts.
- Error rows that keep bodies, broken-stream rows and MCP rows read the trace record first; the root ends its span after
  that read.
- Docs: `docs/dynamic-settings/analytics.md`, "Down and up the call chain" and "Rows the rule does not reach".

## Verification

- `checkstyleMain checkstyleTest`: pass.
- `SecuredDeploymentAnalyticsLogApiTest`, `TokenStatsTrackerTest`, `ErrorRowsApiTest`, `ErrorRowsDisabledApiTest`,
  `ProxyContextTest`, `GfLogStoreTest`, `SecuredSubjectAnalyticsLogApiTest`, and 21 MCP, interceptor, router, alias,
  embedded-call, Responses and Messages API classes: pass. With the read turned off, the broken-stream and MCP tests fail.

## Drift from design.md

None.

## Not done

None.
