# Design

## Context
Today a stored response gets a random `dial_<deployment>_<uuid>` id and a blob that maps it to the origin's id, the
upstream, the deployment and the owner. Every retrieve, cancel and delete reads that blob, a background job reads it to
find the deployment and the owner, and a daily housekeeping pass lists it to expire old records. An alias pass
that serves a response gives the client the id of its target pass, so one record per pass exists for one response.
The id format hides everything the item operation needs; the record is the only place that holds it.

## Decisions

### D1. The id carries the routing, the record carries the owner
The id is `dialenc_` plus the unpadded base64url of `{"u","o","d"}`: the upstream id, the origin's response id and the
deployment name. `u` is written only for a model with configured `upstreams`: any other deployment has one upstream made
from its endpoint, so `u` would pin nothing and would hand the origin's address to the client, and a changed endpoint
would turn every stored id into `400 Unknown upstream id`. The encrypted-content wrapping already uses the same rule. An
id without `u` carries a random `n` in its place (D3). The metadata holds `deploymentName`, `initiatorBucket` and the nullable `router`. An item operation
decodes the id for the upstream and the origin id, and reads the metadata for the owner, the deployment and the answer
name; the deployment name in the id is carried as in PR #2064, and the metadata stays the authority for it. The id is
decoded only where the request reaches the deployment: before that, an interceptor's own id (D6) is as valid a key as
one of Core. Core builds a storage path only from an id made of `A-Z`, `a-z`, `0-9`, `.`, `_`, `~`, `=` and `-`, other
than `.` and `..`: `fromDecoded` does not check path elements, and an id such as `..` must not become part of a blob key.
The id is not signed: a client can change its payload, but the metadata is keyed by the whole id, so a changed id has no
metadata and answers `404`.

**Rejected: keep the mapping record and add metadata beside it** - two records for one response, and the mapping is what
the issue removes.
**Rejected: put the owner in the id** - a client could read it, and the access check would rest on a value the client can
change when it re-encodes the id.
**Rejected: encrypt the id** - the origin id and the upstream id are not secrets from the caller who created the response,
and encryption would add a key and a per-request cost the issue does not ask for.

### D2. Metadata is keyed by the whole id, in a folder per id
The blob is `response_metadata/<response id>/metadata.json`. The id has no `/`, so the key is one folder level deep for
any deployment, the custom-application name no longer splits the path, and the housekeeping pass can list the bucket
recursively. The key does not depend on the deployment name, which the id already carries.

**Rejected: `response_metadata/<deployment>/<uuid>`** - the uuid is gone, and a deployment name with `/` made the record
unreachable by the pass that expires it.
**Rejected: the bare id as a file name** - the nested folder keeps room for a second file per response and matches the
reference.

### D3. An id without an upstream has a random part, so it never has a record yet
Core builds the id from the origin's response id, and the write is "create only", as the mapping write is: Core never
replaces a record. An id with `u` comes from a model with configured upstreams, whose origin gives each response its own
id; when it repeats one, the second create fails instead of replacing the first owner's record. An id without `u` comes
from an application, a toolset or an endpoint-only model, whose origin the deployment's owner may run; such an id
carries `n`, 32 random hex digits, so each hop gets an id of its own and a metadata write that cannot meet an existing
record.

**Rejected: a random part only when the write meets a record** - the id stays short and repeatable in the common case,
but a collision costs a second write, and the hop would retry on a path that tests rarely reach.
**Rejected: a random value in `u`** - the item operation already ignores `u` without configured upstreams, but `u` would
mean two things.
**Rejected: overwrite an existing record** - the owner of a custom application chooses the origin's response ids, so an
overwrite would let that owner answer a create with the id of another user's response on the same application and take
over its owner record.

### D4. A background job keeps the owner itself
A job record holds `initiatorBucket`, written when the job is saved. The job no longer reads the metadata to learn the
deployment (its record already holds `deploymentName`) or the owner. A job of a response with `store: false` has no
metadata, so its poll answers `404`, which is in `pollGiveUpStatusCodes`, and Core gives the job up and finishes it
without usage, where today the job stays unfinished.

**Rejected: read the metadata in the job** - the job would depend on a record that `store: false` never writes.

### D5. Nothing from before the upgrade is read
Core does not read `response_mappings`, so a response created before the upgrade cannot be retrieved, cancelled or
deleted, and a job left from before polls `404` and is given up on its first poll. The type and the bucket are removed,
`ResourceTypes.of` rejects the old group, and its callers already treat an unknown group as "not a Core resource".

**Rejected: read the old record when the new one is absent** - it keeps the mapping code, the housekeeping for it and a
second id format, which is what the issue removes. A client can recreate a response; an upgrade window for ids is a
choice for the operator, who can drain jobs first.

### D6. The id an interceptor hands out gets a record of its own
An interceptor speaks the DIAL Responses API and may answer a create with an id of its own, which the client then holds.
The interceptor hop writes the record of that id with the initial deployment, before the answer ends (the relay is
chunked, so a dropped connection leaves the answer incomplete) and, for a stream, before the first event that names the
response. An interceptor that relays the id of the hop behind it hands out an id whose record that hop has written: the
hop keeps it when it names the same owner and deployment, and fails the create otherwise, without replacing it. An item
operation checks the record of the client's id before the first interceptor, as in PR #2064; the id is decoded only at
the deployment, where an interceptor's own id answers `404`. A successful delete through an interceptor deletes the
record of the id sent to it, since the hop behind deletes the record of the id it got.

**Rejected: wrap the interceptor's id in a new id of Core** - the interceptor would get an id it never handed out, and an
item operation would have to unwrap one layer per interceptor.
**Rejected: give a relayed id a new id when its record exists** - the background job keeps the relayed id, so a delete
by the new id would not see the running job, and a client `GET` by it would not finish the job.

## Differences from today

| What | Today | After | Requirement |
| --- | --- | --- | --- |
| Id | `dial_<deployment>_<uuid>` | `dialenc_<base64url payload>` | Response id format |
| Stored record | `response_mappings/<deployment>/<uuid>`, 5 fields | `response_metadata/<id>/metadata.json`, 2 fields and `router` | Response metadata record |
| Item operation reads | the mapping | the id, then the metadata for the owner | Item routes; Item request to the origin |
| Unknown or foreign-format id | `500` for a malformed id | `404` | Item routes |
| Interceptor's own id | no record, `404` | its own record, checked before the interceptor | Metadata of an interceptor's id |
| Job of an unstored response | stays, never finished | polled once, `404`, given up | Unstored responses |
| Custom application job record | in a sub-folder, never scanned | directly in `background_jobs`, scanned | Nested job records (removed) |
| Metadata of a custom application | never expired | expired like the rest | Metadata expiry |
| Old responses | readable | `404` | Item routes |

## Effect per request

| Work | Today | After |
| --- | --- | --- |
| Create (stored) | 1 blob write | 1 blob write, no generator call |
| Retrieve, cancel, delete | 1 blob read, then the origin | 1 blob read, then the origin; the id is decoded in memory |
| Delete, on origin `200` | 1 blob delete | 1 blob delete |
| Job finish | 1 blob read of the mapping | none: the record holds the owner |
| Housekeeping | one listing per deployment folder | one recursive listing of the bucket |

Blob round trips are measured with `ResourceService` mock verification, as in the metadata service test.

## Risks / Trade-offs
- Every response created before the upgrade is lost to the client, and its open job is given up. Mitigation: the proposal
  names this, and an operator waits for background jobs to end before the upgrade.
- A client that stored an old id and sends it back gets `404` where it got the response. Mitigation: none beyond the
  proposal; the client creates the response again.
- The id is longer than before and grows when an alias pass wraps its target's id. Mitigation: the upstream id and the
  deployment name are short, and the path limit is checked when the metadata blob is written.
- An id can be changed by its holder. Mitigation: D1; the owner check keys on the whole id.
- On the filesystem blob provider a path element is limited to 255 bytes, and an id grows as an alias or a router wraps
  the id of its target pass, so a deeply nested id can fail to store there. S3, GCS and Azure Blob allow 1024 bytes for
  the whole key. Mitigation: none in this change; the same limit holds for the reference design.
- A stored create fails when the origin reuses a response id (D3). Mitigation: tests that stub one origin id for several
  stored creates give each create its own id or set `store: false`; the failure is loud, not a silent owner mix-up.

## Migration Plan
None is run. Before the upgrade an operator lets background jobs finish. After it, `response_mappings` blobs stay in
storage and are not read; the bucket can be deleted by the operator. A rollback to the earlier Core leaves the new
`response_metadata` blobs unread by it, and responses created by the new Core cannot be read by the earlier one.

## Code map
- `ResponseIdUtil.java`: the metadata descriptor `response_metadata/<id>/metadata.json` and the background job descriptor.
- `ResponseIdUtil.java:wrapResponseId`, `unwrapResponseId` and the `dialenc_` prefix: the id codec, with `n` for an id
  without `u`; `isStorableId`: the ids that may name a record. The reasoning-item wrapping in
  `EncryptedContentAffinityUtil.java` already uses the same prefix and base64url payload shape.
- `ResponseMetadata.java`, `ResponseMetadataService.java:saveMetadata`, `claimMetadata`, `getMetadata`, `deleteMetadata`,
  `cleanExpiredMetadata`: the two-field record, `NEW_ONLY` write, the interceptor hop's write that keeps a matching
  record, and the recursive expiry scan.
- `ResponsesInterceptorController.java:afterResponse`, `ClaimResponseIdFn`, and the `afterResponse` hook of
  `BaseInterceptorController.java`: the record of an interceptor's id, and its delete.
- `ResponsesController.java:rewriteResponseId`, `ReplaceResponseIdFn.java`: build the id and write the metadata where the
  mapping was written.
- `ResponseItemController.java:loadMetadata`, `forwardToUpstream`, `rewriteId`: read the owner (`getMetadata` reads
  nothing for an id that cannot name a record), decode the id and pin the upstream, restore the id.
- `BackgroundJobService.java:saveJobRecord`, `loadJobData`, `processResult`, `tryComplete`: take the owner from the job
  record.
- `BackgroundJobRecord.java`: the new `initiatorBucket` component.
- `ResourceTypes.java`: remove `RESPONSE_MAPPING`, add `RESPONSE_METADATA`.
- `UpstreamRouteProvider.java:get`: unchanged; it already accepts the upstream id and builds the synthetic upstream whose id
  is the endpoint.
