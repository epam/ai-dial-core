# responses-api delta

## MODIFIED Requirements

### Requirement: Response id mapping record
When the create body has `store` absent or true, Core SHALL, for each dial id it hands out, write response metadata in
bucket `response_metadata` at `<deploymentName>/<uuid>` holding `upstreamResponseId`, `upstreamKey`,
`deploymentName` and `initiatorBucket`: the origin's id, upstream id, deployment and `Users/<sub>/` or `Keys/<project>/`.
Core SHALL retain the optional `router` field when present. References to a response mapping in this capability mean
this metadata, including legacy records.

#### Scenario: Mapping written for a stored response
- **WHEN** user `test-user` creates a response on deployment `test`, upstream `id: endpoint`, and the origin answers
  `{"id":"upstream-resp-id"}`
- **THEN** Core writes `response_metadata/test/<uuid>` with `upstreamResponseId: upstream-resp-id`,
  `upstreamKey: endpoint`, `deploymentName: test`, `initiatorBucket: Users/test-user/`, and the client gets
  `dial_test_<uuid>`

### Requirement: Streaming request answered without SSE
When `stream` is true and the origin answers without `Content-Type: text/event-stream`, Core SHALL relay the body
unchanged: the origin's id reaches the client and Core writes no mapping or background job record.

#### Scenario: Origin ignores stream
- **WHEN** a client sends `{"model":"m","stream":true}` and the origin answers `200` `application/json`
  `{"id":"resp_up"}`
- **THEN** the client receives `{"id":"resp_up"}` and no `response_metadata/m/...` blob is written

### Requirement: Item routes
Core SHALL serve `GET /openai/v1/responses/{id}`, `POST /openai/v1/responses/{id}/cancel` and
`DELETE /openai/v1/responses/{id}`, where `{id}` is a dial id. An id with neither new nor legacy metadata SHALL get `404`
with body `{"error":{"message":"Response with id '<id>' not found.","display_message":"Response with id '<id>' not found.",
"type":"invalid_request_error"}}`; an id not of the form `dial_<deploymentName>_<uuid>` (no `dial_` prefix, or no `_`
after it) SHALL get `500`.

#### Scenario: Unknown id
- **WHEN** a client sends `GET /openai/v1/responses/dial_test-deployment_unknown` and no metadata exists for it
- **THEN** Core answers `404` with the `invalid_request_error` body naming `dial_test-deployment_unknown`

#### Scenario: Id without the dial prefix
- **WHEN** a client sends `GET /openai/v1/responses/resp_123`
- **THEN** Core answers `500` with body `Failed to process response operation`

### Requirement: Only the initiator reads a response
Core SHALL answer `403` with body `Access denied` to an item operation when the caller's initiator bucket
(`Users/<sub>/` or `Keys/<project>/`) differs from the metadata's `initiatorBucket`. Core SHALL check this before
invoking any interceptor or origin, for GET, cancel and delete, including calls made with an interceptor's per-request
key. Missing metadata SHALL also prevent any interceptor or origin call.

#### Scenario: Another user
- **WHEN** the metadata of `dial_test-deployment_x` has `initiatorBucket: Users/other-user/` and user `test-user` sends
  `GET /openai/v1/responses/dial_test-deployment_x`
- **THEN** Core answers `403` with body `Access denied` and sends nothing to an interceptor or origin

#### Scenario: Cancel or delete by another user
- **WHEN** a deployment has a Responses interceptor and another user cancels or deletes its stored response
- **THEN** Core answers `403` before calling the interceptor or origin and keeps the metadata

#### Scenario: Missing response with an interceptor key
- **WHEN** an interceptor calls an item route using its per-request key and the id has no new or legacy metadata
- **THEN** Core answers `404` and sends nothing to the next interceptor or origin

### Requirement: Delete
Core SHALL answer `409` with body `Cannot delete response while background job is in progress` to `DELETE` while a
job record exists for the id, and SHALL delete the metadata from both namespaces only when the origin answers `200`.

#### Scenario: Job still running
- **WHEN** `background_jobs/dial_test-deployment_del` exists and a client sends
  `DELETE /openai/v1/responses/dial_test-deployment_del`
- **THEN** Core answers `409`, sends nothing to the origin and keeps the metadata

#### Scenario: Delete succeeds
- **WHEN** no job record exists and the origin answers the `DELETE` with `200`
- **THEN** Core deletes `response_metadata/test-deployment/del` and any legacy
  `response_mappings/test-deployment/del`, and a later `GET` of the id answers `404`

#### Scenario: Origin refuses
- **WHEN** the origin answers the `DELETE` with `400`
- **THEN** the client receives the `400` body unchanged and the metadata is kept

### Requirement: Mapping expiry
Core SHALL delete response metadata 30 days after its blob's creation time (its last-modified time where the store
gives no creation time), checked by a housekeeping pass every 24 hours that starts at a random offset of up to 4 hours;
the period is not configurable. The pass SHALL scan new and legacy namespaces independently. After deletion of all
records for an id, item operations SHALL answer `404`.

#### Scenario: Mapping older than 30 days
- **WHEN** the housekeeping pass finds `response_metadata/m/abc` created 31 days ago
- **THEN** Core deletes it and, when no legacy record exists, `GET /openai/v1/responses/dial_m_abc` answers `404`

#### Scenario: Legacy record older than 30 days
- **WHEN** the housekeeping pass finds `response_mappings/m/abc` created 31 days ago
- **THEN** Core deletes it using that namespace and does not delete a newer record in `response_metadata/m/abc`

### Requirement: Nested mappings never expire
The housekeeping pass SHALL delete only items directly inside a top-level folder in `response_metadata` and
`response_mappings`, so the metadata of a deployment whose name contains `/` (a custom application,
`applications/<bucket>/<path>`) is never deleted.

#### Scenario: Custom application mapping
- **WHEN** the housekeeping pass finds `response_metadata/applications/<bucket>/app/abc` created 31 days ago
- **THEN** Core does not delete it

## ADDED Requirements

### Requirement: Legacy response metadata compatibility
Core SHALL read `response_metadata/<deploymentName>/<uuid>` first and fall back to the existing
`response_mappings/<deploymentName>/<uuid>` only when the new record is absent. Reading a legacy record SHALL NOT
rewrite it. Both formats SHALL preserve routing, initiator checks, optional router model rewriting and background-job
completion. New creates SHALL write only to the new namespace.

#### Scenario: Legacy stored response remains readable
- **WHEN** only a legacy record exists for `dial_m_abc` and its initiator retrieves it
- **THEN** Core forwards to its recorded upstream and response id, returns `dial_m_abc`, and writes no migration blob

#### Scenario: New metadata takes precedence
- **WHEN** records exist in both namespaces for one id and their initiator buckets differ
- **THEN** Core checks access using the new record and does not fall back to the legacy record on a denied request

#### Scenario: Legacy background job completes
- **WHEN** a background job has only legacy response metadata and its initiator retrieves a terminal origin response
- **THEN** Core finishes and accounts for the job with the existing once-only completion behavior
