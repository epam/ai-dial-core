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

* `genAiSpanAttributes`: Defaults to `true`. When `true`, Core adds the `gen_ai.*` and `dial.*`
  [attributes](#attributes) to the request span and to every log line of the request. The other
  [request attributes on log lines](#request-attributes-on-log-lines), `dial.route.*` included, do not depend on it.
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
| `gen_ai.operation.name`                 | `chat` (Chat Completions, Anthropic Messages), `embeddings`, `generate_content` (Responses create), `decisions` (the [decision APIs](dynamic-settings/models.md#decision-apis)), `fetch_response` (Responses get)                       |
| `dial.api`                              | `openai_chat_completions`, `anthropic_messages`, `openai_responses`, `openai_embeddings`, and for a decision API its interface type in snake case: `openai_decisions`, `gemini_decisions`, `typesafe_system_one`                                                                   |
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

## Request attributes on log lines

Core writes each log line twice: as console JSON on stdout, and as an OTLP log record when a logs exporter is set
(`OTEL_LOGS_EXPORTER`, `none` by default). Every line written while a request is served carries the same request
attributes on both:

* `user.project`, `user.cost_object`, `user.cost_object.source`, `user.id`
* `request.method`, `request.uri`
* `response.status`, `response.status.code`, once the response has ended
* `dial.route.name`, `dial.route.type` (see [Route on log lines and analytics](#route-on-log-lines-and-analytics))
* the `gen_ai.*` and `dial.*` [attributes](#attributes) collected for the request so far, `gen_ai.conversation.id`
  included, so a log index can find every line of a session

An unknown `user.project`, `user.cost_object` or `user.id` is written as `null` in the console JSON and left out of
the OTLP record; the other attributes are left out of both while they do not apply. The OTLP record keeps the
JSON types of the console line (numbers as numbers, lists as lists); the request span holds the request attributes
as text. An origin plugin's key-value fields go to the console JSON only.

## Route on log lines and analytics

A request served by a global route or by an application route records which route handled it:

| Where                                           | Fields                                      |
|-------------------------------------------------|---------------------------------------------|
| Request span and log lines (console and OTLP)   | `dial.route.name`, `dial.route.type`        |
| Analytics log entry (flat fields)               | `route_name`, `route_type`                  |

`dial.route.type` and `route_type` are `global` (a route from `routes`) or `application` (a route from
`applications.<name>.routes`). The fields are omitted when no route served the request.

The route is published regardless of `genAiSpanAttributes`. Metric labels, `http.route` and trace/span ids
are unchanged.

## Error rows in the analytics log

Core writes an analytics row when it relays an answer. With `analytics.collectFailedRequests` (env `aidial.analytics.collectFailedRequests`,
default `true`) it also writes one row for each failure it logs at WARN:

- **An error answer Core gives itself** (`Responding with error`): no upstream left, an origin it cannot reach, its own
  rate limit, a refusal such as `403`, `404` or `415`, or a body it cannot parse (`400` on `/openai/deployments/...`,
  `422` on the other surfaces). This covers the LLM interfaces, applications, a deployment's feature calls (tokenize,
  truncate, rate), the MCP proxy and routes.
- **A stream that breaks after its headers** (`Can't send response to client`) on the LLM interfaces: the origin closes
  the connection, or an application's relay breaks or its client leaves.

With `false`, Core writes no error rows.

An error row has the usual fields and no new ones:

| Field                          | In an error row                                                                                     |
|--------------------------------|-----------------------------------------------------------------------------------------------------|
| `response.status`              | What the client got. With no upstream left, Core answers `503` if every upstream of the model is at `429`, and `502` otherwise. A broken stream keeps the `200` Core had set. |
| `token_usage`                  | Absent. A broken Messages stream keeps the usage of the events already relayed; it is not priced or charged. |
| `request.body`                 | Kept only for a `400`, `422` or `500`, the answers the body may have caused, and never for a spending-limit refusal. A broken stream keeps it. |
| `response.body`                | Empty or absent: the text of Core's answer is in the WARN line.                                     |
| `deployment`, `execution_path` | Absent when Core answered before it resolved the deployment or created the per-request key, as for an unknown deployment. |
| `root_deployment`              | Absent with `deployment` on a client's own call; an application's call keeps the application.       |

So a broken stream looks like a delivered answer except that it has no tokens.

These still write no row: `401` and `413` (not logged at WARN), the call to an interceptor, a router in decision mode
that fails before it decides or picks a deployment that does not exist, a stream that breaks on a feature call, MCP or
a route, WebSocket, a background Responses job once it is recorded (the job writes its row when it ends), and a request
that is not a POST. An origin's error that Core relays keeps the one row it always had.

A consumer that counts requests from the rows now counts the failed ones too. During an outage that is one row per
request. Refusals carry no bodies, and `analytics.maxPendingBodyHeapPercent` (10% of the heap by default) bounds the
bodies waiting to be written.

## Upstream in analytics

The analytics log entry names the model upstream Core chose for the request in its `response` object:

| Field          | Value                                                                                          |
|----------------|------------------------------------------------------------------------------------------------|
| `upstream_uri` | The upstream's `endpoint`; omitted when the upstream has none                                  |
| `upstream_id`  | The upstream's `id`; written only for an entry of a model's `upstreams` with a non-blank `id`  |

A deployment without `upstreams`, a router in `proxy` mode included, writes `upstream_uri` (its serving endpoint) and
no `upstream_id`. The router's own entry of a decided request and a `rate`, `tokenize`, `truncate_prompt` or
`configuration` call carry neither field; a Messages `count_tokens` call names its upstream as a generation call does. Give each upstream an `id` when a model's
upstreams have no `endpoint`, or differ only in `extraData`, so their entries can be told apart.

A request for an interface the model serves in `translator` mode names the upstream Core chose for it, although the
translator, not that upstream, answers it. The translator calls Core back, and the entry of that call back names the
upstream that answered: it is the child entry, whose `trace.core_parent_span_id` is the translator pass's
`trace.core_span_id`. Count that one when counting requests per upstream, and leave out an entry whose
`trace.core_span_id` is the `trace.core_parent_span_id` of an entry with the same `deployment`.

This field puts the upstream id in the analytics log only; spans do not carry it.

## Root deployment in analytics

Every analytics log entry of a request carries `root_deployment`, after `deployment` and `parent_deployment` and
before `execution_path`: the deployment or route the client called. To show cost under what the user
called, an alias, a router, an application or a model, sum `token_usage.deployment_price` over the entries with one
`root_deployment`. Do not sum `token_usage.price`: an alias, router or application entry already includes the calls
below it, so that sum counts a model call more than once.

- Every entry of one request has the same value: an alias's target, a router's choice, an application's calls, an
  interceptor's own calls and the calls below them, and a background Responses job's entry when the job ends.
- Interceptors never count as the root, global ones included.
- A config route the client called is the root of its entries. An application's route has the application as its root.
- An entry has none when Core answered the client's own call before it resolved the deployment, as for an unknown
  deployment or a role or consent refusal (the entry has no `deployment` then either), and when the call's per-request
  key was minted by a Core version without the field.

DIAL Core carries the value down the chain on the per-request key and in the background job record.

## API key in analytics

Every analytics log entry of a request started with an API key carries `api_key`, after `cost_object`:
`{"id": "keys/platform/<name>"}`, the key's id. The calls below it, the router's entry and a background Responses job's
entry carry the same id, whatever `spendingLimits.mode` is. An entry of a request started with a token has none, and
so has one started with a key from a config file that declares no `id`.

The id is the key's name: a key deleted and created again under the same name has the same id. To tell such keys
apart, the entry of a key managed through the API (`PUT /v1/keys/platform/<name>`) also carries `uid`, a UUID, after
`id`: `{"id": "keys/platform/<name>", "uid": "<uuid>"}`. An update of the key (a new `PUT`, a rotated secret, other
roles or budget, a manifest apply) keeps the uid; deleting the key and creating it again gives a new one. DIAL Core
derives it from the key's id and the creation time of its blob, so it is not stored in the key, cannot be set and is not
returned by key reads; keys created before this version have one too. A system import keeps it, because it restores the
blob's creation time from the archive; a blob copied into storage by other means without its user metadata gets a new
one. A key from a config file has no uid until `POST /v1/admin/config/file/migrate` moves it to a blob. Budgets still
name a key by its id, so a key created again under the same name keeps the old key's budget counters.

DIAL Core carries the id and the uid down the chain on the per-request key (a Core before 0.51.0 refuses such a key, so
do not run it beside a later one) and in the background job record.

## Router pick in analytics

The entry of the deployment that served a request a router in decision mode decided carries `selection`:
`{"router": "<router>", "attempt": <n>}`. `attempt` counts the candidates tried, across every verdict, up to and
including the one that served: `1` is the router's first pick, more is a fallback after the earlier candidates were
skipped or failed. The router's own entry carries `decision` instead, with the candidates and the attempts; the entries
of calls below the serving one, and the entries under a router in `proxy` mode, carry no `selection`. A candidate behind
its own interceptors carries it on the entry of the call its last interceptor makes back to Core; the interceptors'
entries carry none.

## Cache writes per TTL in analytics

A model's entry carries `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`, an object of cache TTL to
tokens (`{"1h": 300, "5m": 200}`), when the upstream reports its cache writes split by TTL: Anthropic Messages
`usage.cache_creation` or OpenAI Responses `usage.input_tokens_details.cache_write_tokens_details`, native or in
`custom_fields.upstream_usage` of a translated answer. Background Responses jobs with parsed usage report the split
in their terminal row. Jobs whose parsed usage is missing or empty keep the existing no-charge behavior and report no split.
It is the split `pricing` applies to `cacheWrite` (see [models](dynamic-settings/models.md)): longest duration first,
each bucket cut to what is left of the effective `cache_write_tokens` total used by pricing. Labels are preserved;
unknown formats follow parsed durations. Tokens no bucket covers were priced without a TTL. The split and effective
total are in the analytics log only; a client's `statistics.usage_per_model` is unchanged.

## Rates in analytics

When DIAL Core prices a model's call per token (`pricing.unit` `token`, see [models](dynamic-settings/models.md)) at a
positive cost, the model's entry carries `token_usage.rates` right after `deployment_price`: the rate per token each
kind of token was priced at, as the decision trees of `pricing` resolved for that call.

```json
"token_usage": {"completion_tokens": 1000, "prompt_tokens": 250000, "total_tokens": 251000,
  "deployment_price": 1.5225,
  "rates": {"prompt": 0.000006, "completion": 0.0000225, "cache_read": 0.0000003},
  "price": 1.5225}
```

- `prompt` is the rate of the prompt tokens with no cache read or write, `completion` of the completion tokens and
  `cache_read` of `prompt_tokens_details.cached_tokens`. They are present whenever `pricing` has a rate for them, even
  for zero tokens.
- `cache_write_by_ttl` is an object of cache TTL to rate, one per TTL bucket (see above). `cache_write` is the rate of
  the cache-write tokens no TTL bucket covers. Each is present only for tokens it priced.
- Each is the rate in effect: a cache rate is the `prompt` rate when `cacheRead` or `cacheWrite` is unset, or when its
  decision tree ends at a branch left out.
- The rates are JSON numbers in plain notation. Each rate times the tokens it priced, summed, is `deployment_price`.
  Those tokens are the entry's counts, except that an answer with `custom_fields.upstream_usage` is priced on the
  cache-read count reported there: when its own `usage` leaves it out, the entry's counts do not add up to the price.

The rates are those of the config that priced the call, so a config change shows as new rates on later entries. An entry
has no `rates` when DIAL Core did not price it per token at a positive cost: a model without `pricing`, a model priced
per character, a zero cost, a cost the upstream reports in its `usage`, a model's request served through a translator
(the call the translator makes back to DIAL Core is the one priced), and the entries of applications, aliases and
routers, whose `price` rolls up the calls below them. A background Responses job's entry carries the rates of the job's call. The
rates are in the analytics log only; a client's `statistics.usage_per_model` does not carry them.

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
| `dial_async_tasks_queued`             | gauge | `AsyncTaskExecutor` tasks submitted and not started yet, plugins' `executeBlocking` tasks included            |
| `dial_async_task_start_delay`         | timer | Time from `AsyncTaskExecutor.submit()`, or a plugin's `executeBlocking`, until the task starts running        |
| `dial_async_task_duration`            | timer | Time an `AsyncTaskExecutor` or plugin `executeBlocking` task runs, from its start until it returns or throws  |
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
- A plugin's `vertx.executeBlocking` runs on the same threads and counts in the same three metrics, with no tag that
  tells it from Core's tasks. With `ordered` set to `true`, Vert.x hands the executor one task per batch of a plugin's
  queued tasks, so a batch counts once.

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
