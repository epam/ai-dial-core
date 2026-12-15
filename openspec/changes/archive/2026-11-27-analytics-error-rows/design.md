# Design

## Context

When Core answers an error itself (a refusal, an unknown deployment, a bad body, a request that used up its upstreams, an
origin it cannot reach), the controller ends the response through one of its `respond(...)` helpers, and Core logs
`Responding with error` at WARN. The helpers write no analytics row, so these failures are in the monitoring log and not in
analytics. Feature calls, the MCP proxy and routes answer their errors the same way, through helpers of their own. When an
origin breaks a stream after its headers, Core logs `Can't send response to client`; for a model it writes the row only if it
can still read the origin's stream to its end, and for an application it writes none. Today a row is written when a pass
ends with a success or a relayed answer, and a helper's error answer ends a pass that has relayed nothing.

## Decisions

### D1. The row is written in each `respond(...)` helper, right after the answer

Every error answer of these controllers ends in a helper, so one line in each covers the used-up upstreams, the connect
failures and Core's own refusals. After `context.respond(...)` the response carries the status the client got. The rule
(the setting, POST only, the status, the bodies) lives once, in `LogStore`; the helpers only call it. The MCP helper that
relays the origin's answer is not hooked, because its callers already save that pass's row. A route refused for missing
permissions answers without a helper, so the same call follows that one answer.

**Rejected: a hook where Core picks the next upstream** - it covers the used-up upstreams only; refusals and connect
failures never pass there. It was the first draft.

**Rejected: a hook in the shared `respond` of the request context** - every controller reaches it, including the MCP relay
of an origin's answer, which has its row already.

**Rejected: a hook in `finalizeRequest()`** - it runs before the status is set, so the row would carry the wrong
`response.status`.

**Rejected: a row at each of the roughly 40 places that answer an error** - easy to miss one, hard to review.

### D2. Every helper answer outside 200-299 gets a row, whatever the failure

That is the condition under which Core logs `Responding with error`, so the analytics log matches the monitoring log, and an
error answer added to a helper later is covered with no change here.

**Rejected: only a request that used up its upstreams after a `429`, `502`, `503` or `504`, and had no decision** - the
first draft; it left Core's own refusals out and kept the last origin status on every request.

### D3. A broken stream writes its row where Core sees the break

For a model, the row is saved when reading the origin's stream to its end fails; the existing save runs when that read
succeeds, so the two never both happen. For an application, the row is saved after Core resets the origin request. A
Responses request with `background: true` whose job is recorded writes no row here, because the job's poller writes its
terminal row. The flag that says so is set before the job is saved and cleared if the save fails, so a stream that breaks
before the job exists still writes its row.

**Rejected: broken streams in a PR of their own** - an earlier review asked for it; it is the same monitoring rule under the
same setting, and the tasks kept it as a separate group so that it could still be split.

### D4. An interceptor call and an undecided decision-mode router still write no error row

Existing requirements say these passes write no row. The check that allows an error row returns false for them, and for a
decided pass whose current candidate was never resolved (router-deployment "Decision failures"). A router in proxy mode is
the origin of its own pass and gets a row like any pass. A decided request whose candidate fails gets the candidate's row
beside the router row; the row already carries `parent_deployment` and the parent span of a decided request, so the two do
not collide. A router names a resource application by its decoded url, so the check also compares the decoded name.

**Rejected: error rows for these passes too** - it reverses existing requirements, and the investigation behind this
change did not exercise either failure.

### D5. No new field: a consumer tells an error row by its `response.status`

The row has the fields every row has, as the row of a relayed origin `500` does. A broken stream's row has the `200` Core
had set, as the existing row of a client that left a model does, but no tokens; a Messages stream keeps the usage its
relayed events reported, unpriced and uncharged.

**Rejected: an `error` object with a reason or the origin's status** - in earlier drafts; it changes the schema for every
consumer, and the origin's status stays in the INFO line `Received header from origin`.

**Rejected: a mark on the row of a broken stream** - one more field in the schema for one case.

### D6. An answer Core gave itself keeps its request body only for a `400`, `422` or `500` that spending limits did not cause

A `400`, a `422` or a `500` is an answer the request body may have caused, so the body explains it; a refusal, a missing route or a
busy upstream does not depend on it. A spending-limit refusal is a `400` on `/openai/v1/responses`, but the body did not
cause it, so it has none. `422` is in the list because `/openai/v1/chat/completions`, `/openai/v1/responses` and
`/anthropic/v1/messages` answer a body they cannot parse with `422 Failed to receive body`, not `400`. `response.body` stays empty, because Core's own answer text is in the WARN line. Any other error
row is written without bodies, as for a `secured` key. A broken stream keeps its request body. The rule goes by status
alone, so an answer with one of these statuses that the body did not cause keeps the body too: a `500 Failed to process deployment` when
Redis fails, or a `400` for an unknown `X-UPSTREAM-ID`. The limit of D7 bounds them.

**Rejected: bodies on every error row** - with the rows on by default, an outage would put the body of every failed request
in the writer's queue.

**Rejected: no bodies on any error row** - the body is what explains an answer it caused.

**Rejected: a mark on each answer the body caused** - exact, but a marker at every such answer in several controllers,
for rows the limit already bounds.

### D7. The rows are on by default, and the bodies waiting to be written are bounded by default

`analytics.collectFailedRequests` defaults to `true`, and `analytics.maxPendingBodyHeapPercent` to 10 (absent, it meant no limit). Rows
on by default make their volume a cost for every installation, hence the limit, together with D6. Both are static settings,
read at start-up like every `analytics` setting. The log store answers whether the rows are on; a store that does not say
so writes none.

**Rejected: off by default** - the gap this change closes would stay open in every installation that does not set it.

**Rejected: give the proxy the analytics settings** - it changes the proxy's constructor and every test that builds one.

**Rejected: derive it from `AIDIAL_LOG_LEVEL`** - that level also sets the gflog console logger.

**Rejected: a dynamic-config flag** - every other `analytics` setting is static.

### D8. One row per pass follows from how a pass ends, with no marker on the request

A helper ends the response. Over HTTP, Vert.x rejects a second end once the head is written, so a second helper call in one
pass already fails today, and the row after it cannot run twice. A success save runs after a relay ended, and a pass that
relayed cannot answer through a helper. The broken-stream row is written on the failure of the read whose success writes
the normal row. A pass served in process answers through a response that does not reject a written head; there the
non-streaming Responses relay answered `502` after the answer when its attachment scan failed, so it now ends its chain
with the relay. The exact row count in every test catches a later change that answers twice.

**Rejected: a mark on the request once its row is written** - state on every request to guard what the control flow
already guarantees; it was in the first draft.

### D9. The write is not wrapped in a try/catch

The success paths call the store the same way and have none. Formatting and the file write run on the writer thread and
are caught there; if building the row threw, the client already has its answer and the caller logs the exception.

**Rejected: catch `RuntimeException` in the store and log a WARN** - `docs/CODE_STYLE.md` forbids handling an exception
the code is not known to throw.

## Differences from today

a2m is `app-to-model-accounting`.

| What | Today | After | Requirement |
|---|---|---|---|
| A request that used up its upstreams (origin `429`, `502`, `503`, `504`, or no headers) | WARN, no row | one row, with the client's `503` or `502` | a2m "Error rows for answers Core gives itself" |
| Connection refused, host that does not resolve | WARN, no row | one row, `502` | same |
| Core's own `429`, `403`, `404`, `415`, `400`; a spending-limit refusal | WARN, no row | one row each; a `403` or `404` row has no `deployment` | same; analytics-log "Spending limits in the analytics row" |
| A decided request whose candidate fails | the router row | the router row and the candidate's row | router-deployment "Decision record" |
| A target pass of an alias that refuses the call | no row for the target | a row for the target | analytics-log "Rows without bodies for an alias pass" |
| Error answers of feature calls, the MCP proxy and routes | WARN, no row | one row each | a2m "Error rows for answers Core gives itself" |
| A model's origin breaks after its headers | WARN, no row | one row, status `200` | a2m "Error rows for a relay that breaks" |
| An application's relay breaks, or its client leaves | WARN, no row | one row, status `200` | a2m "Client gone from an application", "Error rows for a relay that breaks" |
| Bodies of an error row | - | `request.body` only for a `400`, `422` or `500` not refused by spending limits, with an empty `response.body`; a broken stream keeps `request.body` | analytics-log "Error rows use the fields of any row" |
| `analytics.maxPendingBodyHeapPercent` absent | no limit | 10% of the maximum heap | analytics-log "A limit on bodies waiting to be logged by default" |
| `analytics.collectFailedRequests: false` | - | every row as today | analytics-log "Error rows are on by default" |
| `401`, `413`, a relayed origin error, an interceptor call, an undecided router | no error row | unchanged | a2m "No error row for what Monitoring does not log", "One row per pass, and the passes that keep none" |

## Effect per request

| Per error answer or broken relay | Today | After, setting on |
|---|---|---|
| Core passes | 1 | 1 |
| Body copies and parses | 0 | 0: the row holds the request body the pass already has, or none (D6) |
| Redis / blob round trips | as today | the same; the row goes to the writer's queue |
| Analytics rows | 0 | 1, built as any row is (a copy of the request header map) |

A successful or relayed pass is not touched. With the setting off, an error answer reads one boolean; on the feature, MCP
and route helpers it reads the response status and the budget check first. Measured by the exact
row counts of `ErrorRowsApiTest` and `ErrorRowsDisabledApiTest`; a count of Redis commands for one used-up pass with the
setting off and on is deferred (needs Docker).

## Risks / Trade-offs

- **A consumer that sums requests from the rows counts these too.** → Documented in `README.md` and `docs/tracing.md`; such
  a consumer already meets the row of a relayed `500`; `analytics.collectFailedRequests: false` turns the rows off.
- **A broken stream's row has status `200`**, which looks like a delivered answer. → It has no tokens, except the usage a
  Messages stream already relayed; `docs/tracing.md` says so (D5).
- **One row per failed request during an outage or a retry storm.** → No bodies except as D6 says, and the 10% limit bounds
  the bodies waiting (D7). A Redis outage answers `500`, so its rows keep their bodies up to that limit.
- **A `403` or `404` row has no `deployment`**: Core checks the role before it puts the deployment on the pass. → Moving it
  earlier changes the controllers' flow; not part of this change.
- **Some helper answers no test reaches**: `500 Failed to process deployment`, `503 Upstream is missing required id`,
  `422 Failed to receive body`, and the `403 Forbidden route` of a route whose permissions the caller lacks. → The same rule
  covers them; `review.md` lists them.
- **A route refused for missing permissions answers without a helper and skips `finalizeRequest()`.** → Left as it is, so
  nothing changes with the setting off; the row follows that answer.
- **A feature call, MCP or route request that is not a POST writes no row.** → As for every row.
- **A background stream that breaks while its job is being saved writes no row if the save then fails.** → Two failures
  within the time of two saves; accepted.

## Migration Plan

After an upgrade Core writes the new rows, and a row whose bodies would take the waiting bodies past 10% of the maximum heap
is written without them. To keep the rows as before, set `analytics.collectFailedRequests: false` (env `aidial.analytics.collectFailedRequests`) and
restart Core; for no body limit, set `analytics.maxPendingBodyHeapPercent: 0`. Rows already written stay.

## Code map

- `BaseDeploymentPostController.respond` (the four helpers) and `BaseDeploymentPostController.saveErrorResponse`: the call
  after `context.respond(...)` (D1). `BaseDeploymentPostController.nextUpstream` and `handleProxyConnectionError` end in these
  helpers.
- `BaseDeploymentPostController.isErrorRowAllowed` and its override `BaseInterceptorController.isErrorRowAllowed` (D4);
  `RouterDecisionFlow.nextCandidateOrError` resets the refused candidate's outcome only when another candidate follows, and
  puts its budget check back when the router fails to decide again, so the last refusal's row keeps its budget check;
  `UrlUtil.tryDecodePath` for the decoded candidate name.
- `BaseDeploymentPostController.handleResponseError` and `saveBrokenStreamRow` (D3); `ProxyContext.backgroundJobRecorded`,
  set and cleared in `ReplaceResponseIdFn.apply`; `BackgroundJobService.processResult` writes the job's terminal row.
- `MessagesBaseController.handleRequestError`: the no-budget `402` answers through `context.respond`, then
  `saveErrorResponse()`.
- `DeploymentFeatureController.respond`, `McpProxyController.respond(HttpStatus, String)` and `respond(HttpException)` (not
  `respond(int, Buffer)`, which relays the origin's answer), `BaseRouteController.respond` and `BaseRouteController.handleRoute`
  (the permissions refusal). `BaseRouteController.handleRateLimitSuccess` puts a static response on the context only after
  the rate limit, so an earlier error row has no body.
- `LogStore.isErrorRowsEnabled`, `saveErrorRow` and `saveErrorResponse`: the setting, POST only, the status and the bodies
  (D2, D6); `BudgetCheck.isRefusal` for the spending-limit refusal; `AnalyticsLogContext.withoutBodies` reused.
- `AnalyticsLogContext.fromError`: `from(context, null)`, plus, for a resolved deployment refused before the pass has its
  key, the parent from `ApiKeyData.pathOf`.
- `GfLogStore.isErrorRowsEnabled`; `GfLogStore.save` and `admit` apply the body limit. `AnalyticsSettings.from` holds both
  code defaults (D7); `server/src/main/resources/aidial.settings.json` states them.
- `ResponsesController.handleNonStreamingResponse` ends its chain with `transform`; a failed job save calls
  `finalizeRequest()` itself, since no poller ends the pass (D8). `ProxyContext.respond` logs the WARN and is unchanged.
- Docs: the settings table in `README.md`; "Error rows in the analytics log" in `docs/tracing.md`.
- Tests: `ErrorRowsApiTest` and `ErrorRowsDisabledApiTest` on `BaseErrorRowsApiTest` (`RawOrigin` for broken streams,
  `awaitAnalyticsRows` for exact counts); `LogStoreTest`, `GfLogStoreTest`, `AnalyticsSettingsTest`,
  `ResponsesControllerTest`; `ResourceBaseTest.createLogStore` delegates `isErrorRowsEnabled()`.
