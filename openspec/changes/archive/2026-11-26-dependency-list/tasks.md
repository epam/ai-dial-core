# Tasks

Class names are in `server/src/main/java/com/epam/aidial/core/server`; tests are in `server/src/test/java/com/epam/aidial/core/server/`
(API tests at that level, unit tests under `service/`, `controller/`, `validation/`). Each spec scenario is named by the test class in the task
that covers it; scenario names are the headers in `specs/dependency-listing/spec.md`. A scenario about a reference rule, the walk or a policy is
covered by a unit test; the API tests cover only the HTTP boundary (route, statuses, shape of the answer, the end-to-end behaviour of a policy).
No setting, `docs/dynamic-settings/*.md` page or `CLAUDE.md` text changes, because the feature adds no setting.

## 1. Reference discovery

- [x] 1.1 Marker capture and the schema services: `validation/MarkerRecorder`, `MarkerCollection`, `CollectionIssue`, `CollectionIssueKind`; the hooks in `DialFileKeyword`, `DialResourceKeyKeyword`, `CatalogFileKeyword`; `ApplicationSchemaService.buildReferenceSchema` with a `quiet` download and a schema factory that refuses every non-local `$ref`; `CatalogSchemaService.buildReferenceSchema`. Verify: `MarkerRecorderTest` and `RequestTimeCollectionCompatibilityTest` pass; `ApplicationSchemaServiceTest` keeps the existing request-time cases unchanged and green and adds only the key cases of `buildReferenceSchema` and of the live and quiet download; `CatalogSchemaServiceTest` adds the cases of its `buildReferenceSchema` (scenarios: Marker in application properties, Live request, Remote reference, Log of a failed download, all in `ApplicationSchemaServiceTest`).
- [x] 1.2 Short names and schema ids: `ShortNameResolver`, `ShortNameResolution`, `SchemaReferenceResolver`. Verify: `ShortNameResolverTest` and `SchemaReferenceResolverTest` pass (scenarios in `ShortNameResolverTest`: Platform-only entity, File-only entity, Type hint of an interceptors entry, Name that nothing holds, Name held by two types, Skipped entity of another type, Blob and file entity share a name, File entity that no blob replaces; in `SchemaReferenceResolverTest`: Blob name differs from the schema id, One scan per schema type).
- [x] 1.3 Reference discovery: `DeploymentEdgeDiscovery`, `DiscoveredEdge`, `DiscoveryResult`, with no edge for `function.source_folder`; `DependencyTypePolicy` (three outcomes: examine, leaf, unsupported), `FileConfigEntities`, `DependencyResourceNames` (key, origin, type name, wire name). Verify: `DeploymentEdgeDiscoveryTest` passes, with a case that sets `function.source_folder` and expects no edge (scenarios: Fixed fields of an Application, Fields that are not examined, Schema id of a Model, External URL, Unsafe path, icon_url, URL form beside a Model of the same name, Other types); `DependencyTypePolicyTest` covers the three outcomes; `DependencyNamesTest` covers `FileConfigEntities` and `DependencyResourceNames` (scenarios: One origin per resource, Versioned Application).
- [x] 1.4 `./gradlew checkstyleMain checkstyleTest`, then `./gradlew :server:test --tests "*MarkerRecorderTest" --tests "*RequestTimeCollectionCompatibilityTest" --tests "*ApplicationSchemaServiceTest" --tests "*CatalogSchemaServiceTest" --tests "*ShortNameResolver*" --tests "*SchemaReferenceResolverTest" --tests "*DeploymentEdgeDiscoveryTest" --tests "*DependencyTypePolicyTest" --tests "*DependencyNamesTest"`.

## 2. The walk and the access policy interface

The admin policy is the first implementation of the policy; the initiator policy follows in group 4.

- [x] 2.1 Add `DependencyAccessPolicy` with the two questions of design D3 (may this root be used; may these targets be listed, asked once for a whole level of the walk) and `AdminAccessPolicy`: `public/` and `platform/` roots, the admin gate for `public/`, `platform/` and the file configuration, roles of a deployment not checked, every other location unsupported. Verify: `DependencyAccessPolicyTest` (scenarios: Platform dependency, Restricted deployment).
- [x] 2.2 Bind a stored body to its entity in `DependencyWalker.bindStored` (no value in a message), add `DependencyResource(type, url, name, origin)`, `DependencyRootEntry` (the same four fields and `dependencies`) and `DependencyListResponse`. Verify: `DependencyWalkerTest` covers a root whose body cannot be bound; `DependencyListApiTest` checks that an item holds exactly four fields and a root entry five (scenario: Shape of the answer), and `DependencyListAccessApiTest` that a `null` `url` is serialized.
- [x] 2.3 Add `DependencyWalker`: one exploration for all roots with a queue, a set of resources met and the references of each examined resource, then one breadth-first pass per root over those references (the root is in its own set of resources met from the start, so it is never in its own list); a leaf is checked for existence only; the configuration is read as one `ConfigState`, without a lock. Verify: `DependencyWalkerTest` (scenarios: Root named twice, Several roots, Cycle between two Applications, Cycle between a Model and an Interceptor, Diamond, Root that another root needs, Resource that two roots reach, A shared dependency is read once, Order, Reference to itself, Two roots with shared dependencies, Model to Interceptor to File, A leaf is not examined, Application without dependencies, Entity of the file configuration, Token-like value).
- [x] 2.4 Measurement: `DependencyWalkerTest` counts `ResourceService` calls and, with a counting fake policy, the calls for targets, over two roots that reach a graph of 50 resources with a cycle and a diamond, and asserts one read per examined resource, one existence check per leaf, no body held after its references are found, and one policy call per level of the walk. Verify: the test passes and checks the memory rule of design D9 (nothing but the queue, the set of resources met, the references of each examined resource and the answer is held); the counts go in `review.md`. (deferred: a run on a real cluster, needs one.)
- [x] 2.5 `./gradlew checkstyleMain checkstyleTest`, then `./gradlew :server:test --tests "*DependencyAccessPolicyTest" --tests "*DependencyWalkerTest"`.

## 3. The endpoint

The endpoint serves every authenticated caller. This group builds it and tests it with the admin policy, which exists after group 2; group 4 adds the initiator policy, and the same endpoint then serves users too.

- [x] 3.1 Add `RouteTemplate.DEPENDENCY_LIST` and its entry in `ControllerSelector`. Verify: `DependencyListApiTest` (scenario: The route answers).
- [x] 3.2 Add `DependencyRequestParser` (`DependencyRequestBody`, `DependencyRoot`, `DependencyRequest`), parsing with the `EncryptionService`. Verify: `DependencyRequestParserTest` (scenarios: Body that is not a selection, Field that is not part of the request, Root that is not an Application).
- [x] 3.3 Add `DependencyListController`: choose the policy (explicit admin, otherwise the initiator policy of group 4), `403` for a per-request key before the body is read, `checkRoots`, the walk on the task executor, `200` with `DependencyListResponse`, every status decided before the body; add `@ApiOperation` (200 `application/json`, 400, 403, 404, 500, `x-preview`) and the class to `CONTROLLER_CLASSES` of `AnnotationEndpointCollector`. Verify: `DependencyListControllerSelectionTest` (scenario: Per-request key, and `400` for an unreadable body) and `./gradlew mergeOpenApiSpec lintMergedOpenApi` passes with no new warning; `docs/open_api_core.yaml` is generated and committed by CI, so it is not part of this branch.
- [x] 3.4 API tests of the HTTP boundary, with a `DependencyListApiSupport` helper that posts to the route and parses the JSON: `DependencyListApiTest` (scenarios: Root URL round trip, Missing File, Findings do not fail the request, User bucket for an admin); the scenario Runner fails is covered by the unit tests of `ApplicationSchemaService` (`collectMarkers_aRunnerFailureOfAnyCauseIsSchemaUnavailable`, `collectMarkers_logsNoEndpointAndNoExceptionWhenTheDownloadFails`) and of the schema issue in `DeploymentEdgeDiscoveryTest`.
- [x] 3.5 Docs: write `docs/dependency-list.md` (request, answer, fields, statuses, what the list does not hold) and update `docs/error_codes.md` (`400`, `403`, `404`, `500` for this route). Verify: every status and field in the page appears in a test of 3.2 to 3.4.
- [x] 3.6 `./gradlew checkstyleMain checkstyleTest`, then `./gradlew :server:test --tests "*DependencyList*" --tests "*DependencyRequestParserTest"`.

## 4. The initiator policy

- [x] 4.1 Confirm from the code how an Application in a user bucket is read by URL (`EntityBucketBinding` allows them in `public/` and `platform/` only, and the Configuration API is not the user path); record the result in `design.md` Code map, and a drift in the decision it concerns. Verify: the entry names the class and method that read such an Application for a user.
- [x] 4.2 Add `UserAccessPolicy`: roots in the caller's own bucket, a bucket shared with the caller, or `public/`; a platform root is refused; every URL target needs the right to read from `lookupInitiatorPermissions`, asked once per level; a deployment of the configuration is listed only when its roles admit the caller and is then followed, with `url` null; an Interceptor is listed and followed; an element that fails is left out; never `lookupPermissions`. Verify: `DependencyAccessPolicyTest` (scenarios: Public folder rules, Role allows, Through a platform Model, Interceptor) and `DependencyListAccessApiTest` (scenarios: Own bucket, Shared resource, Dependency the caller may not read, Role does not allow, Global reader, No decrypted bucket).
- [x] 4.3 Check the roots for the initiator policy in the order of the spec: the right to read first (`403`), then existence (`404`), and `403` for a platform root. Verify: `DependencyListAccessApiTest` (scenarios: Another user's Application, Missing root the caller may read, Platform root); the status and the message of `403` do not depend on whether the Application exists.
- [x] 4.4 Check that nothing the caller may not read reaches the answer or a log record: no body, endpoint, key, role or absolute path. Verify: `DependencyListAccessApiTest` (scenario: Application with an endpoint and upstream keys, with a user caller) and a log capture over a walk with hidden elements.
- [x] 4.5 Docs: add the two policies to `docs/dependency-list.md` (who sees what, `403` before `404`, the `private` origin, `url` null for configuration deployments). Verify: each rule in the page is covered by a test of 4.2 or 4.3.
- [x] 4.6 `./gradlew checkstyleMain checkstyleTest`, then `./gradlew :server:test --tests "*DependencyAccessPolicyTest" --tests "*DependencyListAccessApiTest" --tests "*DependencyListApiTest"`.

## 5. Concurrency and the whole change

- [x] 5.1 Add an API test that runs a walk while an admin write that takes the bucket locks runs: neither waits for the other and the walk answers `200` (scenario: Concurrent admin write, `DependencyListApiTest`). Verify: the test passes without a lock-wait timeout.
- [x] 5.1a Add tests that the walk holds no lock on the configuration and reads one publication: `ConfigStatePublicationTest.testSnapshotDoesNotWaitForPublicationThatHoldsTheLock` (scenario: Configuration publication in progress) and `ConfigStatePublicationTest.testSnapshotNeverPairsConfigurationOfOnePublicationWithSkippedEntitiesOfAnother` (scenario: One publication). Verify: the tests pass.
- [x] 5.2 Write `review.md` in the change folder with the counts of 2.4, the result of 4.1 and the checks run. Verify: the file exists and each check in it names its command.
- [x] 5.3 Final run: `./gradlew checkstyleMain checkstyleTest`, the test classes named in groups 1 to 4, and `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`. (deferred: the full suite runs in CI after the push.)

## 6. Limits, messages and the follow-ups of the review

- [x] 6.1 Limit a walk to 1000 resources (D12). Scenarios "Walk of exactly the limit", "Walk over the limit" and "Resource that does not exist":
  `DependencyWalkerTest.testWalkThatReachesTheMostResourcesIsAnsweredAndOneMoreIsRefusedBeforeItIsRead`, `testResourcesThatDoNotExistCountTowardsTheLimit` and
  `DependencyListApiTest.testWalkThatReachesTheMostResourcesIsAnsweredAndOneMoreIsRefused`.
- [x] 6.2 `400` for text after the JSON and for a root of an administrator outside `public/` and `platform/` (the message names the location), `413` for a `Content-Length`
  beyond 32 bits: `DependencyRequestParserTest.testContentAfterTheJsonIsRejectedWithoutEchoingIt`, `DependencyListApiTest.testContentAfterTheJsonIsBadRequestAndEchoesNothing`,
  `testRootInUserBucketIsRefusedForExplicitAdmin`, `DependencyListControllerSelectionTest.testBodyThatDeclaresLengthBeyondTheRangeOfIntIsRefusedWithoutReadingIt`.
- [x] 6.3 Logs: an external URL at INFO with `reason=external`, an unreadable body at DEBUG in a user bucket, one record for a missing resource that several references name, `instance-invalid`:
  `DependencyWalkerTest.testExternalUrlIsLoggedAtInfoWithItsReason`, `testRootOfUserWhoseBodyCannotBeBoundIsLoggedAtDebugAndNotForTheOperator`,
  `testMissingTargetThatSeveralReferencesNameIsLoggedOnceUnderTheFirstOne`, `testValueThatDoesNotMatchItsSchemaIsLoggedAsIncompleteWithItsPointerAndNotItsValue`,
  `testModelWithFieldOfApplicationIsListedAndNothingItNamesIsFollowed`.
- [x] 6.4 HTTP tests of the scenarios that had a unit test only: `DependencyListApiTest.testFormerPathIsGone`, `testCallerThatHoldsPerRequestKeyIsForbiddenAndNothingAboutTheRootsIsDisclosed`,
  `testBodyThatIsEmptyOrOnlyWhitespaceIsBadRequest`, `testSchemaWhoseRunnerDoesNotAnswerIsListedAndDoesNotFailTheRequest`, `testRootThatDoesNotExistIsNotFoundAndTheMessageIsPlainText`.
- [x] 6.5 Docs and OpenAPI: `docs/dependency-list.md`, `docs/error_codes.md`, `docs/open_api_core.yaml` by `./gradlew replaceSpec`, with the three fields of the root entry removed by hand because the merge keeps the old properties.
- [ ] 6.6 (deferred: needs a Runner that answers slowly) the 5 second timeout of a Runner is not asserted.

## Workflow follow-up

- Archive the change with `npx -y @fission-ai/openspec@1.14.3 archive dependency-list -y` after the non-deferred tasks are checked and `review.md` exists, then `validate --specs --strict`.
- Open the draft PR with `proposal.md` and the spec delta before the code, as `CLAUDE.md` asks for a change that is not small.
