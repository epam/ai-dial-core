# Static Setting for Tracing

DIAL Core always emits OpenTelemetry spans for incoming requests. The `tracing` section of
`aidial.settings.json` controls the enrichment on top of that: [OTel GenAI semantic-convention](https://opentelemetry.io/docs/specs/semconv/gen-ai/)
attributes, a conversation/session correlation id taken from a request header, and response
headers that hand the caller Core's own trace and span ids.

Everything here is on by default, and nothing here ever publishes prompts, completions, tool
payloads, API keys, arbitrary headers, or upstream provider names.

These are static settings, so they are read once at startup: changing them needs a restart.

> This section used to live in the dynamic config (`aidial.config.json`). A leftover `tracing` block
> there is ignored rather than rejected, so move it to `aidial.settings.json` or your settings are
> silently replaced by the defaults.

## tracing

* `genAiSpanAttributes`: Defaults to `true`. When `true`, Core adds `gen_ai.*` and `dial.*`
  attributes to the request span and to OTel log records. See [Attributes](#attributes).
* `responseTraceHeaders`: Defaults to `true`. When `true`, every response carries the W3C
  `traceparent` of Core's own root span, plus `X-DIAL-TRACE-ID` and `X-DIAL-SPAN-ID` for existing
  consumers. All three are listed in `Access-Control-Expose-Headers`, so a browser client can read
  them. Nothing is emitted when Core has no valid span context — with no OpenTelemetry SDK attached
  the ids are all zeros, and a `traceparent` built from those is malformed.
* `conversationIdHeaders`: Request headers, in priority order, that may carry a conversation or
  session id. The first usable one present is published as `gen_ai.conversation.id`. The same value
  is written to each analytics log entry as `"session":{"id":"..."}`, right after `chat`, regardless
  of `genAiSpanAttributes` and even for secured API keys; the member is omitted when no header
  matches. A Responses API background job resolves it when the job is created. Matching is
  case-insensitive and values are trimmed; a value longer than 256 characters is skipped rather than
  truncated — truncating one would correlate unrelated requests — and the next header on the list
  still gets its turn. Blank entries and the known credential headers (`authorization`,
  `proxy-authorization`, `cookie`, `set-cookie`, `api-key`, `api_key`, `x-api-key`, `x-auth-token`,
  `x-amz-security-token`) are rejected with a warning rather than published, so naming one cannot
  put a credential on the span. An omitted or empty array means no correlation. An operator-supplied
  array replaces the bundled default outright rather than adding to it.

To suppress individual attributes, drop them in the OpenTelemetry Collector (an `attributes` or
`transform` processor) rather than in Core.

Defaults for `conversationIdHeaders` cover the harnesses DIAL ships with — Claude Code
(`x-claude-code-session-id`), OpenAI Codex CLI (`thread-id`), OpenCode (`x-session-id`), and DIAL
Chat (`x-dial-client-channel-id`, with `X-CONVERSATION-ID` as the legacy fallback). Any other client
needs its own session header listed explicitly.

**Example**

```json
"tracing": {
  "genAiSpanAttributes": true,
  "responseTraceHeaders": true,
  "conversationIdHeaders": [
    "x-claude-code-session-id",
    "thread-id",
    "x-session-id",
    "x-dial-client-channel-id",
    "X-CONVERSATION-ID"
  ]
}
```

## Attributes

Added only when `genAiSpanAttributes` is `true`, and only when the underlying value is actually
present — a missing value is omitted, never written as `null` or `""`.

| Attribute                               | Notes                                                                                                                                                    |
|-----------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------|
| `gen_ai.operation.name`                 | `chat` (Chat Completions, Anthropic Messages), `embeddings`, `generate_content` (Responses create), `fetch_response` (Responses get)                       |
| `dial.api`                              | `openai_chat_completions`, `anthropic_messages`, `openai_responses`, `openai_embeddings`                                                                   |
| `gen_ai.provider.name`                  | Always `dial` — the upstream provider is never published                                                                                                  |
| `gen_ai.request.*`                      | `model`, `stream`, `max_tokens`, `temperature`, `top_p`, `stop_sequences`, `choice.count`, `frequency_penalty`, `presence_penalty`, `seed`, `reasoning.level`, `previous_response.id`, `encoding_formats` |
| `gen_ai.response.*`                     | `id` (only when DIAL owns the id the client sees — Responses create and fetch; omitted for Chat Completions, Anthropic Messages and Embeddings), `status` (`completed` or `failed`, derived from the status the client receives). `model` and `finish_reasons` are not published |
| `gen_ai.usage.*`                        | `input_tokens`, `output_tokens`, `cache_read.input_tokens`, `cache_write.input_tokens`, `reasoning.output_tokens`. Taken from the token usage Core already collected for limits and cost; a `fetch_response` publishes none |
| `dial.usage.total_tokens`               | Core's own total, not the upstream's                                                                                                                      |
| `dial.upstream.attempts`                | The `X-UPSTREAM-ATTEMPTS` the client receives — how many upstream attempts the load balancer spent on the request                                          |
| `dial.upstream.cache.breakpoint_path`   | The prefix path the upstream reported caching via `X-DIAL-CACHE-BREAKPOINT-PATH`. Absent when the upstream reported none                                   |
| `dial.upstream.cache.stored`            | Whether Core matched a hash for that path and submitted the cache entry. Only present alongside `breakpoint_path`; the Redis write itself is async         |
| `dial.latency.*`                        | `client_body_ms` (reading the client request body), `upstream_connect_ms`, `upstream_header_ms` (to the upstream's response headers — **not** to its first token: a DIAL application or interceptor flushes headers before it generates), `upstream_body_ms`. A phase that never happened is omitted rather than reported as zero |
| `gen_ai.conversation.id`                | Resolved from `conversationIdHeaders`; set regardless of the API surface                                                                                  |
| `dial.request.parent_span.id`           | Parent span id of a valid incoming W3C `traceparent`, of any version but `ff`. The header itself is still not forwarded upstream                          |

String attribute values are capped at 256 characters and list attributes at 32 elements, since model
names, response ids and stop sequences are caller- or upstream-controlled and every attribute is
replayed onto each log record of the request.

The response body is never parsed for tracing, so no response attribute costs an extra parse. Response
attributes come from Core's own state: the id DIAL assigned, the status the client receives, and the
token usage already collected for limits. A run that fails inside a successful stream (for example a
`response.failed` event) is therefore still reported as `completed`.

Enrichment can never fail a request: it runs on the critical path, before the client response is
completed, so a failure is logged and the response proceeds without the attributes.

Which request attributes apply depends on the API surface: `stop_sequences`, `choice.count`,
`frequency_penalty`, `presence_penalty` and `seed` come from Chat Completions,
`previous_response.id` from Responses, `encoding_formats` from Embeddings.

## Route on log lines and analytics

A request served by a global route or by an application route records which route handled it:

| Where                                           | Fields                                      |
|-------------------------------------------------|---------------------------------------------|
| Request span and console JSON log lines         | `dial.route.name`, `dial.route.type`        |
| Analytics log entry (flat fields)               | `route_name`, `route_type`                  |

`dial.route.type` and `route_type` are `global` (a route from `routes`) or `application` (a route from
`applications.<name>.routes`). The fields are omitted when no route served the request.

The route is published regardless of `genAiSpanAttributes`. Metric labels, `http.route` and trace/span ids
are unchanged.

## Error rows in the analytics log

Core logs an error answer at WARN (`Responding with error`) and a stream that breaks at WARN (`Can't send response to client`), but a
row of the analytics log is written only when a relay ended. With the static setting `analytics.errorRows` (env
`aidial.analytics.errorRows`, default `true`) Core also writes a row for these events. Set to `false`, it changes nothing: the
same rows, the same fields.

With the setting on, one row is written for:

- every error answer Core gives itself on the LLM surfaces (chat completions, embeddings, Responses, Messages and applications), on a
  deployment's feature calls (tokenize, truncate and rate; `configuration` is a GET, and a request that is not a POST writes no row), on the MCP proxy and on routes: every answer with a status
  outside `200`-`299` that goes through their `respond(...)` helpers, which is every answer that logs `Responding with error`. That includes a request that used up its upstreams, a connection that could not be made (refused,
  DNS), an origin that sent no response headers, Core's own rate limit `429`, `403`, `404`, `415` and `400`;
- a stream that breaks after its headers on the LLM surfaces: an origin that closes the connection, or an application whose relay
  breaks, which includes a client that leaves an application mid-stream (a `Model` whose origin breaks had no row; an application
  had none by design). A Responses request with `background: true` is the exception once its job is recorded (the first event that
  carries the response id): the row of the job is written when the job ends.

A row has the fields every row has and none that others lack:

| Field in the row            | Value                                                                                          |
|-----------------------------|------------------------------------------------------------------------------------------------|
| `response.status`           | the status the **client** got; for a broken stream, the status Core had set, `200` for a normal stream |
| `response.body`             | empty for a `400` or a `500` Core gave itself, absent for any other answer it gave itself: the text is in the WARN line |
| `token_usage`               | absent, except for a broken `/anthropic/v1/messages` stream: it keeps the usage of the events Core had already relayed, with no price, and limits are not charged for it |
| `response.upstream_uri`     | absent when the upstreams were used up, present for a connection that failed                   |
| `request.body`              | for an answer Core gave itself, only with a `400` or a `500`, the answers the body may have caused (empty if Core had not read the body yet), and not for a spending-limit refusal, which is a `400` on `/openai/v1/responses`; the row of any other answer is written without bodies, as for a `secured` key. A broken stream keeps its request body |
| `deployment`                | absent for an answer given before Core puts the deployment on the pass: a `404` for an unknown deployment, a `403` for a role the deployment does not allow on `/openai/deployments/{id}/...`, and on the MCP proxy every answer given before its first request to the server, such as `403` and `429` |
| `execution_path`            | absent for an answer given before the pass's per-request key exists: Core's `429`, `403`, `404` and `415`, and a `400` everywhere except `/openai/deployments/{id}/...`, which parses the body after the key exists |
| `parent_deployment`         | as in any row, and also when Core refuses a deployment it resolved before the pass's key exists (its own `429`): the deployment whose key made the call, such as an application that calls a model |

`response.status` is not the status the origin sent, which the row does not carry (the INFO line `Received header from origin` has
it). For an exhausted upstream Core never relays a retriable status (an alias pass may relay its target's). When no attempt is left it answers `503 Service is not available` if **every** upstream of
the model is at `429`, and `502 No route` otherwise, so an origin `502`, `503` or `504` gives the client `502`, and an origin `429`
gives `503` only when no other upstream of the model failed with something else.

A broken stream is a row with the status Core had set (`200` for a normal stream), as the row of a client that left a `Model` mid-stream
has, but with no tokens. It is told apart only by having no tokens. A broken Messages stream is the exception: it keeps the usage its relayed events reported, so its tokens do
not tell it apart.

An origin's error answer that Core relays keeps its one row, on every surface: the setting adds none. On the MCP proxy that is the
case even though the same answer logs `Responding with error`. A request that is not a POST writes no row, as for every row.

These events still write **no** row, with the setting on or off: `401` and `413` (Core logs nothing for them), the call to an
interceptor, the pass of a router that fails before it decides, and a decided pass whose chosen candidate does not resolve, such as
`502` for an unknown deployment (their specs say no row), a stream that breaks on a feature call, an
MCP request or a route (another code path), WebSocket and the polling of a background job; an origin's error answer that Core relays gets no row beyond its one. A consumer must not read
`analytics.errorRows` as "every failure has a row".

An analytics consumer that sums requests from the rows counts these requests too, with a status of `4xx` or `5xx`. During an outage of
every upstream that is one row per failed request. A client over its limit gets a `429` that costs Core little, each with a row, but
that row has no bodies, and the bodies of waiting rows are bounded by `analytics.maxPendingBodyHeapPercent` (10 percent of the heap
by default).

## Storage and rate-limit spans

Core adds child spans for the storage, Redis, identity and key-management work a request does. They are emitted
only inside a traced request, so background jobs (resource sync, sweeps, bulk loads on their own
executor) start no traces of their own. They do not depend on `genAiSpanAttributes`.

| Span                                                     | Covers                                                                        | Attributes                                    |
|----------------------------------------------------------|-------------------------------------------------------------------------------|-----------------------------------------------|
| `auth.api_key.lookup`                                    | Reading a per-request API key from Redis                                      |                                               |
| `auth.api_key.lookup_master`                             | Reading a per-request API key from the Redis master: after a replica miss, before an access refusal, before building a nested call's key |                                               |
| `auth.api_key.assign`                                    | Storing the per-request API key handed to the upstream deployment             |                                               |
| `auth.jwks.fetch`                                        | Fetching an identity provider's signing key; once per key id while it is cached |                                             |
| `deployment.resolve`                                     | Finding the requested deployment and checking access and user consent         |                                               |
| `rate_limit.check`                                       | The token, request and cost limit checks before a request is forwarded        | `dial.deployment`, `dial.rate_limit.status`   |
| `rate_limit.read_spend`                                  | Reading the caller's spend caps, unchecked, for a translated Anthropic request |                                              |
| `oauth.request`                                          | A call to an authorization server: token exchange, metadata discovery, registration | `http.request.method`, `server.address`, `http.response.status_code` |
| `kms.encrypt`, `kms.decrypt`                             | A call to the configured AWS, Azure or GCP key management service             |                                               |
| `resource.get`, `resource.compute`, `resource.put`, `resource.delete` | A `ResourceService` operation, including Redis access and lock waits | `dial.resource.type`; `resource.get` also has `dial.cache.hit` (`false` when the value was read from blob storage); a `resource.compute` of a rate-limit counter, which takes only a pod-local lock, also has `dial.resource.attempts` (`1` unless the first read, from a replica, missed the last write, or another writer changed the record, or it expired, between a read and its write) |
| `cost_stats.get`, `cost_stats.update`, `cost_stats.delete` | Reading, creating or updating, or deleting the per-trace usage record kept in Redis only; `update` and `delete` include the lock wait |  |
| `blob.<operation>`                                       | One blob storage call: `load`, `store`, `meta`, `exists`, `delete`, `copy`, `list`, and the multipart upload calls | `blob.load`: `dial.blob.found`; `blob.store`: `dial.blob.size` |

`blob.load` ends when the blob storage returns the blob, so it does not include reading the payload
stream. The per-trace usage record (cost and token counts, created before every upstream call, updated
with each deployment's usage and deleted when the trace's root ends, or, if no root deletes it, `deploymentStats.ttlMs` after its last write;
at least `backgroundJob.jobTtlMs` + `backgroundJob.scanIntervalMs` for a trace whose root is a background Responses job) is kept in Redis only
and shows up as `cost_stats.*` spans. The Redis access inside a `resource.*` span gets no spans of its own: the time it spends outside its
`blob.*` children is Redis access and lock waits.

The same blob storage calls are measured by the `dial_blob_operation` timer, tagged by `operation`
and `outcome` (`success` or `error`), with buckets from 5 ms to 5 s. Unlike the spans, the timer
also records calls made outside a request.

## Wait metrics

These metrics show where Core waits rather than works. The timers have buckets from 100 µs to 30 s.
Locks and async tasks each have queue-size gauges and timers for the wait and the work; the event loops have a
queue-size gauge only. The event-loop gauges are only registered when a Prometheus or OTLP registry is enabled. The
analytics log writer has a gauge of the bodies its queue holds and a counter of rows written without them; the counter
stays at 0 while `analytics.maxPendingBodyHeapPercent` is 0 or below.

| Metric                                | Type  | Measures                                                                                                       |
|---------------------------------------|-------|----------------------------------------------------------------------------------------------------------------|
| `dial_lock_wait{phase="local"}`       | timer | Time `LockService.lock()` waits for other threads of this pod that hold the same key                           |
| `dial_lock_wait{phase="redis"}`       | timer | Time `lock()` spends on the Redis lock: one round-trip, plus the backoff spin while another holder has the key |
| `dial_lock_queue_size{phase="local"}` | gauge | Threads of this pod blocked in `lock()` until another thread of this pod releases the key                      |
| `dial_lock_queue_size{phase="redis"}` | gauge | Threads of this pod spinning in `lock()` until another holder releases the Redis key                           |
| `dial_lock_wait{phase="local_only"}`  | timer | Time `LockService.lockLocally()` (rate-limit counter updates) waits for other threads of this pod on the key   |
| `dial_lock_queue_size{phase="local_only"}` | gauge | Threads of this pod blocked in `lockLocally()` until another thread of this pod releases the key       |
| `dial_resource_compute_give_ups_total` | counter | Rate-limit counter updates that failed because other pods changed the counter on each of the 32 attempts  |
| `dial_lock_hold`                      | timer | Time a lock taken with `lock()` is held                                                                        |
| `dial_async_tasks_queued`             | gauge | `AsyncTaskExecutor` tasks submitted and not started yet                                                        |
| `dial_async_task_start_delay`         | timer | Time from `AsyncTaskExecutor.submit()` until the task starts running                                           |
| `dial_async_task_duration`            | timer | Time an `AsyncTaskExecutor` task runs, from its start until it returns or throws                               |
| `netty_eventexecutor_tasks_pending`   | gauge | Tasks queued on each event loop, tagged with the loop thread `name` (Micrometer `NettyEventExecutorMetrics`)   |
| `netty_eventexecutor_workers`         | gauge | Number of event loops (Micrometer `NettyEventExecutorMetrics`)                                                 |
| `dial_analytics_log_pending_body_bytes` | gauge | Bytes of request and response bodies held by analytics log rows that wait to be written, with or without `analytics.maxPendingBodyHeapPercent` |
| `dial_analytics_log_bodies_skipped_total` | counter | Analytics log rows written without bodies because the waiting bodies reached `analytics.maxPendingBodyHeapPercent` |

Locks:

- `dial_lock_wait` is tagged with `outcome`: `success`, or `error` when the `redis` phase throws, e.g. while Redis is
  down. The `local` phase always succeeds.
  The waits are recorded when `lock()` returns or throws, the hold when the lock is released.
- `lockLocally()` (rate-limit counter updates) waits only for threads of this pod. Its `local_only` wait is recorded
  when it returns and always succeeds, and its hold is not measured.
- A thread that takes a free lock is not queued. A thread waiting for the Redis key counts in
  `dial_lock_queue_size{phase="redis"}` while it spins, not during the first round-trip.
- Locks taken with `tryLock()` (resource sync to blob storage, sweeps, application deployment, code interpreter
  session cleanup) never wait, and their holds are not measured. They skip the local lock, so a `lock()` on a key
  held by a `tryLock()` of the same pod waits in the `redis` phase.

Async tasks:

- A task's duration is wall time: blocking calls inside it (Redis, blob storage) count.
- With virtual threads, `dial_async_tasks_queued` stays near zero unless every carrier thread is busy or pinned.
- In worker-pool mode (`asyncTaskExecutor.useVirtualThreads=false`) the Vert.x `vertx_pool_*` metrics report the same
  pool as the `dial_async_*` metrics.

Event loops:

- `netty_eventexecutor_tasks_pending` counts the loop's task queue (callbacks such as `AsyncTaskExecutor` results and
  `runOnContext`; Redisson replies arrive on its own threads), not incoming I/O. It is read once per scrape, so it
  misses short bursts.
- A loop blocked by a single long task is reported by the Vert.x blocked thread checker in the log. Netty has no
  public per-task timing, so there is no event-loop counterpart to `dial_async_task_duration`.

Prometheus adds the unit to the names: a timer is exported as `<name>_seconds_count`, `_sum`, `_max` and `_bucket`.
The values are fractional seconds, so `_sum` and `_max` keep nanosecond precision, and the `dial_lock_*` and
`dial_async_task_*` buckets start at 100 µs (`le="0.0001"`).

## Trace context after the response

The request's trace context stays on the request after the response is sent, so work the request
still does afterwards (cleanup such as `resource.delete`, an upstream retry after the client
disconnected, an application deployment that continues after `200`) is part of the same trace: its
spans are children of the server span and can start after it ends, and its log lines keep the
trace id. On a WebSocket route this work can run for as long as the socket is open, and on a
deployment for minutes; with tail sampling in the collector, spans that arrive after the sampling
decision has left its cache can be exported as a separate trace fragment. The request also keeps
the ended server span, with its attributes and events, referenced for as long as the request's
context lives, so an open WebSocket holds its server span in memory until the socket closes.

Core keeps the context by starting the server span on a scratch duplicate of the request's Vert.x
context and copying the span's OTel context onto the request's context itself, so the scope the
Vert.x tracer closes when the response ends resets only the scratch copy. Restoring the context
after the response has ended was rejected because a worker thread of the same request can read the
root context in between. The scratch copy's empty locals lose nothing: every server-span start in
Vert.x 4.5.30 already hands in a freshly duplicated context, so the incoming `traceparent` is the
only parent source either way.

## Calls from an origin plugin

A deployment an origin plugin calls in process (see [plugins](dynamic-settings/plugins.md#calling-another-deployment), in preview)
has no server span of its own, as no HTTP request comes into Core for it. Core writes no span attributes for it, so
they do not land on the plugin's server span. Its HTTP origin requests keep their client spans, under the plugin's
server span, and send a `traceparent` of the client's trace. Its analytics row and token-stats span carry the trace id
of the plugin's request, a span id of their own and the plugin's span as the parent. A call through the plugin's host
to a route other than a deployment's, such as the caller's user info, has no server span and writes no span
attributes either, nor a row or a token-stats span.

## Target pass of an alias call

The target pass of an [alias](dynamic-settings/aliases.md) call that Core serves in process (chat completions,
completions, embeddings, Responses not in background, Messages) has no server span of its own either. Unlike a
plugin's call, it writes its span attributes and log-line enrichment on the current span, the alias's server span:
its request, operation and usage attributes (`gen_ai.request.*`, `gen_ai.operation.name`, `gen_ai.usage.*`) replace
the alias's, so the alias's span shows the target's model and usage. The alias writes after its target has answered,
so `dial.latency.*`, `dial.upstream.attempts`, the Responses `gen_ai.response.id` and the log-line keys of its later
lines keep the alias's values. An alias that an origin plugin's call reached runs under the plugin's span; its target
pass then writes no span attributes, as the plugin's call does not. Its HTTP origin requests keep their client spans
under the current span. Its analytics row and token-stats span carry a span id of their own, which no OTel span has,
with the alias's span as the parent. A trace therefore has one server span fewer per such alias.

## Background operations

Periodic work that no request started has no trace of its own, so its log lines would carry no trace id. Core
gives every run of the background job poll and scan, the complex resource sweep, the code interpreter session
check and the merged config rebuild a trace id of its own, so the log lines of one run, in the console JSON and
in the OTel log records, can be found and grouped by it.

These runs record no spans of their own. The trace context of a run is not sampled, so with the default parent-based
sampler nothing is exported as a trace and the storage calls a run makes export no `blob.*` or `resource.*` spans.
With a sampler that ignores the parent decision, such as `always_on`, the storage calls and the HTTP calls a run makes
(a job poll) do export spans under the run's trace id. Their parent is the run, which is never exported, so a trace
viewer shows them without a root; use a parent-based sampler (the OpenTelemetry default, `parentbased_always_on`) to
avoid this. Tracing a run as a span would be a separate change.

`BackgroundOperationTracer` keeps each run's trace context on a duplicate of the timer's Vert.x context that only
that run uses, the same way a request keeps its own. The context a timer fires on is shared by every run and by
anything else created from it, so writing the trace context there and restoring it later would let overlapping
runs, or callbacks on other threads, read each other's trace id. Work the run submits (`AsyncTaskExecutor`) and the
callbacks of the future `traceFuture` returns capture the duplicate, so they log with the run's trace id.
The console JSON layout reads the run's trace id, span id and trace flags from that duplicate, but only when the span
stored there is the run's own `BackgroundSpan`: it never takes them from the span of a request, and a log line without
a request and outside a run keeps empty identifiers.
`pollJobs` starts the poll of each claimed job from inside the run; the poll and its failure handling keep the run's trace id.
