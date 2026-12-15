# responses-api Specification

## Purpose
The OpenAI Responses interface as Core serves it: creating a response in its stream / background combinations, the
`dialenc_` response ID Core returns with serving deployment and original ID, the item operations on that id (retrieve, cancel,
delete), the background-job lifecycle Core runs to finish and account for background responses, the expiry of jobs and
response metadata, and the Responses interceptor hops. How the origin request is built is deployment-origin, the per-request
key is app-to-model-accounting, and URL / override-path resolution is deployment-interfaces-config.

## Requirements

### Requirement: Create routes
Core SHALL handle a Responses create request at either create route request-routing maps (`POST /openai/v1/responses`,
`POST /openai/responses`) the same way, and SHALL select the deployment by the body's `model` field. Under an
`interfaces` base url with no override path the origin URL keeps the ingress path, so the two routes reach different
origin paths (deployment-interfaces-config).

#### Scenario: Versioned path
- **WHEN** a client sends `POST /openai/v1/responses` with `Content-Type: application/json` and body
  `{"model":"gpt-3-turbo","input":"hi"}`
- **THEN** Core forwards the request to the Responses origin of deployment `gpt-3-turbo`

#### Scenario: Unversioned path
- **WHEN** deployment `gpt-3-turbo` has a legacy `responsesEndpoint` and a client sends the same request to
  `POST /openai/responses`
- **THEN** Core answers exactly as for `POST /openai/v1/responses`

#### Scenario: Unversioned path under a base url
- **WHEN** deployment `m` declares `interfaces.openaiResponses` base url `http://adapter` with no override path and a
  client sends `POST /openai/responses` with `{"model":"m"}`
- **THEN** Core forwards the request to `http://adapter/openai/responses`

### Requirement: Content type required
Core SHALL answer `415` with body `Only application/json is supported` when the create request's `Content-Type` does
not contain `application/json`, without reading the body.

#### Scenario: Wrong content type
- **WHEN** a client sends `POST /openai/v1/responses` with `Content-Type: text/plain`
- **THEN** Core answers `415` with body `Only application/json is supported` and sends nothing to an origin

### Requirement: Rejected request bodies
Core SHALL answer `422` with body `Failed to receive body` when the create body is not a JSON object or carries a
`previous_response_id` or `conversation` field.

#### Scenario: previous_response_id rejected
- **WHEN** a client sends `{"model":"test","previous_response_id":"resp_123"}`
- **THEN** Core answers `422` with body `Failed to receive body` and sends nothing to an origin

#### Scenario: conversation rejected
- **WHEN** a client sends `{"model":"test","conversation":[]}`
- **THEN** Core answers `422` with body `Failed to receive body`

#### Scenario: Body not JSON
- **WHEN** a client sends the body `not-json`
- **THEN** Core answers `422` with body `Failed to receive body`

### Requirement: Deployment must serve Responses
When nothing serves the Responses interface for the selected deployment (which url serves it, and the `503`, are
deployment-interfaces-config), Core SHALL answer that `503` with body
`OpenAI responses not supported for this deployment type`; it SHALL answer `503` with body
`Upstream is missing required id` when the upstream chosen for the request has a missing or blank `id`.

#### Scenario: No Responses endpoint
- **WHEN** the body's `model` names a deployment with neither `responsesEndpoint` nor `interfaces.openaiResponses`
- **THEN** Core answers `503` with body `OpenAI responses not supported for this deployment type`

#### Scenario: Upstream without id
- **WHEN** the chosen upstream of the deployment declares no `id`
- **THEN** Core answers `503` with body `Upstream is missing required id` and sends nothing to the origin

### Requirement: Response id format
Core SHALL return response IDs as `dialenc_<base64url JSON without padding>`. The JSON SHALL contain `d`, the serving
deployment name, and `o`, the original response ID. It SHALL contain `u`, the configured upstream ID, only for models
with configured upstreams. Applications and models without configured upstreams SHALL omit `u`. The serving deployment
SHALL generate the ID after interceptor dispatch, without another wrapper on each interceptor hop. Legacy `dial_` IDs
are not supported.

#### Scenario: Configured model upstream
- **WHEN** model `m` with configured upstream `up-a` answers a create request with `{"id":"resp-1"}`
- **THEN** the returned ID decodes to `{"d":"m","o":"resp-1","u":"up-a"}`

#### Scenario: Application without upstreams
- **WHEN** application `app` answers a create request with `{"id":"resp-1"}`
- **THEN** the returned ID decodes to `{"d":"app","o":"resp-1"}`, with no `u` field

### Requirement: Non-streaming create (stream false, background false)
When `stream` is absent or false and `background` is absent or false, Core SHALL read the whole origin body and, for a
`200` JSON object with a string `id`, replace `id` with a new dial id and send the rewritten body with the origin's
headers, `Content-Length` of the rewritten body and `X-UPSTREAM-ATTEMPTS`. Any other origin answer SHALL be relayed
with its body unchanged.

#### Scenario: Id replaced in a JSON answer
- **WHEN** the origin answers `200` with `{"id":"upstream-resp-id","status":"completed"}` to `{"model":"test"}`
- **THEN** the client receives `200` with `{"id":"<encoded-id>","status":"completed"}` and a `Content-Length`
  equal to that body's length

#### Scenario: Error answer relayed unchanged
- **WHEN** the origin answers `400` with `{"error":{"message":"bad"}}`
- **THEN** the client receives `400` with the body `{"error":{"message":"bad"}}` unchanged

### Requirement: Response metadata record
For `store` absent or true, Core SHALL capture metadata before interceptors and save it once, before forwarding the
serving deployment's encoded ID. The blob SHALL be `response_mappings/<encoded-id>/metadata.json`, containing
`deploymentName`, `initiatorBucket`, and optional `router`, not origin or upstream IDs. Metadata SHALL identify the
entry used for permissions and interceptors, which may differ from encoded `d`. Interceptor reentry SHALL NOT save metadata.

#### Scenario: Stored response through two interceptors
- **WHEN** user `test-user` creates a stored response on model `m` through interceptors `a` and `b`
- **THEN** Core saves one metadata blob with `deploymentName: m` and `initiatorBucket: Users/test-user/`, and the same
  encoded ID passes through both interceptors

#### Scenario: Alias selects a serving model
- **WHEN** a caller creates a stored response through alias `assistant` targeting model `m`
- **THEN** the encoded ID names serving model `m`, while metadata records the entry used to authorize read-back through the alias

### Requirement: Unstored responses
When the create body has `store: false`, Core SHALL encode the origin's response ID but SHALL NOT save response
metadata. Later item operations SHALL answer `404` because metadata is absent.

#### Scenario: store false
- **WHEN** a client creates a response with `{"model":"test","store":false}` and retrieves its returned ID
- **THEN** the create answer carries an encoded ID and the GET answers `404`

### Requirement: Streaming create (stream true, background false)
When `stream` is true, Core SHALL relay the origin's SSE stream and encode the ID of each event's `response` object.
For a stored response it SHALL save metadata once, on the first ID-bearing event, before forwarding that event.

#### Scenario: Ids rewritten in every event
- **WHEN** the origin streams `response.created` and `response.completed`, both with response ID `resp-1`
- **THEN** both events carry the same encoded ID, and metadata is saved only once

### Requirement: Terminal stream event
Core SHALL hold back an event whose SSE `event:` name is `response.completed` or `response.incomplete`, drop every
event after it, and send it when the origin closes its stream. An event that names the terminal type only in its
data `type` field SHALL be relayed as an ordinary event.

#### Scenario: Events after the terminal one
- **WHEN** the origin streams `event: response.completed`, then `event: response.output_text.delta`, then closes
- **THEN** the client receives `response.completed` last, after the origin closed, and no `response.output_text.delta`
  that followed it

### Requirement: Streaming request answered without SSE
When `stream` is true and the origin answers without `Content-Type: text/event-stream`, Core SHALL process the body
as a buffered answer, including ID encoding and metadata creation for a stored successful response.

#### Scenario: Origin ignores stream
- **WHEN** a client sends `{"model":"m","stream":true}` and the origin answers `200` JSON with `{"id":"resp_up"}`
- **THEN** the client receives an encoded ID and Core saves its metadata

### Requirement: Background create without streaming (stream false, background true)
When `background` is true and `stream` is not, Core SHALL encode the origin's response ID and await background-job
registration before ending the client response. Successful registration transfers completion to the background job.
Failed registration SHALL still forward the rewritten buffered answer and release the request's resources.
An error answer or an answer without a string ID SHALL create no background job and SHALL release its resources.

#### Scenario: Registration pending
- **WHEN** the origin returns an ID and saving the background job is still pending
- **THEN** Core does not end the client response or invalidate the request key until registration settles

#### Scenario: Job record write fails
- **WHEN** writing the background job record fails
- **THEN** the client receives the rewritten answer, no job is scheduled, and Core invalidates the request key

### Requirement: Background create with streaming (stream true, background true)
When `background` and `stream` are both true, Core SHALL write the background job record on the first ID-bearing
event before forwarding it, and at stream end SHALL delete that record and cancel its schedule; usage is accounted at
stream end only if this deletion removed the record. If the client disconnects mid-stream, the record SHALL stay and,
for a deployment that is not a `Model`, the job is finished by polling (for a `Model`, see Client gone from a model's
background stream).

#### Scenario: Stream completes
- **WHEN** a client sends `{"model":"test","stream":true,"background":true}` and the origin streams
  `response.created` then `response.completed`
- **THEN** Core writes `background_jobs/<encoded-id>` on the first event, and when the stream ends deletes it and
  removes the job from the poll schedule

#### Scenario: Client disconnects
- **WHEN** the client of application `app` closes the connection after `response.created`
- **THEN** `background_jobs/<encoded-id>` remains and the scheduler polls the job until it is terminal

### Requirement: Client gone from a model's background stream
When the client of a streamed background request to a `Model` disconnects, Core SHALL read the origin stream to its
end, record its usage, write the pass's analytics row and delete the request key, leaving the job record and its
schedule entry. The separate polling key SHALL remain usable for the scheduled poll.

#### Scenario: Model client disconnects
- **WHEN** the client of model `test` closes the connection after `response.created` and the origin stream completes
- **THEN** Core records the stream's usage, `background_jobs/<encoded-id>` remains, and scheduled polling uses the
  separate polling key rather than the invalidated request key

### Requirement: Background job record
Core SHALL store a background job in `background_jobs/<encoded-id>`. It SHALL hold separately encrypted polling and
request keys, the initiator bucket, trace and span IDs, initiator identity, request headers, method, URI, timestamp and
body, deployment and upstream information. IDs needed to address the origin SHALL be read from the encoded response ID.

#### Scenario: Keys never stored in clear
- **WHEN** a background job is saved
- **THEN** its polling and request keys are ciphertext, and its request body is the body sent to the origin

### Requirement: Polling request
Core SHALL poll a background job by sending `GET <backgroundJob.localBaseUrl>/openai/v1/responses/<dialId>` with header
`API-KEY` set to the job's separate polling key and a timeout of `backgroundJob.pollTimeoutMs`, so the poll passes through
Core's own item route, its access check and its interceptors. `localBaseUrl` defaults to
`http://localhost:<actual server port>`.

#### Scenario: Poll goes through Core
- **WHEN** a job `<encoded-id>` is due and `localBaseUrl` is not set on a Core listening on port 8080
- **THEN** Core sends `GET http://localhost:8080/openai/v1/responses/<encoded-id>` with `API-KEY: <the job's key>`

### Requirement: Terminal and non-terminal poll answers
Core SHALL treat a `200` poll answer as terminal when its JSON `status` is a string other than `queued` and
`in_progress` (e.g. `completed`, `failed`, `cancelled`, `incomplete`), and SHALL then finish the job; for `queued` or
`in_progress` it SHALL poll again after `min(initialPollIntervalMs * pollBackoffFactor^attempts, maxPollIntervalMs)`.

#### Scenario: In progress then completed
- **WHEN** polls of a job answer `{"status":"in_progress"}`, `{"status":"in_progress"}`, then `{"status":"completed"}`
- **THEN** with factor `2.0` Core waits `initialPollIntervalMs` before the first and second polls and twice that
  before the third, and the job finishes after the third poll

### Requirement: Poll failures
Core SHALL count a poll that fails (non-`200` status, connection error, timeout, a body that is not a JSON object) as a
failure and retry after `initialPollIntervalMs`; it SHALL give up on the job at once when the status is in
`backgroundJob.pollGiveUpStatusCodes`, or after `maxSequentialPollFailures` consecutive failures. A non-terminal answer
SHALL reset the failure count. Giving up SHALL finish the job without a result.

#### Scenario: Give-up status
- **WHEN** a poll answers `404` and `pollGiveUpStatusCodes` is `[401, 403, 404]`
- **THEN** Core polls no more, deletes `background_jobs/<dialId>`, invalidates the job's per-request key and writes an
  analytics log row

#### Scenario: Retried status
- **WHEN** polls answer `500` with `maxSequentialPollFailures: 3`
- **THEN** Core polls three times and then finishes the job without a result

### Requirement: Job scheduling across instances
Core SHALL keep due jobs in the Redis sorted set `background_job_schedule:{background_jobs:<storage prefix>}:queue`
scored by next poll time, with per-job state (`owner`, `attempts`, `errors`) in the hash
`background_job_state:{background_jobs:<storage prefix>}:<dialId>`. An instance SHALL claim a due job by moving its
score to now + `leaseTimeoutMs`, so another instance picks it up if the claimer stops.

#### Scenario: Lease expires
- **WHEN** an instance claims a job and stops before rescheduling it
- **THEN** after `leaseTimeoutMs` the job is due again and an instance whose own next check time is due claims and
  polls it

### Requirement: Instance next check time
An instance SHALL read the schedule only when its own next check time is due. The time is unset at startup, lowered
when the instance itself adds or reschedules a job (a create, a scan that finds an unscheduled record, its own poll),
and after each read set to the earliest score in the schedule, unset when the schedule is empty.

#### Scenario: All instances restarted
- **WHEN** every instance restarts while jobs are in the schedule and no new background job is created
- **THEN** no instance polls those jobs (the scan finds them already scheduled), and the scan expires them after
  `jobTtlMs`

### Requirement: Scheduler pacing
Each instance SHALL check for due jobs every `backgroundJob.schedulerTickIntervalMs` while its next check time is due
and poll at most `backgroundJob.maxParallelJobs` jobs at once, leaving the rest due for a later tick.

#### Scenario: Parallel limit reached
- **WHEN** `maxParallelJobs` is `100` and 100 polls of this instance are in flight
- **THEN** the instance claims no further job until one of them finishes

### Requirement: Scan of stored jobs
At startup and every `backgroundJob.scanIntervalMs`, Core SHALL list the blobs directly in `background_jobs` and schedule each
one for an immediate poll unless it is already scheduled, so jobs survive a Redis restart; a job whose blob is at least
`backgroundJob.jobTtlMs` old SHALL instead be expired.

#### Scenario: Redis lost the schedule
- **WHEN** `background_jobs/<encoded-id>` exists, the Redis schedule is empty, and a scan runs
- **THEN** `<encoded-id>` is scheduled with score now and polled on the next tick

#### Scenario: Existing schedule kept
- **WHEN** a scan finds a job already in the schedule with a future score
- **THEN** the score is not changed

### Requirement: Application job records scanned
Encoded response IDs SHALL contain no path separators, including for resource applications whose deployment names
contain `/`. Their job records SHALL be directly inside `background_jobs` and eligible for scanning and expiry.

#### Scenario: Custom application job
- **WHEN** a resource application's encoded job record is older than `jobTtlMs` and a scan runs
- **THEN** Core expires the record like a model's job record

### Requirement: Job expiry
Core SHALL expire a job found by the scan with age at least `backgroundJob.jobTtlMs` by deleting its record and
finishing it without a result. Expiry SHALL NOT delete the response metadata, so `GET` by id still reaches the origin.

#### Scenario: Job older than the TTL
- **WHEN** a scan finds `background_jobs/<encoded-id>` created more than `86400000` ms ago (the default `jobTtlMs`)
- **THEN** Core deletes the record, invalidates the job's per-request key, writes an analytics log row without usage,
  and records no usage against limits

### Requirement: Job finished once
Core SHALL finish a background job exactly once, by whichever path first deletes its record: a terminal poll, a
client `GET` by id that returns a terminal body, the end of a background stream, giving up, or expiry. Finishing with a
result whose `usage` is not empty SHALL add that usage to the initiator's limits (models only) and to the trace's
token stats; every finish SHALL invalidate the per-request key and write one analytics log row.

#### Scenario: Client GET finishes the job
- **WHEN** model `m` serves a background job and a client sends `GET /openai/v1/responses/<encoded-id>` while its job
  record exists and the origin answers `200`
  `{"status":"completed","usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15}}`
- **THEN** Core deletes `background_jobs/<encoded-id>`, grows the initiator's `m/tokens` limit record by 15 once, and
  removes the job from the poll schedule

#### Scenario: Record already gone
- **WHEN** a poll returns a terminal body but the record was deleted concurrently
- **THEN** Core records no usage, does not invalidate the key and writes no analytics log row

### Requirement: Translated job charged at finish
A finish other than at the end of a background stream SHALL charge a `Model`'s limits even when the model serves the
Responses interface in `translator` mode, which app-to-model-accounting otherwise exempts.

#### Scenario: Translated model job polled to the end
- **WHEN** model `m` serves `openaiResponses` in `translator` mode and a poll of its non-streaming background job
  returns `{"status":"completed","usage":{"total_tokens":15}}`
- **THEN** the initiator's `m/tokens` limit record grows by 15

### Requirement: Item routes
Core SHALL serve `GET /openai/v1/responses/{id}`, `POST /openai/v1/responses/{id}/cancel` and
`DELETE /openai/v1/responses/{id}`, with an encoded response ID. An ID with no metadata SHALL get `404` with an
`invalid_request_error` body naming the missing ID. Invalid encoded IDs SHALL fail processing; legacy IDs are not supported.

#### Scenario: Unknown id
- **WHEN** a client retrieves a valid encoded ID with no saved metadata
- **THEN** Core answers `404` with an `invalid_request_error` naming the ID

#### Scenario: Legacy id
- **WHEN** a client retrieves a legacy `dial_` ID
- **THEN** Core does not interpret it as a supported response ID

### Requirement: Only the initiator reads a response
Core SHALL check metadata before invoking any interceptor. It SHALL answer `403` with body `Access denied` when the
caller's initiator bucket (`Users/<sub>/` or `Keys/<project>/`) differs from metadata's `initiatorBucket`. Deployment
permissions and interceptor selection SHALL use metadata's deployment, including current alias and router grants.

#### Scenario: Another user
- **WHEN** metadata records `Users/other-user/` and user `test-user` retrieves the response
- **THEN** Core answers `403` and invokes neither an interceptor nor an origin

### Requirement: Item request to the origin
After permissions and interceptors, Core SHALL send the item operation to deployment `d` from the decoded response ID,
using original ID `o` in the origin URI. It SHALL pin configured model upstream `u` when present, but SHALL NOT require
an upstream ID for applications or models without configured upstreams. It SHALL send the client's method and query,
no body, and the origin headers `API-KEY`, `X-DIAL-DEPLOYMENT-ID`, `X-UPSTREAM-KEY`, `X-UPSTREAM-ENDPOINT` and
`X-UPSTREAM-EXTRA-DATA`.

#### Scenario: Configured model upstream
- **WHEN** the encoded ID contains `d: m`, `o: resp-1`, `u: up-a` and the client cancels the response
- **THEN** Core invokes model `m`'s upstream `up-a` with original ID `resp-1` and no request body

#### Scenario: Application without upstreams
- **WHEN** the encoded ID contains `d: app`, `o: resp-1` and no `u`
- **THEN** Core invokes application's Responses endpoint with original ID `resp-1`

### Requirement: Item operation preconditions
Core SHALL answer `503` with body `Deployment for response_id does not support Responses API` when the metadata's
deployment no longer serves Responses, and `400` when encoded upstream `u` matches no configured upstream, without
calling the origin.

#### Scenario: Upstream removed from config
- **WHEN** encoded `u` is `missing-upstream-key` and the model no longer has that configured upstream
- **THEN** Core answers `400` with body `Unknown upstream id missing-upstream-key` and calls no origin

### Requirement: Item answer relayed
For an item answer that is not an SSE stream, Core SHALL relay the origin's status, its `Content-Type` and a
`Content-Length` of the body it sends. For a `200`
JSON object it SHALL replace `id` with the dial id when `id` equals the encoded original ID `o`; any other body
SHALL be sent unchanged.

#### Scenario: Id restored on GET
- **WHEN** the origin answers `200` `{"id":"upstream-id-123","status":"completed"}` with `Content-Type:
  application/json`
- **THEN** the client receives `200` `{"id":"<encoded-id>","status":"completed"}` with
  `Content-Type: application/json`

#### Scenario: Empty body
- **WHEN** the origin answers `200` with an empty body and no `Content-Type`
- **THEN** the client receives `200` with an empty body, `Content-Length: 0` and no `Content-Type`

### Requirement: Retrieve as a stream
When the origin answers a `GET` by id with `Content-Type: text/event-stream`, Core SHALL relay the SSE stream with the
`response.id` equal to the encoded original ID `o` replaced by the dial id in each event. Core SHALL pass the query (e.g. `stream=true&starting_after=42`)
to the origin unchanged and SHALL NOT interpret it, so resuming a stream is the origin's behaviour.

#### Scenario: Resumed stream
- **WHEN** a client sends `GET /openai/v1/responses/<encoded-id>?stream=true` and the origin streams
  `response.created` and `response.completed` with `"id":"upstream-id-stream"`
- **THEN** the origin is called at `http://adapter/responses/upstream-id-stream?stream=true` and the client receives
  both events with `"id":"<encoded-id>"`

### Requirement: Delete
Core SHALL answer `409` with body `Cannot delete response while background job is in progress` to `DELETE` while a
job record exists for the ID. Otherwise it SHALL forward DELETE to the origin and remove metadata after a successful
deletion. Failed deletions SHALL retain metadata.

#### Scenario: Job still running
- **WHEN** the response has an active background job and the client deletes it
- **THEN** Core answers `409`, calls no origin, and retains metadata

#### Scenario: Delete succeeds
- **WHEN** no job record exists and the origin answers DELETE with `200`
- **THEN** Core removes metadata and relays that answer; a later GET returns `404` without invoking interceptors or the origin

#### Scenario: Delete fails
- **WHEN** the origin answers DELETE with a non-200 status
- **THEN** Core relays that answer and retains metadata

### Requirement: Cancel
Core SHALL forward `POST .../cancel` to the origin and relay its answer, without changing the job record or schedule;
a cancelled background job SHALL finish when a later poll or client `GET` sees its terminal `status` (`cancelled`).

#### Scenario: Cancel then poll
- **WHEN** a client cancels `<encoded-id>` and the next poll answers `{"status":"cancelled"}`
- **THEN** the cancel answer is the origin's, and the job finishes on that poll

### Requirement: No input items listing
Core SHALL NOT serve an input-items listing for a response: `GET /openai/v1/responses/{id}/input_items` matches no
Responses route and is handled by the config routes.

#### Scenario: Input items requested
- **WHEN** a client sends `GET /openai/v1/responses/<encoded-id>/input_items` and no config route matches the path
- **THEN** Core answers `404` with body `Route is not found`

### Requirement: Metadata expiry
Core SHALL delete response metadata 30 days after its blob's creation time (last-modified time if creation time is
unavailable). Housekeeping SHALL run every 24 hours after a random initial offset up to 4 hours. After expiry, item
operations SHALL answer `404`.

#### Scenario: Metadata older than 30 days
- **WHEN** housekeeping finds `response_mappings/<encoded-id>/metadata.json` created 31 days ago
- **THEN** Core deletes it and subsequent item operations answer `404`

### Requirement: Application metadata expires
Encoding SHALL keep resource application response metadata at the same folder depth as model metadata, so housekeeping
SHALL expire it by the same rules.

#### Scenario: Custom application metadata
- **WHEN** a resource application's metadata is 31 days old
- **THEN** housekeeping deletes it like model metadata

### Requirement: Background job settings
Core SHALL read the `backgroundJob` block of the static settings with these code defaults: `initialPollIntervalMs`
`10000`, `maxPollIntervalMs` `300000`, `pollBackoffFactor` `2.0`, `maxSequentialPollFailures` `10`, `jobTtlMs`
`86400000`, `leaseTimeoutMs` `300000`, `maxParallelJobs` `100`, `scanIntervalMs` `600000`, `schedulerTickIntervalMs`
`5000`, `pollTimeoutMs` `300000`, `pollGiveUpStatusCodes` `[401, 403, 404]`, `localBaseUrl` unset.

#### Scenario: Block omitted
- **WHEN** the settings file has no `backgroundJob` block
- **THEN** jobs are first polled 10 s after creation, expire after 24 h, and give up on `401`, `403` or `404`

### Requirement: Create through interceptors
When the selected deployment has interceptors, Core SHALL send the create request to the first interceptor's Responses
URI with a per-request key in `API-KEY` and `X-DIAL-DEPLOYMENT-ID: <deployment>`, relaying its answer without
rewriting ids; a call back to `POST /openai/v1/responses` with that key SHALL go to the next interceptor, and from the
last one to the initial deployment whatever the body's `model`.

#### Scenario: Last interceptor calls back
- **WHEN** deployment `m` has interceptors `[a, b]` and interceptor `b` calls `POST /openai/v1/responses` with its
  per-request key and `{"model":"other"}`
- **THEN** Core forwards the request to deployment `m`'s origin and hands out a `<encoded-id>` id

#### Scenario: Interceptor missing from config
- **WHEN** the deployment lists interceptor `guard` and the config has no interceptor `guard`
- **THEN** Core answers `404` with body `Interceptor is not found`

### Requirement: Item operations through interceptors
After metadata authorization, Core SHALL send an item operation to the interceptors selected for the metadata's
deployment. Interceptors SHALL receive the encoded ID, the client's method and query, and no forwarded request body.
Reentry SHALL advance through the chain; only the final serving deployment uses decoded original ID `o` and upstream `u`.

#### Scenario: Interceptor override paths
- **WHEN** interceptor `guard` has `getOpenaiResponsesById: /get/{id}` under `http://adapter/root/` and a permitted
  caller retrieves an encoded ID with query `stream=true`
- **THEN** guard receives `GET http://adapter/root/get/<encoded-id>?stream=true`, with no request body

### Requirement: Item request to an embedded origin
When serving deployment `d` uses a plugin URL, Core SHALL invoke that plugin with original ID `o`, the client's method
and query, no body, and the headers of "Item request to the origin". The path SHALL be the plugin URL's path followed
by `/openai/v1/responses/<original-id>` and `/cancel` for cancel. Applications without configured upstreams SHALL omit
`u` and resolve the plugin from deployment configuration.

#### Scenario: Stored response read back from a plugin
- **WHEN** application `app` declares `interfaces.openaiResponses: {"base_url": "dial-plugin://p1"}`, a client
  creates a response on it and the `test-origin` plugin answers `{"id": "plugin-resp-1", ...}`
- **THEN** Core encodes `d: app` and `o: plugin-resp-1` without `u`, saves caller metadata, and a
  following `GET /openai/v1/responses/<dial id>` reaches the plugin as `GET /openai/v1/responses/plugin-resp-1`

#### Scenario: Cancel reaches the plugin
- **WHEN** the same client sends `POST /openai/v1/responses/<dial id>/cancel`
- **THEN** the plugin receives `POST /openai/v1/responses/plugin-resp-1/cancel`

#### Scenario: Plugin gone before the item operation
- **WHEN** an admin deletes `plugins.p1` after the response was created and the client sends
  `GET /openai/v1/responses/<dial id>`
- **THEN** Core answers `500` with `Failed to process response operation`, as it does when an HTTP origin cannot be
  reached, and calls no plugin

#### Scenario: Item operation reaches a translator's plugin
- **WHEN** model `m` serves `openaiResponses` in `translator` mode through a translator with `baseUrl: dial-plugin://p1`,
  a client creates a response on it, the plugin answers `{"id": "plugin-resp-2", ...}`, and the client sends
  `GET /openai/v1/responses/<dial id>`
- **THEN** the plugin receives `GET /openai/v1/responses/plugin-resp-2`

### Requirement: Background completion ownership
Core SHALL wait for pending job registration before deciding whether a broken background stream writes an error
analytics row. Successful registration SHALL leave that terminal row to background-job completion. Failed registration
SHALL allow the request's error row. Buffered background answers SHALL release request resources only when no job was
registered; a registered job owns subsequent completion.

#### Scenario: Broken stream while registration succeeds
- **WHEN** a background stream breaks while saving its job is pending and the save then succeeds
- **THEN** the broken-stream path writes no error analytics row; the job owns terminal accounting

#### Scenario: Broken stream while registration fails
- **WHEN** a background stream breaks while saving its job is pending and the save then fails
- **THEN** the request may write its error analytics row after registration settles

### Requirement: Encrypted content affinity
For a model with at least one entry in `upstreams`, Core SHALL stamp every `encrypted_content` string at any depth of
each Responses answer item, and the `id` of each `reasoning` item, with the `id` of the upstream that produced it, in
JSON and streamed answers. When a later `POST /openai/v1/responses` to such a model has stamped items in `input`, Core
SHALL restore them and send the request to the stamped upstream.

#### Scenario: Echoed reasoning goes back to its upstream
- **WHEN** model `m` has upstreams `up-a` and `up-b`, a first request gets a `reasoning` item with `id` `rs_1` and
  `encrypted_content` `cipher-xyz`, and the client sends that item back in the `input` of a second request
- **THEN** the second request reaches the same upstream as the first, and its origin body carries the item with `id`
  `rs_1` and `encrypted_content` `cipher-xyz`

#### Scenario: Echoed agent message and compaction go back to their upstream
- **WHEN** model `m` has upstreams `up-a` and `up-b`, a first request gets a `compaction` item with `id` `cmp_1` and
  `encrypted_content` `cipher-cmp` and an `agent_message` item whose `content` holds an `output_text` part and an
  `encrypted_content` part with `encrypted_content` `cipher-am`, and the client sends both items back in the `input`
  of a second request
- **THEN** the first answer carries `id` `cmp_1`, the `agent_message` `id` and its `output_text` part unchanged and
  both `encrypted_content` values stamped; the second request reaches the same upstream as the first, and its origin
  body carries `cipher-cmp` and `cipher-am`

#### Scenario: Streamed encrypted content is stamped
- **WHEN** a streamed answer of model `m` has a `response.output_item.done` event whose `compaction` item has
  `encrypted_content`, a `response.content_part.done` event whose `part` has `encrypted_content`, an event of a type
  Core does not know with `encrypted_content` at its top level, and a `response.completed` event whose
  `response.output` holds the `compaction` item
- **THEN** the client receives every one of these `encrypted_content` values stamped, and the `id` and `item_id`
  values unchanged

### Requirement: Encrypted items from an unavailable or another upstream dropped
When the `input` of `POST /openai/v1/responses` to a model with `upstreams` holds stamped items, Core SHALL send the
request to the upstream of the first item stamped by an upstream that is in the model's `upstreams`, and SHALL remove
from `input` every item, of any type, that this upstream could not decrypt. Other items keep their order.

#### Scenario: Reasoning from two upstreams
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `reasoning` item stamped by `up-a`, a
  `reasoning` item stamped by `up-b`, and a user message
- **THEN** Core answers with the origin's `200`, the request reaches `up-a`, and the origin `input` is the `up-a` item,
  restored, followed by the user message

#### Scenario: Stamped upstream no longer configured
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `reasoning` item stamped by `up-old`, a
  `reasoning` item stamped by `up-a`, and a user message
- **THEN** Core answers with the origin's `200`, the request reaches `up-a`, and the origin `input` is the `up-a` item,
  restored, followed by the user message

#### Scenario: Only a removed upstream is stamped
- **WHEN** the `input` holds a `reasoning` item stamped by `up-old`, which `m` does not have, and a user message
- **THEN** Core answers with the origin's `200` without pinning an upstream, and the origin `input` is the user message

#### Scenario: Items of other types from two upstreams
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `compaction` item stamped by `up-b`, an
  `agent_message` item whose `encrypted_content` part is stamped by `up-a`, a `reasoning` item stamped by `up-b`, and a
  user message
- **THEN** the request reaches `up-b`, and the origin `input` is the `compaction` item and the `reasoning` item,
  restored, followed by the user message

### Requirement: Encrypted items that cannot be decrypted
Core SHALL treat an item as one the chosen upstream cannot decrypt when it is stamped by an upstream that is not in the
model's `upstreams`, by another upstream than the chosen one, or by two different upstreams in its stamps (the `id` of
a `reasoning` item and any of its `encrypted_content` values). Core SHALL log one warning per request that removed
items, with their count. The removed items are not sent again on later turns.

#### Scenario: Reasoning with inconsistent stamps
- **WHEN** `input` holds a `reasoning` item whose `id` is stamped by `up-a` and whose `encrypted_content` is stamped by
  `up-b`, followed by a `reasoning` item stamped by `up-b`
- **THEN** the first item is removed, the request reaches `up-b`, and the origin `input` holds the second item

#### Scenario: Agent message with parts from two upstreams
- **WHEN** `input` holds an `agent_message` item with one `encrypted_content` part stamped by `up-a` and one stamped by
  `up-b`, followed by a `reasoning` item stamped by `up-b`
- **THEN** the first item is removed, the request reaches `up-b`, and the origin `input` holds the second item
