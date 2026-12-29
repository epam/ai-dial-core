# Tasks

Tests are added before or with the behavior they cover. Scenario-to-test mappings are in the spec deltas.
Run commands from the repository root with JDK 25 and the GitHub Packages credentials required by CLAUDE.md.
Never run `./gradlew test` or an unfiltered `:server:test` locally; the full suite belongs to CI.
The existing untracked design and local configuration files are not part of this change.

## 1. File targets, metadata reference and engine transactions

- [x] 1.1 Add the scoped file-target resolver using existing descriptor validation; cover first delimiter, nested files folders, canonical equality, encoded paths, folder shape and reserved segments in ResourceDescriptorFactoryTest (and a resolver unit test if a separate behavioral class is introduced).
- [x] 1.2 Add the optional NON_NULL owning-resource reference to FileMetadata and test that ordinary-file JSON omits it while complex file projection retains timestamps, author, content type, file ETag and logical descriptor fields.
- [x] 1.3 Add file-conditional read/mutation result APIs without changing aggregate v2 entry points; verify ComplexResourceServiceTest covers all EtagHeader cases, legacy-marker file-map fallback and response snapshots captured under lock.
- [x] 1.4 Preserve explicit multipart MIME through the new PUT path; verify persisted metadata and streamed content type in ComplexResourceServiceTest, including a type unrelated to the filename extension.
- [x] 1.5 Separate precommit rollback from postcommit cleanup in the reused copy-on-write path; inject failures before and after marker commit in ComplexResourceServiceTest and verify committed versions remain readable.
- [x] 1.6 Document file-vs-resource ETags and existing-resource-only writes in the initial docs/universal-file-api.md; verify its examples match the delta and leave existing route descriptions intact.
- [x] 1.7 Normalize Windows filesystem folder-listing suffixes in BlobStorage.list without changing file names or other providers; verify BlobStorageUploadTest.testFolderListingUsesUrlSeparators and ComplexResourceServiceTest GC tests. Restore fixture cleanup with bounded GC retries and preserve the path-escaping fix; do not suppress assertion failures.
- [x] 1.8 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.util.ResourceDescriptorFactoryTest" --tests "com.epam.aidial.core.server.service.resource.ComplexResourceServiceTest"`; run any new resolver/metadata serialization unit class with its exact `--tests` name and affected BlobStorageUploadTest.

## 2. Additive v1 content and metadata routes

- [x] 2.1 Add v1 templates/registrations and the new content/metadata controllers; verify RouteTemplateTest and UniversalFileApiTest.testStoredUrlAndFirstDelimiter/testNonFileTargets/testMetadataOnlyInsideResources cover both groups, nested resource roots and folder-shaped targets.
- [x] 2.2 Reuse root authorization on worker threads before hidden checks or marker lookup; verify UniversalFileApiTest.testAccessBeforeExistence/testHiddenPaths/testSharedAndPublishedRootAccess/testPerRequestRootAccess, including encoded and nested hidden paths.
- [x] 2.3 Implement bounded multipart receiving, 200 JSON metadata and explicit MIME, including zero/multiple parts and absent/deleting roots; verify testMultipartMetadataAndContentType/testInvalidMultipart/testExistingResourceRequired and a chunked oversize-upload case in UniversalFileApiTest.
- [x] 2.4 Implement streaming GET, file conditions, exposed X-Resource-ETag and plain transport parity; verify testDownloadTransport/testMissingDownload/testFileConditionalRequests and normal/compressed/ignored-Range behavior in UniversalFileApiTest.
- [x] 2.5 Implement per-file conditional DELETE with empty 200/X-Resource-ETag, manifest validation and empty projects; verify testDeleteFileAndLastProjectFile/testManifestValidation/testFileLimits/testLogicalEvents in UniversalFileApiTest.
- [x] 2.6 Implement item metadata and logical folder projection using existing pagination; verify testFileMetadata/testMissingMetadata/testFolderMetadataUrls/testMetadataPaginationAndRecursion/testMetadataLimits/testMetadataContentNegotiation/testRootPermissionsInMetadata in UniversalFileApiTest.
- [x] 2.7 Verify concurrency and compatibility with UniversalFileApiTest.testDifferentFileWriters/testStaleSameFileWriter/testPlainFileMetadataHasNoResource/testLegacyRouteCompatibility; explicitly assert unchanged v2 GET ETag/ignored conditions and aggregate v2 PUT/DELETE.
- [x] 2.8 Add branch-covering controller unit tests for each new controller, including error propagation and receive-time bounds; verify UniversalFileControllerTest and UniversalFileMetadataControllerTest, or the exact names of the implemented equivalent classes.
- [x] 2.9 Add controller OpenAPI annotations for all new operations, headers, request/response shapes, queries and statuses; complete the corresponding docs/universal-file-api.md sections and verify examples against HTTP tests. Regenerate with `./gradlew replaceSpec -Plint`, never hand-edit docs/open_api_core.yaml.
- [x] 2.10 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.data.RouteTemplateTest" --tests "com.epam.aidial.core.server.UniversalFileApiTest" --tests "com.epam.aidial.core.server.FileApiTest" --tests "com.epam.aidial.core.server.SkillResourceApiTest" --tests "com.epam.aidial.core.server.ProjectResourceApiTest"`; run each new controller unit class with its exact `--tests` name.

## 3. Atomic rename and cross-resource file operations

- [x] 3.1 Add a same-resource engine copy/rename primitive; verify one version/commit, copied ETag/MIME, overwrite checks, final-set limits, source DELETE preflight and destination manifest refresh in ComplexResourceServiceTest and ResourceOperationApiTest.testSameResourceFileMoveIsAtomic/testComplexFileCopyMoveLimits/testComplexFileMutationValidation.
- [x] 3.2 Add narrowly scoped already-locked storage/engine helpers and ordered/deduplicated bucket-before-record locking; verify LockServiceTest, LockServiceFailureTest and ResourceServiceTest cover ordering, non-reentry, acquisition-failure cleanup and copied metadata.
- [x] 3.3 Add the file-operation coordinator and controller branch only when a complex file target is involved; verify every branch in FileOperationServiceTest (or equivalent new service test) and the group/direction matrix in ResourceOperationApiTest.testComplexFileCopyMoveMatrix.
- [x] 3.4 Enforce root permissions, existing destinations, missing-source 400, invalid-target 400 and overwrite-conflict 409 only on the extended branch; verify testComplexFileMovePermissions/testComplexFileOperationAccessBeforeExistence/testComplexFileDestinationMustExist/testComplexFileMissingSource/testComplexFileInvalidTargets/testComplexFileOverwrite/testComplexFileHiddenPaths in ResourceOperationApiTest.
- [x] 3.5 Implement destination-first cross-resource move, retaining destination after failed source delete; verify fault-injected HTTP testComplexFileMoveDestinationFailure/testComplexFileMoveSourceDeleteFailure and overwrite=true retry, plus postcommit cleanup safety in service tests.
- [x] 3.6 Protect concurrent ordinary-file source replacements and reverse-direction operations; verify ResourceOperationApiTest.testComplexFileMoveConcurrentReplacement/testReverseFileOperations and matching lock/service concurrency tests finish without loss or deadlock.
- [x] 3.7 Preserve complex root shares/publications and revoke a plain source's grants only after successful deletion; verify testComplexFileRootSharesStayPut/testPlainFileMoveIntoComplexShareCleanup/testComplexFileOperationEvents and source-delete-failure share retention in ResourceOperationApiTest.
- [x] 3.8 Retain org-unit move ownership checks on complex roots; verify OrgUnitSkillApiTest.testComplexFileMoveAcrossUnitOwners for into/out-of/between-unit cases and allowed copies. Retain whole-resource unit-root protection.
- [x] 3.9 Extend copy/move OpenAPI annotations and docs/universal-file-api.md with cross-group examples, scoped statuses/permissions, one-version rename, non-atomic retry and share rules; update README complex-resource limit wording and docs/org-units.md to cover file moves. Verify examples/statuses against HTTP tests and run `./gradlew replaceSpec -Plint`.
- [x] 3.10 Run `./gradlew checkstyleMain checkstyleTest` and `./gradlew :server:test --tests "com.epam.aidial.core.server.ResourceOperationApiTest" --tests "com.epam.aidial.core.server.service.resource.ComplexResourceServiceTest" --tests "com.epam.aidial.core.server.OrgUnitSkillApiTest"` and `./gradlew :storage:test --tests "com.epam.aidial.core.storage.service.LockServiceTest" --tests "com.epam.aidial.core.storage.service.LockServiceFailureTest" --tests "com.epam.aidial.core.storage.service.ResourceServiceTest"`; run the new coordinator unit class with its exact `--tests` name.

## 4. Integration verification and measurement

- [x] 4.1 Compare warm/cold v1 and v2 complex file GET/PUT latency on identical skills/projects, file counts and sizes; record JVM/storage/cache setup, repetitions and measured distributions in review.md, without hard timing assertions in unit tests. Verify observed operation counts and no ancestor walk, extra marker read or duplicate upload buffer against service/controller spies.
- [x] 4.2 Verify every delta scenario has its named passing HTTP test, with service fault injection behind real HTTP requests for failure/concurrency cases; retain existing whole-resource/plain status, permission, sharing and publication tests. Inspect event and metadata URLs for storage-prefix leaks.
- [x] 4.3 Review the final docs and generated OpenAPI for unchanged legacy descriptions and new endpoint/header coverage. Confirm CLAUDE.md and docs/dynamic-settings need no edits because no architecture module, setting or dynamic config contract changed.
- [x] 4.4 Run `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`, inspect the diff for scope and request-cost changes, and independently verify the implementation against design.md; correct any drift in place and record it in review.md.
- [x] 4.5 Write review.md with exactly What shipped, Verification, Drift from design.md and Not done, reporting actual checks, affected classes and any deferred environment/credential checks. Verify the delta describes shipped behavior before archive.
- [x] 4.6 Run `./gradlew checkstyleMain checkstyleTest` and the affected HTTP regression classes with exact filters: `./gradlew :server:test --tests "com.epam.aidial.core.server.UniversalFileApiTest" --tests "com.epam.aidial.core.server.FileApiTest" --tests "com.epam.aidial.core.server.ResourceOperationApiTest" --tests "com.epam.aidial.core.server.SkillResourceApiTest" --tests "com.epam.aidial.core.server.ProjectResourceApiTest" --tests "com.epam.aidial.core.server.OrgUnitSkillApiTest" --tests "com.epam.aidial.core.server.SkillPublicationApiTest" --tests "com.epam.aidial.core.server.ProjectPublicationApiTest"`; run other actually touched unit classes with exact `--tests` filters, never the full suite.

## 5. Key grants inside a resource

- [x] 5.1 Give a path inside a skill or project its root's permissions in the generic lookup, and look up the requested file URL on the v1 file and metadata routes; verify UniversalFileApiTest.testGrantInsideResource/testFileGrantFollowsTheFileUrl and UniversalFileMetadataControllerTest.
- [x] 5.2 Check attachments and per-request grants inside a resource through the same lookup, keeping root grants; verify UniversalFileApiTest.testOwnFileAttachedToModel/testSharedFileAttachedToModel/testGrantPerRequestInsideResource and PerRequestPermissionsApiTest.

## Workflow follow-up

- Open the proposal/spec-delta draft PR before implementation, as required by CLAUDE.md.
- After proposal review, start the apply workflow on this change; do not infer approval from creating the draft.
- After all non-deferred tasks and review.md are complete, archive with `npx -y @fission-ai/openspec@1.14.3 archive universal-file-api -y`, then `npx -y @fission-ai/openspec@1.14.3 validate --specs --strict`.
- Stage only named issue files, commit with the required attribution, update the same PR and mark it ready once implementation and checks are complete.
