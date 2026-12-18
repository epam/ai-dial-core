# Tasks

## 1. An explicit admin in user buckets

- [x] 1.1 Add `isBodyReadable` to `DependencyAccessPolicy` (D6): `true` in `AdminAccessPolicy`, `!isConfiguration` in `UserAccessPolicy`; verify with `DependencyAccessPolicyTest`
- [x] 1.2 `AdminAccessPolicy` takes a `UserAccessPolicy` and hands it the user-bucket roots and targets that are not in a review bucket (D1, D2); update the `new AdminAccessPolicy()` calls in `DependencyAccessPolicyTest`, `DependencyWalkerTest`, `DeploymentEdgeDiscoveryTest` and `PlatformBlobReachedByUrlWalkTest`; verify with `DependencyAccessPolicyTest` (user bucket supported, review bucket not, one lookup for user-bucket items only, none without them)
- [x] 1.3 `DependencyListController.buildList`: build the admin policy over the user policy, refuse an admin root with `400` "must be in public/, platform/ or a user bucket" only when it is unsupported, else `403` (D3); update the `400` / `403` OpenAPI descriptions and the same text in `docs/open_api_core.yaml`; verify with `DependencyListControllerSelectionTest` if it covers the refusal, else the API tests of 1.4
- [x] 1.4 API tests in `DependencyListApiTest` for the scenarios "Admin's own bucket", "Application shared with the admin", "User bucket for an admin" (root `403` whether or not it exists; a reference leaves no node, edge or log record), "Missing root in the admin's own bucket" (`404`) and "Review bucket for an admin" (`400` with the index); rework `testRootInUserBucketIsRefusedForExplicitAdmin` and `testRefusedRootIsReportedWithItsIndexInTheRequestWhateverTheDuplicatesBeforeIt`; run `./gradlew :server:test --tests "*DependencyListApiTest" --tests "*DependencyAccessPolicyTest"`
- [x] 1.5 Update `docs/dependency-list.md` ("Who sees what", "Statuses") and `docs/error_codes.md` (`400`, `403`) for the admin's user buckets; verify the text matches the spec delta
- [x] 1.6 `./gradlew checkstyleMain checkstyleTest` and the test classes of this group pass

## 2. Folder references as folder nodes

- [x] 2.1 `DependencyTypePolicy`: add the reportable-folder check (Applications, ToolSets, Files or Prompts, in `public/` or a user bucket) and the type name `folder` (D8); `isSupported` stays `false` for a folder; verify with `DependencyAccessPolicyTest` or a `DependencyTypePolicy` test
- [x] 2.2 `DeploymentEdgeDiscovery`: a reportable folder in `dependencies` or under a marker is a candidate edge, any other folder stays `unsupported`, and an `icon_url` folder stays unsupported (D7); verify with `DeploymentEdgeDiscoveryTest`
- [x] 2.3 `DependencyWalker`: keep folders out of `seen` and the levels (D10), keep a source's folders only when `policy.isBodyReadable` (D6), log nothing for a folder (D11), and add folder nodes after the resources sorted by `url`, with `name` `""` for a bucket root (D9); update the Javadoc of `DependencyNode` and `DependencyGraphResponse`; verify with `DependencyWalkerTest` (order, dedupe, no storage call and no permission lookup for a folder, no log, root folder name, held back from a platform Model for the user policy, reported for the admin policy)
- [x] 2.4 API tests for the folder scenarios: in `DependencyListAccessApiTest` "Folder under a marker", "Folder the caller may not read", "Public folder whose rules do not allow the caller" and "Folder named by a platform Model for a user"; in `DependencyListApiTest` "Folder in dependencies", "One folder named in several places", "Folder of a type or location that is not supported", "Folder in icon_url", "Folder named by a platform Model for an admin", "Folder that holds nothing", "No log record", "Folders come after the resources", "Folder", "Root folder of a bucket" and "Folder URL"; in `DependencyListLimitApiTest` "Folders do not count"; run those three classes
- [x] 2.5 Update `docs/dependency-list.md` ("Answer": the `folder` type, its fields and the order; "What the list follows": which folder references are reported and from which bodies) and say that a folder node is no promise of access; verify the text matches the spec delta
- [x] 2.6 `./gradlew checkstyleMain checkstyleTest` and the test classes of this group pass

## 3. Integration checks

- [x] 3.1 Run every dependency-list test class together (`*DependencyList*`, `*DependencyWalker*`, `*DependencyAccessPolicy*`, `*DeploymentEdgeDiscovery*`, `*PlatformBlobReachedByUrlWalk*`, `*DependencyListSettings*`) and `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`

## Workflow follow-up

- Write `review.md`, archive the change with `npx -y @fission-ai/openspec@1.14.3 archive dependency-list-admin-buckets-and-folders -y`, then `validate --specs --strict`.
- Commit, staging explicit paths, only when the user asks.
