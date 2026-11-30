# Design

## Context
A stored response gets a random `dial_<deploymentName>_<uuid>` id and a blob that holds its origin routing and owner. The item controller loads that blob on the task executor, checks the initiator bucket, checks active-job deletion and resolves the callable deployment before dispatching to interceptors. The last pass uses the recorded upstream key and origin response id. Creation and streamed creation both save records; background polling and expiry also load them. The nullable `router` field is the client-visible router or alias answer name, not the serving deployment identity.

## Decisions

### D1. Retain origin routing and answer-name fields in metadata
Rename `ResponseMapping` to `ResponseMetadata` and `ResponseMappingService` to `ResponseMetadataService`, including getter names and save/load/delete methods. Preserve all JSON fields and the generator-based ID creation. The requester selected this metadata-only variant, so a record with exactly two fields cannot replace routing on this branch.

**Rejected: encode routing in the response id** - changes the public ID format and includes another part of PR #2064.
**Rejected: drop the nullable router field** - loses the router or alias model name on stored-response readback.

### D2. Use the new namespace with read-only legacy fallback
New records use `RESPONSE_METADATA`, group/bucket `response_metadata`, and the existing `<deploymentName>/<uuid>` path. Retain `RESPONSE_MAPPING` and its group for legacy reads, deletions, cache invalidation and housekeeping. `getMetadata` checks the new descriptor first and reads the legacy descriptor only on absence, never on parse failure or denied access. It deserializes the same five-field JSON shape. Saves remain `NEW_ONLY` and write only the new descriptor. Explicit deletion removes both descriptors so a legacy fallback cannot resurrect a deleted response. Housekeeping scans each namespace independently and deletes only the expired descriptor it found, without touching a fresh counterpart.

**Rejected: reuse the old namespace for new metadata** - obscures the distinction between new metadata and compatibility records.
**Rejected: use `<responseId>/metadata.json` from PR #2064** - adds a separate layout change and cleanup shape without the encoded IDs that motivated it.
**Rejected: remove old storage support immediately** - makes existing responses and background jobs unreadable after upgrade.
**Rejected: dual-write or migrate during reads** - adds writes, failure modes and rolling-upgrade machinery beyond this issue.

### D3. Preserve the current pre-interceptor access check
Rename `loadMapping` to `loadMetadata` without moving it later in the chain. Keep the initiator, active-job deletion and callable-deployment checks on the task executor before dispatch. Do not use the deployment text in the response id as authority instead of the stored metadata. An interceptor per-request key follows the same check on re-entry.

**Rejected: invoke interceptors before loading metadata** - exposes unknown or unauthorized stored-response operations to the interceptor chain.

## Differences from today

| What | Today | After | Requirement |
| --- | --- | --- | --- |
| New blob namespace | `response_mappings` | `response_metadata` | Response id mapping record |
| Existing blob lookup | One old lookup | New lookup then legacy lookup only on absence | Legacy response metadata compatibility |
| Successful explicit deletion | One descriptor | Both descriptors | Delete |
| Expiry scan | Old namespace | Both independently, same depth and TTL | Mapping expiry; Nested mappings never expire |
| Access ordering | Before interceptor dispatch | Unchanged, explicitly covered for all operations and re-entry | Only the initiator reads a response |
| Reference record fields and IDs | PR #2064 uses two fields and encoded routing | Keep current five-field shape and random IDs | Response id mapping record; existing Response id format |
| Reference metadata layout | PR #2064 uses `<responseId>/metadata.json` | Keep `<deploymentName>/<uuid>` | Response id mapping record |

## Effect per request

| Work | Today | After | Verification |
| --- | --- | --- | --- |
| Core/interceptor passes and forwarded-body copies/parses | Existing flow | Unchanged | Targeted controller and integration regression tests |
| Stored create | One resource put | One resource put in new namespace | Metadata service argument capture |
| New stored item lookup | One resource get | One resource get | Metadata service invocation counts |
| Legacy or unknown item lookup | One resource get | Two resource gets | Metadata service invocation counts |
| Successful origin delete | One resource delete | Two resource deletes | Metadata service invocation counts |
| Housekeeping listings | One namespace | Two namespaces | Captured folder descriptors and pagination |

These are logical ResourceService operations, not claims about actual Redis/blob network round trips; caching determines the latter. There are no added per-request-key or token-counter operations. Calls that access storage stay off the event loop.

## Risks / Trade-offs

- Mixed old/new Core replicas cannot read responses newly written to the new namespace; use a coordinated upgrade, not an unattended rolling deployment.
- Legacy records pay one extra lookup. No migration write or extra create write is introduced.
- The existing nested-record expiry limitation remains in both namespaces. Fixing it belongs to a separate change.
- Keeping the old enum preserves old group parsing and cache keys. It remains outside resource event publication, like the new metadata type.

## Migration Plan
Deploy all request-serving replicas together. Existing IDs and records remain valid through fallback and need no bulk rewrite. Old records expire under the existing policy where the current scan reaches them. A rollback to old Core can read old-namespace records but not new ones; before rollback, copy new metadata to the old namespace at the same relative paths with the same JSON, preserving timestamps where possible. No automatic rollout/rollback migration is added.

## Code map

The code map was inspected at branch baseline `4a2aecb0`. Fetching development found 33 newer commits through `26e831c3`, including budget refusals and background-save finalization in `ResponsesController`, reasoning-affinity spec additions, and unrelated resource types. They do not change the planned metadata authorization/storage flow. Reconcile the branch with development before applying, preserving those changes and the requester's local config edits.

- `ResponseMapping.java`: five-field JSON shape, renamed without changing fields.
- `ResponseMappingService.java:saveMapping/getMapping/deleteMapping/init/cleanDeploymentSubfolders/cleanItemsInDeploymentFolder`: persistence, fallback and per-namespace housekeeping.
- `ResponseIdUtil.java:createResponseId/getResponseMappingDescriptor`: preserve ID validation and path splitting; add new metadata descriptor and retain the legacy descriptor.
- `ResourceTypes.java:of`: register the new compressed type with the same five-minute cache TTL; retain old enum/group compatibility.
- `AiDial.java:start`: instantiate/init the renamed service and wire it to the proxy and background jobs.
- `Proxy.java`: rename the final service field and its generated getter.
- `ResponsesController.java:rewriteResponseId`: save metadata with origin routing, owner and optional answer name.
- `ReplaceResponseIdFn.java:saveIdMapping`: update streamed persistence without changing event rewriting or background save timing.
- `ResponseItemController.java:handle/loadMapping/dispatch/collectAndForward/rewriteId/collectAndForwardStreaming`: rename metadata uses, preserve pre-dispatch authorization, pinning, ID/model rewriting and successful deletion.
- `BackgroundJobService.java:loadJobData/tryComplete`: use the renamed service/DTO while retaining job descriptors, ciphertext associated data and exactly-once completion.
- `RouterModelFn.java:withRouterModel`: continue passing the stored nullable answer name; no rewriting-algorithm change.
- `RouterDecisionFlow.java:nextCandidateOrError`: preserve the guard against duplicate background creates; update mapping terminology only where it names the changed concept.
- `ResponseMappingServiceTest.java` (renamed), `ResponseIdUtilTest.java`, `ResponsesControllerTest.java`, `ResponseItemControllerTest.java`, `BackgroundJobServiceTest.java`, `EmbeddedOriginApiTest.java`: direct callers/fixtures and regression checks.
- `ResponsesApiTest.java`, `AliasApiTest.java:storedResponseIsReadBackThroughTheAlias`, `RouterDecisionApiTest.java:storedResponseReadBackNamesTheRouter/storedResponseThroughAnAliasReadBackNamesTheAlias`: HTTP-boundary coverage and answer-name preservation.
- `ResourceServiceInvalidateTest.java:testInvalidateBlobsKeyEqualsRedisKeyForEveryResourceType`: resource-group/cache compatibility.
- `docs/dynamic-settings/routers.md`: preserve existing answer-name promises; add operator-facing metadata storage/upgrade documentation in `docs/responses-api.md`. Generated `docs/open_api_core.yaml` stays CI-managed.
