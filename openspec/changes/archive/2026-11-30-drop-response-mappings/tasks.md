# Tasks

Run only the named test classes, never the full suite. Checkstyle is not run locally at the requester's preference;
the PR says so.

## 1. Response id and metadata

- [x] 1.1 Add `wrapResponseId` and `unwrapResponseId` to `ResponseIdUtil` (`dialenc_` plus base64url of `{"u","o","d"}`), reject anything that is not such an id, and replace the `response_mappings` descriptor with `response_metadata/<id>/metadata.json`. Verify in `ResponseIdUtilTest`: round trip, deployment names with `_` and `/`, ids `..`, `a/b`, `dial_x_y`, `resp_1`, a payload missing a key, bad base64 and a null id all decode to nothing and never build a descriptor.
- [x] 1.2 Reduce `ResponseMetadata` to `deploymentName`, `initiatorBucket` and the nullable `router`; rewrite `ResponseMetadataService` to `saveMetadata(id, metadata)` (create only), `getMetadata(id)`, `deleteMetadata(id)` and one recursive expiry scan, with no generator and no legacy read. Verify in `ResponseMetadataServiceTest`: saved JSON has only the three fields, a second save of one id fails, one lookup per read, one delete, and the scan expires by creation time then last-modified time, pages, and survives a failing delete.
- [x] 1.3 Replace `RESPONSE_MAPPING` with `RESPONSE_METADATA` in `ResourceTypes` and sweep every use of the old constant and group. Verify `ResourceServiceInvalidateTest` and that `ResourceTypes.of("response_mappings")` throws.

## 2. Create, item operations and jobs

- [x] 2.1 Build the id and write the metadata in `ResponsesController.rewriteResponseId` and `ReplaceResponseIdFn`, from the upstream id, the origin id and the deployment name, where the mapping was saved. Verify in `ResponsesControllerTest`: JSON and streamed creates return the same id in every event, metadata holds only the owner, deployment and router, `store: false` writes none, a failed metadata write fails the create.
- [x] 2.2 Rewrite `ResponseItemController` to decode the id, read the owner from the metadata and check it before any interceptor or origin, pin the upstream from the id, send the origin id, and restore the id in answers and streams. Verify in `ResponseItemControllerTest`: GET, cancel and delete for another user, a missing record, an undecodable id (`404`, no interceptor or origin call), a removed upstream (`400`), a deployment that no longer serves Responses (`503`), delete keeps the record on origin `400` and removes it on `200`, and the router name is restored.
- [x] 2.3 Add `initiatorBucket` to `BackgroundJobRecord`, take the owner from it in `BackgroundJobService`, and stop reading metadata in `loadJobData`, `jobPoller`, `expireJob` and `tryComplete`. Verify in `BackgroundJobServiceTest` and `BackgroundJobSchedulerTest`: a terminal poll and a client GET charge the owner from the record once, and a job with no metadata is still finished.

## 3. HTTP behaviour and docs

- [x] 3.1 Update `ResponsesApiTest`, `EmbeddedOriginApiTest`, `AliasApiTest` and `RouterDecisionApiTest` for the new id and record: stored metadata, custom-application id without `%2F`, id from before the upgrade, `store: false` with `background`, access before interceptors (GET, cancel, delete, interceptor key), plugin and translator origins, alias and router readback. Verify these classes pass.
- [x] 3.2 Rewrite `docs/responses-api.md` for the id, the two-field record, the upgrade effect and the bucket an operator can delete; update the router and alias docs where they name the mapping. Verify the text against design D1 to D5.
- [x] 3.3 Run `openspec validate --all --strict`, write `review.md`, archive the change, validate the specs, then push to the branch of PR #2417, update its description and mark it ready.
