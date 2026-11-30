# Proposal

## Why
Response metadata should be the record used to authorize stored-response operations before any interceptor runs. This isolates issue #2174 from the other Responses interceptor fixes in PR #2064.

## What Changes
- Replace the response-mapping DTO, service and callers with response metadata, retaining `upstreamResponseId`, `upstreamKey`, `deploymentName`, `initiatorBucket` and the optional `router` field.
- Write new records to `response_metadata/<deploymentName>/<uuid>`; read and delete existing `response_mappings` records without rewriting them.
- Preserve the initiator check before interceptor dispatch and test it for GET, cancel and delete.
- Keep the existing response-id format, expiry period, router/alias model rewriting and background-job behavior.
- Out of scope: response-id encoding, request-body reading/forwarding, polling-key changes, interceptor-created response persistence, interface filtering and fixes to nested-record housekeeping.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `responses-api`: metadata storage, compatibility reads/deletes and explicit access-check ordering.

## Impact
- Covers [issue #2174](https://github.com/epam/ai-dial-core/issues/2174), with metadata-only scope confirmed by the requester. [PR #2064](https://github.com/epam/ai-dial-core/pull/2064) is the reference; its other changes are excluded.
- Changes server metadata wiring, response creation/item operations, background-job and router callers, plus storage resource-type registration. No new dependency, setting or HTTP field.
- Old records require one additional lookup when the new namespace has no record. Old Core replicas cannot read new-namespace records; deploy as a coordinated upgrade.
