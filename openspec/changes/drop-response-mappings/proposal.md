# Proposal

## Why
A stored response needs a blob record that maps its DIAL id to the origin's id, the upstream and the owner, so every
retrieve, cancel and delete first reads that record, and the id format hides routing the client could carry. Issue
#2174 replaces the mapping with response metadata that holds only the deployment name and the initiator bucket, and
Core checks that metadata before it calls any interceptor.

## What Changes
- **BREAKING:** the response id becomes `dialenc_<base64url>`, an opaque id that carries the upstream id, the origin's
  response id and the deployment name. Ids of the old form `dial_<deployment>_<uuid>` stop working.
- Metadata `response_metadata/<id>/metadata.json` replaces `response_mappings/<deployment>/<uuid>`. It holds
  `deploymentName` and `initiatorBucket`, and keeps the optional `router` answer name that `development` added.
- Item operations read the upstream and the origin id from the id, and the owner from the metadata, before any
  interceptor runs. A background job record stores the initiator bucket, since no mapping supplies it.
- The `response_mappings` bucket, its resource type and its housekeeping are removed. Records already written there are
  not read and are not deleted by Core.
- Out of scope: request-body reuse in interceptors, the separate polling key, interceptor-created responses, and
  skipping interceptors that do not serve the interface (the other changes of PR #2064).

## Capabilities
### Modified Capabilities
- `responses-api`: id format, metadata record, item operations, background job record, expiry.

## Impact
- Covers [issue #2174](https://github.com/epam/ai-dial-core/issues/2174), following the metadata and id design of
  [PR #2064](https://github.com/epam/ai-dial-core/pull/2064); the PR's other points are left out.
- Server (controllers, background jobs, id and metadata utilities) and storage (`ResourceTypes`); no new setting.
- Responses created before the upgrade cannot be retrieved, cancelled or deleted afterwards, and their open background
  jobs are given up on the first poll.
