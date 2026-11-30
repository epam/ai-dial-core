## What shipped

Replaced the mapping DTO/service and callers with metadata, using the new namespace with legacy read/delete compatibility and independent expiry scans. Preserved access checks before interceptors, IDs, routing/answer-name fields and background-job records. Added unit/HTTP regressions and `docs/responses-api.md`, linked from router docs.

## Verification

- `:server:test --tests ...`: passed for `service.ResponseMetadataServiceTest`, `util.ResponseIdUtilTest`, `controller.ResponsesControllerTest`, `controller.ResponseItemControllerTest`, `service.BackgroundJobServiceTest`, `EmbeddedOriginApiTest` and `ResponsesApiTest` under `com.epam.aidial.core.server`.
- Targeted `RouterDecisionApiTest.storedResponseReadBackNamesTheRouter`, `storedResponseThroughAnAliasReadBackNamesTheAlias` and `AliasApiTest.storedResponseIsReadBackThroughTheAlias`: passed.
- `:storage:test --tests com.epam.aidial.core.storage.service.ResourceServiceInvalidateTest`: passed.
- Mockito confirmed one create put, one new-record get, two legacy/missing gets, two explicit deletes and descriptor-specific housekeeping listings. Streaming creation saves metadata once and preserves the same ID in both events.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict` and `git diff --check`: passed.
- Full suite and checkstyle: intentionally not run, per requester. HTTP evidence uses embedded Redis and local mock origins, not live providers.

## Drift from design.md

None. Reconciled development before implementation with local config edits preserved.

## Not done

None. Coordinated upgrade and manual rollback-copy requirements are documented; automatic migration and nested-record expiry fixes remain outside the proposal's scope.
