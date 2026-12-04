## What shipped

- A stored response id is `dialenc_<base64url{"u","o","d"}>` (`ResponseIdUtil.wrapResponseId` / `unwrapResponseId`). An item
  operation decodes it for the upstream and the origin id, so it needs no mapping record.
- `response_metadata/<id>/metadata.json` holds `deploymentName`, `initiatorBucket` and the optional `router`. It is written
  create-only, read once per item operation, deleted on a successful origin delete and expired by one recursive scan.
- `ResponseItemController` decodes the id first (an undecodable id answers `404`, with no storage read and no interceptor
  or origin call), then checks the owner before any interceptor.
- `BackgroundJobRecord` carries `initiatorBucket`; `BackgroundJobService` no longer reads response metadata.
- `response_mappings` is gone: `ResourceTypes.RESPONSE_MAPPING`, the descriptor, the legacy read and delete, the second
  housekeeping scan and the `Supplier` generator of `ResponseMetadataService`.
- Follow-up after review: `u` is written only for a model with configured `upstreams` (the rule the encrypted-content
  wrapping already used), and an item operation pins to `u` only while the deployment has configured upstreams. Before,
  an application or plugin deployment put its endpoint or plugin url in the id, readable by any client, and a changed
  endpoint turned its stored ids into `400`.
- `docs/responses-api.md` is rewritten; `docs/dynamic-settings/models.md` names the new id.

## Verification

- Passed, run one class set at a time: `ResponseIdUtilTest`, `ResponseMetadataServiceTest`, `BackgroundJobServiceTest`,
  `BackgroundJobSchedulerTest`, `ResponseItemControllerTest`, `ResponsesControllerTest` (including a failed metadata write failing the create with `502` and sending no body), `ResponsesApiTest`,
  `EmbeddedOriginApiTest`, `RouterDecisionApiTest`, `AliasApiTest`, and `ResourceServiceInvalidateTest` in `storage`.
- Not run: the full suite and checkstyle, at the requester's preference; CI runs them.
- `validate drop-response-mappings --strict` before the archive, `validate --specs --strict` after: passed.

## Drift from design.md

None in behaviour. The metadata service rejects an id that is not a response id of Core itself (`getMetadata` answers
null), in addition to the item controller's check.

## Not done

- No controller unit test shows that `store: false` writes no record; `ResponsesApiTest` covers it through HTTP.
- The `response_mappings` blobs of an earlier Core stay in storage; an operator deletes the bucket.
