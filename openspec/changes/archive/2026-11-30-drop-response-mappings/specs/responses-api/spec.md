# responses-api delta

## RENAMED Requirements

- FROM: `### Requirement: Response id mapping record`
- TO: `### Requirement: Response metadata record`

- FROM: `### Requirement: Mapping expiry`
- TO: `### Requirement: Metadata expiry`

## MODIFIED Requirements

### Requirement: Response id format
Core SHALL hand out response ids of the form `dialenc_<payload>`, where `<payload>` is the unpadded base64url of the JSON
object `{"u":<upstream id>,"o":<origin response id>,"d":<deployment name>}`: the `id` of the upstream that served the
create request (see "Upstream in the response id"), the id the origin gave the response, and the name of the deployment that served it. An id holds only
`A-Z`, `a-z`, `0-9`, `-` and `_`, so the name of a custom application needs no percent-encoding in `{id}`. Core SHALL NOT
keep a record that maps an id to these values.

#### Scenario: Id built from the deployment name
- **WHEN** deployment `gpt-5.4-2026-03-05` with upstream `id: up-1` serves a create request and the origin answers
  `{"id":"resp_abc"}`
- **THEN** the id the client receives starts with `dialenc_` and its payload decodes to
  `{"u":"up-1","o":"resp_abc","d":"gpt-5.4-2026-03-05"}`

#### Scenario: Custom application id
- **WHEN** the custom application `applications/<bucket>/app` serves a create request
- **THEN** the id the client receives contains no `/`, and `GET /openai/v1/responses/<id>` needs no `%2F`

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
answer names a router or an alias instead of the serving deployment. A write that fails, for instance because the origin
gave an id that already has metadata, SHALL fail the create request.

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

### Requirement: Job expiry
Core SHALL expire a job found by the scan with age at least `backgroundJob.jobTtlMs` by deleting its record and
finishing it without a result. Expiry SHALL NOT delete the response metadata, so `GET` by id still reaches the origin.

#### Scenario: Job older than the TTL
- **WHEN** a scan finds `background_jobs/<response id>` created more than `86400000` ms ago (the default `jobTtlMs`)
- **THEN** Core deletes the record, invalidates the job's per-request key, writes an analytics log row without usage,
  and records no usage against limits

### Requirement: Item routes
Core SHALL serve `GET /openai/v1/responses/{id}`, `POST /openai/v1/responses/{id}/cancel` and
`DELETE /openai/v1/responses/{id}`, where `{id}` is a response id. An id that does not decode, or that has no metadata,
SHALL get `404` with body `{"error":{"message":"Response with id '<id>' not found.","display_message":"Response with id
'<id>' not found.","type":"invalid_request_error"}}`, without a call to an interceptor or an origin.

#### Scenario: Unknown id
- **WHEN** a client sends `GET /openai/v1/responses/<response id>` and no metadata exists for it
- **THEN** Core answers `404` with the `invalid_request_error` body naming that id

#### Scenario: Id without the dial prefix
- **WHEN** a client sends `GET /openai/v1/responses/resp_123`
- **THEN** Core answers `404` with the `invalid_request_error` body naming `resp_123`

#### Scenario: Id from before the upgrade
- **WHEN** a client sends `GET /openai/v1/responses/dial_test_0123456789abcdef0123456789abcdef`
- **THEN** Core answers `404` with the `invalid_request_error` body naming that id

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
string, and the origin's id from the response id in place of the response id, at `<responses base>/<origin id>`
(`/cancel` appended for cancel) unless an override path applies; it SHALL pick the upstream by "Upstream in the response id"
and send only `API-KEY` (a fresh per-request key), `X-DIAL-DEPLOYMENT-ID`, `X-UPSTREAM-KEY`,
`X-UPSTREAM-ENDPOINT` and `X-UPSTREAM-EXTRA-DATA`.

#### Scenario: Legacy endpoint
- **WHEN** the id decodes to origin id `upstream-id-123` on a deployment without `upstreams` and with
  `responsesEndpoint: http://adapter/responses`, and a client sends `POST /openai/v1/responses/<response id>/cancel`
- **THEN** the origin receives `POST http://adapter/responses/upstream-id-123/cancel`

#### Scenario: Interfaces base url
- **WHEN** the deployment declares `interfaces.openaiResponses` with base url `http://adapter` and the client sends
  `GET /openai/v1/responses/<response id>` for origin id `upstream-id-123`
- **THEN** the origin receives `GET http://adapter/openai/v1/responses/upstream-id-123`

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

## ADDED Requirements

### Requirement: Upstream in the response id
Core SHALL put `u` in a response id only when the deployment is a model with configured `upstreams`; for any other
deployment the id SHALL carry no `u`, since its only upstream is made from its endpoint, which must not reach the client.
An item operation SHALL pin the upstream to `u` only when the deployment has configured `upstreams` when the operation
runs, and SHALL pick an upstream as for a create otherwise.

#### Scenario: Application id carries no upstream
- **WHEN** application `app` with `endpoint: http://app/openai/deployments/app/chat/completions` serves a create
  request and the origin answers `{"id":"resp_abc"}`
- **THEN** the payload of the id the client receives decodes to `{"o":"resp_abc","d":"app"}`

#### Scenario: Upstream named by the id is ignored without configured upstreams
- **WHEN** a response id names upstream `up-old` and its deployment has no configured `upstreams`
- **THEN** an item operation picks an upstream as for a create and does not answer `400`

## REMOVED Requirements

### Requirement: Nested job records skipped by the scan
**Reason**: a response id holds no `/`, so a job record is always directly in `background_jobs` and the scan sees it,
for a custom application's job as for any other.
**Migration**: none. A record an earlier Core wrote in a sub-folder of `background_jobs` is still not scanned.

### Requirement: Nested mappings never expire
**Reason**: metadata is `response_metadata/<response id>/metadata.json` and the id holds no `/`, so no metadata sits at a
depth the housekeeping pass cannot reach; the pass lists the bucket recursively.
**Migration**: none. Blobs of the earlier `response_mappings` bucket are not read, and Core does not delete them; an
operator can remove that bucket.
