# responses-api Specification

## Purpose
The OpenAI Responses interface as Core serves it: creating a response in its stream / background combinations, the
`dial_` response id Core hands out and maps back to the deployment, the item operations on that id (retrieve, cancel,
delete), the background-job lifecycle Core runs to finish and account for background responses, the expiry of jobs and
id mappings, and the Responses interceptor hops. How the origin request is built is deployment-origin, the per-request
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
Core SHALL hand out response ids of the form `dialenc_<payload>`, where `<payload>` is the unpadded base64url of the JSON
object `{"u":<upstream id>,"o":<origin response id>,"d":<deployment name>}`: the `id` of the upstream that served the
create request (see "Upstream in the response id"), the id the origin gave the response, and the name of the deployment that served it. An id holds only
`A-Z`, `a-z`, `0-9`, `-` and `_`. Core SHALL NOT keep a record that maps an id to these values.

#### Scenario: Id built from the deployment name
- **WHEN** deployment `gpt-5.4-2026-03-05` with upstream `id: up-1` serves a create request and the origin answers
  `{"id":"resp_abc"}`
- **THEN** the id the client receives starts with `dialenc_` and its payload decodes to
  `{"u":"up-1","o":"resp_abc","d":"gpt-5.4-2026-03-05"}`

#### Scenario: Custom application id
- **WHEN** the custom application `applications/<bucket>/app` serves a create request
- **THEN** the id the client receives contains no `/`, and `GET /openai/v1/responses/<id>` needs no `%2F`

### Requirement: Upstream in the response id
Core SHALL put `u` in a response id only when the deployment is a model with configured `upstreams`; for any other
deployment the id SHALL carry no `u`, since its only upstream is made from its endpoint, which must not reach the client.
An item operation SHALL pin the upstream to `u` only when the deployment has configured `upstreams` when the operation
runs, and SHALL pick an upstream as for a create otherwise.

#### Scenario: Application id carries no upstream
- **WHEN** application `app` with `endpoint: http://app/openai/deployments/app/chat/completions` serves a create
  request and the origin answers `{"id":"resp_abc"}`
- **THEN** the payload of the id the client receives decodes to `{"n":"<32 hex digits>","o":"resp_abc","d":"app"}`

#### Scenario: Upstream named by the id is ignored without configured upstreams
- **WHEN** a response id names upstream `up-old` and its deployment has no configured `upstreams`
- **THEN** an item operation picks an upstream as for a create and does not answer `400`

### Requirement: Random part of an id without upstream
A response id without `u` SHALL carry `"n"`, 32 random hex digits, so each create on such a deployment gets an id that
no other response has, whatever id its origin gives.

#### Scenario: Origin that repeats an id
- **WHEN** application `app` answers two stored creates with `{"id":"resp_1"}`
- **THEN** the client gets two different ids, each with its own metadata, and both creates succeed

### Requirement: Non-streaming create (stream false, background false)
When `stream` is absent or false and `background` is absent or false, Core SHALL read the whole origin body and, for a
`200` JSON object with a string `id`, replace `id` with the response id and send the rewritten body with the origin's
headers, `Content-Length` of the rewritten body and `X-UPSTREAM-ATTEMPTS`. Any other origin answer SHALL be relayed
with its body unchanged.

#### Scenario: Id replaced in a JSON answer
- **WHEN** the origin answers `200` with `{"id":"upstream-resp-id","status":"completed"}` to `{"model":"test"}`
- **THEN** the client receives `200` with `{"id":"<response id>","status":"completed"}`, where the payload of the id
  names `upstream-resp-id` and deployment `test`, and a `Content-Length` equal to that body's length

#### Scenario: Error answer relayed unchanged
- **WHEN** the origin answers `400` with `{"error":{"message":"bad"}}`
- **THEN** the client receives `400` with the body `{"error":{"message":"bad"}}` unchanged

### Requirement: Response metadata record
When the create body has `store` absent or true, Core SHALL, for each response id it hands out, write the blob resource
`response_metadata/<response id>/metadata.json` holding `deploymentName` and `initiatorBucket`: the deployment that served
the create request, and `Users/<sub>/` for a JWT user or `Keys/<project>/` for an API key. It SHALL add `router` when the
answer names a router or an alias. A write that fails, as when the id already has metadata, SHALL fail the create request.

#### Scenario: Mapping written for a stored response
- **WHEN** user `test-user` creates a response on deployment `test` and the origin answers `{"id":"upstream-resp-id"}`
- **THEN** Core writes `response_metadata/<response id>/metadata.json` with `deploymentName: test` and
  `initiatorBucket: Users/test-user/`, and nothing else, and the client gets `<response id>`

#### Scenario: Answer named by a router
- **WHEN** a router in decision mode chose deployment `gpt` for a response the client asked of router `r`
- **THEN** the metadata holds `deploymentName: gpt` and `router: r`

### Requirement: Unstored responses
When the create body has `store: false`, Core SHALL still replace the origin's id with a response id but SHALL NOT write
metadata, so every later item operation on that id answers `404`. With `background: true` as well, Core records no usage
for the job: a non-streaming create still writes the job record, whose first poll answers `404`, so Core gives the job
up; a streaming create writes no record.

#### Scenario: store false
- **WHEN** a client creates a response with `{"model":"test","store":false}` and then sends
  `GET /openai/v1/responses/<the returned id>`
- **THEN** the create answer carries a response id and the GET answers `404`

#### Scenario: store false with background
- **WHEN** a client creates a non-streaming response with `{"model":"test","store":false,"background":true}` and the job
  is polled
- **THEN** the poll answers `404`, Core gives the job up, deletes its record, invalidates its key and records no usage

### Requirement: Streaming create (stream true, background false)
When `stream` is true, Core SHALL relay the origin's SSE stream as it arrives and, in every event whose data has a
`response` object whose `id` equals the first such event's id, replace that id with one response id (other ids pass
unchanged), writing the metadata when the first such event arrives.

#### Scenario: Ids rewritten in every event
- **WHEN** the origin streams `event: response.created` and `event: response.completed`, each with data
  `{"response":{"id":"upstream-resp-stream"}}`
- **THEN** the client receives both events with the same response id, whose payload names `upstream-resp-stream`, and no
  event carries `upstream-resp-stream` as its id

### Requirement: Terminal stream event
Core SHALL hold back an event whose SSE `event:` name is `response.completed` or `response.incomplete`, drop every
event after it, and send it when the origin closes its stream. An event that names the terminal type only in its
data `type` field SHALL be relayed as an ordinary event.

#### Scenario: Events after the terminal one
- **WHEN** the origin streams `event: response.completed`, then `event: response.output_text.delta`, then closes
- **THEN** the client receives `response.completed` last, after the origin closed, and no `response.output_text.delta`
  that followed it

### Requirement: Streaming request answered without SSE
When `stream` is true and the origin answers without `Content-Type: text/event-stream`, Core SHALL relay the body
unchanged: the origin's id reaches the client and Core writes no metadata or background job record.

#### Scenario: Origin ignores stream
- **WHEN** a client sends `{"model":"m","stream":true}` and the origin answers `200` `application/json`
  `{"id":"resp_up"}`
- **THEN** the client receives `{"id":"resp_up"}` and no `response_metadata/...` blob is written

### Requirement: Background create without streaming (stream false, background true)
When `background` is true and `stream` is not, Core SHALL relay the origin's answer with its id replaced as for a
non-streaming create, and before ending the client response SHALL write a background job record for that response id and
schedule it for polling. The per-request key's longer TTL is app-to-model-accounting's.

#### Scenario: Queued answer returned at once
- **WHEN** a client sends `{"model":"test","background":true}` and the origin answers `200`
  `{"id":"upstream-resp-id","status":"queued"}`
- **THEN** the client receives `{"id":"<response id>","status":"queued"}`, Core writes the blob
  `background_jobs/<response id>`, and the job is polled `backgroundJob.initialPollIntervalMs` later

#### Scenario: Job record write fails
- **WHEN** writing the background job record fails
- **THEN** the client still receives the rewritten answer, no job is scheduled, Core invalidates the per-request key
  and records no usage

### Requirement: Background create with streaming (stream true, background true)
When `background` and `stream` are both true, Core SHALL write the background job record when it writes the metadata
for the first event, and when the stream ends SHALL delete that record and cancel its schedule; usage is accounted at
stream end only if this deletion removed the record. If the client disconnects mid-stream, the record SHALL stay and,
for a deployment that is not a `Model`, the job is finished by polling (for a `Model`, see Client gone from a model's
background stream).

#### Scenario: Stream completes
- **WHEN** a client sends `{"model":"test","stream":true,"background":true}` and the origin streams
  `response.created` then `response.completed`
- **THEN** Core writes `background_jobs/<response id>` on the first event, and when the stream ends deletes it and
  removes the job from the poll schedule

#### Scenario: Client disconnects
- **WHEN** the client of application `app` closes the connection after `response.created`
- **THEN** `background_jobs/<response id>` remains and the scheduler polls the job until it is terminal

### Requirement: Client gone from a model's background stream
When the client of a streamed background request to a `Model` disconnects, Core SHALL read the origin stream to its
end, record its usage, write the pass's analytics row and delete the per-request key, leaving the job record and its
schedule entry; the first poll of the job then answers `401` and the job is given up.

#### Scenario: Model client disconnects
- **WHEN** the client of model `test` closes the connection after `response.created` and the origin stream completes
- **THEN** Core records the stream's usage, `background_jobs/dial_test_<uuid>` remains, and the first poll answers
  `401` and gives the job up

### Requirement: Background job record
Core SHALL store a background job as a blob resource in bucket `background_jobs` named by the response id, holding the
per-request key encrypted with the credential encryption service, the trace and span ids, whether the request was the
trace root, the initiator's identity (user id, roles, project, claims) and bucket, the request headers, method, URI,
timestamp and body, the deployment name and the upstream endpoint.

#### Scenario: Key never stored in clear
- **WHEN** a background job is saved for a request whose per-request key is `k`
- **THEN** the blob `background_jobs/<response id>` carries `perRequestKey` as a Base64 ciphertext, not `k`, and
  `requestBody` equal to the body Core sent to the origin

#### Scenario: Initiator bucket recorded
- **WHEN** user `test-user` creates a background response
- **THEN** the job record carries `initiatorBucket: Users/test-user/`

### Requirement: Polling request
Core SHALL poll a background job by sending `GET <backgroundJob.localBaseUrl>/openai/v1/responses/<dialId>` with header
`API-KEY` set to the job's per-request key and a timeout of `backgroundJob.pollTimeoutMs`, so the poll passes through
Core's own item route, its access check and its interceptors. `localBaseUrl` defaults to
`http://localhost:<actual server port>`.

#### Scenario: Poll goes through Core
- **WHEN** a job `dial_m_abc` is due and `localBaseUrl` is not set on a Core listening on port 8080
- **THEN** Core sends `GET http://localhost:8080/openai/v1/responses/dial_m_abc` with `API-KEY: <the job's key>`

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
- **WHEN** `background_jobs/dial_m_abc` exists, the Redis schedule is empty, and a scan runs
- **THEN** `dial_m_abc` is scheduled with score now and polled on the next tick

#### Scenario: Existing schedule kept
- **WHEN** a scan finds a job already in the schedule with a future score
- **THEN** the score is not changed

### Requirement: Job expiry
Core SHALL expire a job found by the scan with age at least `backgroundJob.jobTtlMs` by deleting its record and
finishing it without a result. Expiry SHALL NOT delete the response metadata, so `GET` by id still reaches the origin.

#### Scenario: Job older than the TTL
- **WHEN** a scan finds `background_jobs/<response id>` created more than `86400000` ms ago (the default `jobTtlMs`)
- **THEN** Core deletes the record, invalidates the job's per-request key, writes an analytics log row without usage,
  and records no usage against limits

### Requirement: Job finished once
Core SHALL finish a background job exactly once, by whichever path first deletes its record: a terminal poll, a
client `GET` by id that returns a terminal body, the end of a background stream, giving up, or expiry. Finishing with a
result whose `usage` is not empty SHALL add that usage to the initiator's limits (models only) and to the trace's
token stats; every finish SHALL invalidate the per-request key and write one analytics log row.

#### Scenario: Client GET finishes the job
- **WHEN** model `m` serves a background job and a client sends `GET /openai/v1/responses/dial_m_abc` while its job
  record exists and the origin answers `200`
  `{"status":"completed","usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15}}`
- **THEN** Core deletes `background_jobs/dial_m_abc`, grows the initiator's `m/tokens` limit record by 15 once, and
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
`DELETE /openai/v1/responses/{id}`, where `{id}` is an id Core or an interceptor handed out. An id that cannot name
metadata (see "Ids that name metadata"), or that has no metadata, SHALL get `404` with body
`{"error":{"message":"Response with id '<id>' not found.","display_message":"Response with id '<id>' not found.",
"type":"invalid_request_error"}}`, without a call to an interceptor or an origin.

#### Scenario: Unknown id
- **WHEN** a client sends `GET /openai/v1/responses/<response id>` and no metadata exists for it
- **THEN** Core answers `404` with the `invalid_request_error` body naming that id

#### Scenario: Id without the dial prefix
- **WHEN** a client sends `GET /openai/v1/responses/resp_123` and no metadata exists for `resp_123`
- **THEN** Core answers `404` with the `invalid_request_error` body naming `resp_123`

#### Scenario: Id from before the upgrade
- **WHEN** a client sends `GET /openai/v1/responses/dial_test_0123456789abcdef0123456789abcdef`
- **THEN** Core answers `404` with the `invalid_request_error` body naming that id

### Requirement: Ids that name metadata
Core SHALL build a storage path only from an id made of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~`, `=` and `-`, other than `.`
and `..`; an item operation on any other id SHALL read no storage.

#### Scenario: Id that cannot name metadata
- **WHEN** a client sends `GET /openai/v1/responses/..`
- **THEN** Core reads no storage and answers `404`

### Requirement: Only the initiator reads a response
Core SHALL answer `403` with body `Access denied` to an item operation when the caller's initiator bucket
(`Users/<sub>/` or `Keys/<project>/`) differs from the metadata's `initiatorBucket`. Core SHALL check this before
invoking any interceptor or origin, for GET, cancel and delete, including calls made with an interceptor's per-request
key.

#### Scenario: Another user
- **WHEN** the metadata of `<response id>` has `initiatorBucket: Users/other-user/` and user `test-user` sends
  `GET /openai/v1/responses/<response id>`
- **THEN** Core answers `403` with body `Access denied` and sends nothing to an interceptor or an origin

#### Scenario: Cancel or delete by another user
- **WHEN** the deployment has a Responses interceptor and another user cancels or deletes the response
- **THEN** Core answers `403` before it calls the interceptor or the origin and keeps the metadata

#### Scenario: Missing response with an interceptor key
- **WHEN** an interceptor calls an item route with its per-request key and the id has no metadata
- **THEN** Core answers `404` and sends nothing to the next interceptor or the origin

### Requirement: Item request to the origin
Core SHALL send an item operation to the metadata's deployment with the client's method, no body, the client's query
string, and the origin's id from the response id, at `<responses base>/<origin id>` (`/cancel` appended for cancel)
unless an override path applies; it SHALL pick the upstream by "Upstream in the response id" and send only `API-KEY` (a fresh per-request key), `X-DIAL-DEPLOYMENT-ID`, `X-UPSTREAM-KEY`,
`X-UPSTREAM-ENDPOINT` and `X-UPSTREAM-EXTRA-DATA`.

#### Scenario: Legacy endpoint
- **WHEN** the id decodes to origin id `upstream-id-123` on a deployment without `upstreams` and with
  `responsesEndpoint: http://adapter/responses`, and a client sends `POST /openai/v1/responses/<response id>/cancel`
- **THEN** the origin receives `POST http://adapter/responses/upstream-id-123/cancel`

#### Scenario: Interfaces base url
- **WHEN** the deployment declares `interfaces.openaiResponses` with base url `http://adapter` and the client sends
  `GET /openai/v1/responses/<response id>` for origin id `upstream-id-123`
- **THEN** the origin receives `GET http://adapter/openai/v1/responses/upstream-id-123`

### Requirement: Id that reaches the deployment
When the id of an item operation that reaches the deployment, after any interceptors, has metadata but does not decode
to a response id of Core, Core SHALL answer `404` without calling an origin.

#### Scenario: Interceptor id sent on to the deployment
- **WHEN** the last interceptor calls back `GET /openai/v1/responses/icpt_1` and `icpt_1` has metadata of the caller
- **THEN** Core answers `404` and sends nothing to an origin

### Requirement: Item operation preconditions
Core SHALL answer `503` with body `Deployment for response_id does not support Responses API` when the metadata's
deployment no longer serves Responses, and the route provider's `400` when the upstream id in the response id matches no
configured upstream of the deployment, without calling an origin.

#### Scenario: Upstream removed from config
- **WHEN** the response id names upstream `missing-upstream-key` and the deployment has configured upstreams, none with
  that id
- **THEN** Core answers `400` with body `Unknown upstream id missing-upstream-key` and sends nothing to an origin

### Requirement: Item answer relayed
For an item answer that is not an SSE stream, Core SHALL relay the origin's status, its `Content-Type` and a
`Content-Length` of the body it sends. For a `200`
JSON object it SHALL replace `id` with the response id when `id` equals the origin id in the response id; any other body
SHALL be sent unchanged.

#### Scenario: Id restored on GET
- **WHEN** the origin answers `200` `{"id":"upstream-id-123","status":"completed"}` with `Content-Type:
  application/json`
- **THEN** the client receives `200` `{"id":"<response id>","status":"completed"}` with
  `Content-Type: application/json`

#### Scenario: Empty body
- **WHEN** the origin answers `200` with an empty body and no `Content-Type`
- **THEN** the client receives `200` with an empty body, `Content-Length: 0` and no `Content-Type`

### Requirement: Retrieve as a stream
When the origin answers a `GET` by id with `Content-Type: text/event-stream`, Core SHALL relay the SSE stream with the
`response.id` equal to the origin id in the response id replaced by the response id in each event. Core SHALL pass the
query (e.g. `stream=true&starting_after=42`) to the origin unchanged and SHALL NOT interpret it, so resuming a stream is
the origin's behaviour.

#### Scenario: Resumed stream
- **WHEN** a client sends `GET /openai/v1/responses/<response id>?stream=true` for origin id `upstream-id-stream` and
  the origin streams `response.created` and `response.completed` with `"id":"upstream-id-stream"`
- **THEN** the origin is called at `http://adapter/responses/upstream-id-stream?stream=true` and the client receives
  both events with `"id":"<response id>"`

### Requirement: Delete
Core SHALL answer `409` with body `Cannot delete response while background job is in progress` to `DELETE` while a
job record exists for the id, and SHALL delete the metadata only when the origin answers `200`.

#### Scenario: Job still running
- **WHEN** `background_jobs/<response id>` exists and a client sends `DELETE /openai/v1/responses/<response id>`
- **THEN** Core answers `409`, sends nothing to the origin and keeps the metadata

#### Scenario: Delete succeeds
- **WHEN** no job record exists and the origin answers the `DELETE` with `200`
- **THEN** Core deletes `response_metadata/<response id>/metadata.json` and a later `GET` of the id answers `404`

#### Scenario: Origin refuses
- **WHEN** the origin answers the `DELETE` with `400`
- **THEN** the client receives the `400` body unchanged and the metadata is kept

### Requirement: Cancel
Core SHALL forward `POST .../cancel` to the origin and relay its answer, without changing the job record or schedule;
a cancelled background job SHALL finish when a later poll or client `GET` sees its terminal `status` (`cancelled`).

#### Scenario: Cancel then poll
- **WHEN** a client cancels `dial_m_abc` and the next poll answers `{"status":"cancelled"}`
- **THEN** the cancel answer is the origin's, and the job finishes on that poll

### Requirement: No input items listing
Core SHALL NOT serve an input-items listing for a response: `GET /openai/v1/responses/{id}/input_items` matches no
Responses route and is handled by the config routes.

#### Scenario: Input items requested
- **WHEN** a client sends `GET /openai/v1/responses/dial_m_abc/input_items` and no config route matches the path
- **THEN** Core answers `404` with body `Route is not found`

### Requirement: Metadata expiry
Core SHALL delete response metadata 30 days after its blob's creation time (its last-modified time where the store
gives no creation time), checked by a housekeeping pass every 24 hours that starts at a random offset of up to 4 hours;
the period is not configurable. After deletion, item operations on the id SHALL answer `404`.

#### Scenario: Mapping older than 30 days
- **WHEN** the housekeeping pass finds `response_metadata/<response id>/metadata.json` created 31 days ago
- **THEN** Core deletes it and `GET /openai/v1/responses/<response id>` answers `404`

#### Scenario: Metadata of a custom application
- **WHEN** the housekeeping pass finds metadata of a response of the custom application
  `applications/<bucket>/app` created 31 days ago
- **THEN** Core deletes it as it does for any other deployment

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
- **THEN** Core forwards the request to deployment `m`'s origin and hands out a response id whose payload names
  deployment `m`

#### Scenario: Interceptor missing from config
- **WHEN** the deployment lists interceptor `guard` and the config has no interceptor `guard`
- **THEN** Core answers `404` with body `Interceptor is not found`

### Requirement: Metadata of an interceptor's id
When the create body has `store` absent or true and an interceptor answers `200`, Core SHALL write metadata, as
"Response metadata record" describes with the initial deployment as `deploymentName`, for the id the interceptor hands
out: the `id` of a JSON answer, or `response.id` of the first SSE event that has one, before that event reaches the
client.

#### Scenario: Interceptor hands out its own id
- **WHEN** interceptor `a` of deployment `m` answers user `u`'s create with `{"id":"icpt_1"}`
- **THEN** the client gets `icpt_1`, Core writes `response_metadata/icpt_1/metadata.json` with `deploymentName: m` and
  `initiatorBucket: Users/u/`, and a `GET /openai/v1/responses/icpt_1` by another user answers `403` without a call to
  `a`

### Requirement: Existing metadata of an interceptor's id
Core SHALL keep the metadata an interceptor's id already has when it names the same `initiatorBucket` and
`deploymentName`, and SHALL NOT replace it otherwise. When the id cannot name metadata, has metadata of another owner or
deployment, or the write fails, Core SHALL drop the client's connection before the answer ends.

#### Scenario: Interceptor relays the id of the hop behind it
- **WHEN** interceptor `a` answers with the id that deployment `m` handed out to it for the same user
- **THEN** the create succeeds and the metadata `m` wrote stays as it is

#### Scenario: Interceptor hands out the id of another user's response
- **WHEN** interceptor `a` answers user `u`'s create with an id whose metadata has `initiatorBucket: Users/other/`
- **THEN** the client's connection is dropped before the answer ends and the metadata stays as it is

### Requirement: Item operations through interceptors
When the metadata's deployment has interceptors, Core SHALL send the item operation to the first interceptor with the
client's method and query, with the response id (not the origin's id, and not percent-encoded) in the URI, e.g.
`<base>/openai/v1/responses/<response id>` or the interceptor's override path with `{id}` rendered as the response id;
the interceptor's call back by id SHALL go to the next interceptor, and from the last one to the origin.

#### Scenario: Interceptor override paths
- **WHEN** interceptor `guard` declares `interfaces.openaiResponses` base url `http://adapter/root/` with
  `overridePaths` `getOpenaiResponsesById: /get/{id}` and a client sends
  `GET /openai/v1/responses/<response id>?stream=true&starting_after=42`, the metadata's deployment `m` listing `guard`
- **THEN** the interceptor receives `GET http://adapter/root/get/<response id>?stream=true&starting_after=42`

### Requirement: Delete through interceptors
When an interceptor answers a `DELETE` with `200`, Core SHALL delete the metadata of the id it sent to that interceptor,
since an interceptor that hands out ids of its own calls back with another id.

#### Scenario: Interceptor maps the id
- **WHEN** a client deletes `icpt_1` through interceptor `a`, which answers `200`
- **THEN** `response_metadata/icpt_1/metadata.json` is deleted

### Requirement: Item request to an embedded origin
When the metadata's deployment serves Responses by a plugin url, the entry's own or its translator's, Core SHALL hand
the item operation to the plugin it names (deployment-origin) with the client's method, no body, the path after the
plugin name, if any, then `/openai/v1/responses/<origin id>` (`/cancel` appended for cancel), the client's
query and the headers of "Item request to the origin". The response id for such a deployment without upstreams SHALL
carry no upstream id.

#### Scenario: Stored response read back from a plugin
- **WHEN** application `app` declares `interfaces.openaiResponses: {"base_url": "dial-plugin://p1"}`, a client
  creates a response on it and the `test-origin` plugin answers `{"id": "plugin-resp-1", ...}`
- **THEN** the response id decodes to origin id `plugin-resp-1` and names no upstream, and a
  following `GET /openai/v1/responses/<response id>` reaches the plugin as `GET /openai/v1/responses/plugin-resp-1`

#### Scenario: Cancel reaches the plugin
- **WHEN** the same client sends `POST /openai/v1/responses/<response id>/cancel`
- **THEN** the plugin receives `POST /openai/v1/responses/plugin-resp-1/cancel`

#### Scenario: Plugin gone before the item operation
- **WHEN** an admin deletes `plugins.p1` after the response was created and the client sends
  `GET /openai/v1/responses/<response id>`
- **THEN** Core answers `500` with `Failed to process response operation`, as it does when an HTTP origin cannot be
  reached, and calls no plugin

#### Scenario: Item operation reaches a translator's plugin
- **WHEN** model `m` serves `openaiResponses` in `translator` mode through a translator with `baseUrl: dial-plugin://p1`,
  a client creates a response on it, the plugin answers `{"id": "plugin-resp-2", ...}`, and the client sends
  `GET /openai/v1/responses/<response id>`
- **THEN** the plugin receives `GET /openai/v1/responses/plugin-resp-2`

### Requirement: Reasoning item affinity
For a model with at least one entry in `upstreams`, Core SHALL stamp the `id` and the `encrypted_content` of each
`reasoning` item in a Responses answer with the `id` of the upstream that produced it, in JSON and streamed answers.
When a later `POST /openai/v1/responses` to such a model has stamped `reasoning` items in `input`, Core SHALL restore
them to the values the upstream returned and send the request to the stamped upstream.

#### Scenario: Echoed reasoning goes back to its upstream
- **WHEN** model `m` has upstreams `up-a` and `up-b`, a first request gets a `reasoning` item with `id` `rs_1` and
  `encrypted_content` `cipher-xyz`, and the client sends that item back in the `input` of a second request
- **THEN** the second request reaches the same upstream as the first, and its origin body carries the item with `id`
  `rs_1` and `encrypted_content` `cipher-xyz`

### Requirement: Reasoning from an unavailable or another upstream dropped
When the `input` of `POST /openai/v1/responses` to a model with `upstreams` holds `reasoning` items, Core SHALL send
the request to the upstream of the first item stamped by an upstream that is in the model's `upstreams`, and SHALL
remove from `input` every `reasoning` item that this upstream could not decrypt. Other items keep their order.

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

### Requirement: Reasoning items that cannot be decrypted
Core SHALL treat a `reasoning` item as one the chosen upstream cannot decrypt when it is stamped by an upstream that is
not in the model's `upstreams`, by another upstream than the chosen one, or by two different upstreams in its `id` and
`encrypted_content`. Core SHALL log one warning per request that removed items, with their count. The removed reasoning
is not sent again on later turns.

#### Scenario: Reasoning with inconsistent stamps
- **WHEN** `input` holds a `reasoning` item whose `id` is stamped by `up-a` and whose `encrypted_content` is stamped by
  `up-b`, followed by a `reasoning` item stamped by `up-b`
- **THEN** the first item is removed, the request reaches `up-b`, and the origin `input` holds the second item
