## Context

When a secured pass starts its span, Core marks that span and every ancestor span in the trace's usage record in
Redis. A pass above it learns of the mark when it reads that record for its usage, just before it writes its row on
the success path. Error rows (an answer Core gives itself, a broken stream) and MCP rows are written without that
read, so they keep their bodies. A pass started after the secured one, as a sibling or under a caller further up,
reads nothing from the record when it starts its span, so it keeps its bodies too. The root pass deletes the record
when it ends, before it writes an error row.

## Decisions

### D1. A pass is secured when its caller's span is marked as it starts its own
`startSpan` already updates the record under its lock; in the same update it reads the parent span's mark and, when
set, marks the new span and treats the pass as secured. So "down" and "up" then apply to it as to any secured pass. The
caller has seen the secured answer by then and may forward it to any later call.
**Rejected: only the direct siblings** - the mark already walks every ancestor, and a caller further up has seen
the answer too; a separate rule for one level adds code and leaves the same leak one level up.
**Rejected: holding rows until the trace ends, to cover earlier siblings** - as in analytics-secured-deployments D3.

### D2. Error and MCP rows read the record only when the read can change the row
The read is skipped when the row has no bodies anyway (a secured key, a pass already secured or marked, an error
status whose row drops the bodies) and when the pass minted no per-request key, since then no pass can be below it.
**Rejected: reading in the log writer** - it runs on one thread for every row; a Redis read there stalls all of them.

### D3. The root deletes its record only after its error row has read it
The deployment and MCP passes end their span after the row's read completes, not as they answer.
**Rejected: deleting and reading in one call** - `endSpan` would return data, and only the root deletes.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A call started after a secured one under the same caller, or under a caller further up | Bodies written | No bodies | Secured deployments |
| Error row with bodies, and MCP row, of a pass above a secured one | Bodies written | No bodies | Secured deployments |

## Effect per request

| Case | Today | After |
|---|---|---|
| `startSpan` | One locked read-modify-write | The same, plus one map lookup |
| Error row with bodies of a pass with a per-request key, not secured | No read | One Redis `GET` |
| MCP row of a toolset with `forwardPerRequestKey`, not secured | No read | One Redis `GET` |
| Every other row | Unchanged | Unchanged |

Measured by reading the code paths; no benchmark.

## Risks / Trade-offs

- [Concurrent calls] → a sibling that starts while the secured call is still starting may or may not be covered,
  depending on which update takes the lock first; documented as "started before".
- [A broader flag] → once a secured call has run, the rest of the conversation's calls lose their bodies too. That is
  the point; to keep them, call the secured deployment from a pass of its own.

## Migration Plan

None: no stored record or config changes shape.

## Code map

- `server/src/main/java/com/epam/aidial/core/server/token/TokenStatsTracker.java:TraceContext.addSpan` - reads the
  parent span's `securedBelow`; `startSpan` passes it to the context; `readSecuredBelow` is the new read.
- `server/src/main/java/com/epam/aidial/core/server/ProxyContext.java:isAnalyticsSecured` - includes the caller's mark.
- `server/src/main/java/com/epam/aidial/core/server/controller/BaseInterceptorController.java:handle` - mints its key
  before `startSpan`; sets the key's flag after it.
- `server/src/main/java/com/epam/aidial/core/server/controller/BaseDeploymentPostController.java:respond`,
  `finalizeRequest`, `saveBrokenStreamRow` - the error row reads first; `endSpan` waits for it.
- `server/src/main/java/com/epam/aidial/core/server/controller/McpProxyController.java:handleResponse`, `respond`,
  `finalizeRequest` - the same for MCP rows.
- `server/src/main/java/com/epam/aidial/core/server/log/LogStore.java:saveErrorResponse` - the body decision, shared.
