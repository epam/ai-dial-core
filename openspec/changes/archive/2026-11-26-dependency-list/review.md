## What shipped

`POST /v1/ops/resource/list-dependencies` (`x-preview`) lists, for each Application named in `resources`, the flat list of the resources it reaches, for an
explicit admin (`public/`, `platform/` and the file configuration, no role check) and for any other caller (own bucket, shared buckets and `public/`
by the right to read, configuration Models and Applications by `user_roles`, Interceptors and schemas listed). The graph is explored once for all roots, each
resource is read once and only its references are kept, the walk takes no bucket lock, and an element the caller may not see is left out without a
trace. A per-request key is `403`; a root is authorized before it is looked up. Docs: `docs/dependency-list.md` and `docs/error_codes.md`. `docs/open_api_core.yaml` is regenerated with `./gradlew replaceSpec`.

## Verification

- `./gradlew checkstyleMain checkstyleTest` passes.
- `./gradlew :server:test` over the classes of groups 1 to 4 passes: `MarkerRecorderTest`, `RequestTimeCollectionCompatibilityTest`,
  `ApplicationSchemaServiceTest`, `CatalogSchemaServiceTest`, `ShortNameResolver*`, `SchemaReferenceResolverTest`, `DeploymentEdgeDiscoveryTest`,
  `DependencyTypePolicyTest`, `DependencyNamesTest`, `DependencyAccessPolicyTest`,
  `DependencyWalkerTest`, `DependencyRequestParserTest`, `DependencyListControllerSelectionTest`, `DependencyListApiTest`,
  `DependencyListAccessApiTest`.
- `./gradlew mergeOpenApiSpec lintMergedOpenApi`: no new lint warning (the generated `docs/open_api_core.yaml` is left to CI).
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: all items pass.
- Measured in `DependencyWalkerTest` (two roots reaching 50 resources through a diamond and a cycle): 34 reads (one per Application), 16 existence checks
  (one per File), 3 policy calls (one per level), and no body kept after its references are found.
- `DependencyListApiTest.testWalkDoesNotWaitForAnAdminWriteThatHoldsTheBucketLocks` runs a walk while the test holds the bucket locks of every admin write;
  it answers `200` without a lock wait.
- `ConfigStatePublicationTest.testSnapshotDoesNotWaitForPublicationThatHoldsTheLock` and `testSnapshotNeverPairsConfigurationOfOnePublicationWithSkippedEntitiesOfAnother`: a
  snapshot is taken while another thread holds the publication lock, without waiting for it, and it never pairs the configuration of one publication
  with the skipped entities of another.
- `ConfigStatePublicationTest.testSnapshotHoldsTheFileConfigurationThatTheMergedOneWasBuiltFromNotTheLiveOne` and `testPublicationsThatDoNotReadTheFilePassItOn`: the
  file configuration is a part of the state, so after a reload of the file and before the rebuild a snapshot pairs the merged configuration with the
  file it came from; on the throughput test of the walk under a full rebuild every 100 ms the lock-free read kept about 0.9 of the throughput of reads
  alone, against about 0.6 with the publication lock.
- `DependencyRequestParserTest.testRequestOfTheMostRootsIsAcceptedAndOneMoreIsRejected` and `DependencyListApiTest.testRequestOfTheMostRootsIsAnsweredAndOneMoreIsRefusedBeforeAnyWalk`:
  100 roots are answered and a 101st is a `400` for an administrator and for a user, before any root is read; the walk is limited to 1000 resources (D12, task 6.1).
- Task 4.1: an Application in a user bucket is read by URL through `ApplicationService.getApplication` (`ResourceService.getResourceWithMetadata`), the
  same stored body that the walker reads with `ResourceService.getResource`; recorded in the design Code map.
- Task 6.1: a walk of 1000 resources took 10-16 s cold and about 1 s warm in the API test (embedded Redis, blobs on the local disk, not production); the limit is the setting
  `dependencyList.maxResources`, 1000 by default, so an operator can lower it.
- Task 6.7: a 20 MB body sent in chunks was answered `413` in about 0.3 s in each of three runs of a throwaway API test, and the next request was served (the test was
  deleted; `DependencyListApiTest` keeps a 3 MB one).
- Task 6.8: a root that names 10 resources under a limit of 5 is refused with one read and no call of the access policy.
- Task 6.9: a property name with a line break, a carriage return or a line separator reaches the log as one line.

## Drift from design.md

- `DependencyAccessPolicy` has a third method, `isSupported`: reference discovery asks it which locations and types are candidates, because the check was
  fixed to `public/` and `platform/` and a user-bucket URL could never become a candidate. D3 now says so.
- The spec says `url` is null for "a deployment of the configuration" listed for a caller who is not an admin. It is read as a Model or an Application, so
  an Interceptor and a schema of `platform/` keep their URL. Recorded in the Code map.
- A user bucket is followed for an Application, a File, a Prompt and a Skill; the other types are configuration entities.
- The classification order of D10 puts a value without `/` before the unsafe-segment check; nothing observable differs, because a name is only looked up.
- A body with a field that its type does not have is unbound, as in the rebuild of the configuration; the spec says so.

## Not done

- A run on a real cluster (needs one).
- The full suite runs in CI after the push.
- No test starts an admin write while a walk is in progress; the walk holding no lock is tested, and a write cannot wait for a lock that is never taken.
- The draft PR with `proposal.md` and the spec delta that `CLAUDE.md` asks for before the code is not opened; nothing is committed.
- No deadline of a walk, a level is read one resource at a time, and the answer is not capped (at most 100 roots times 999 resources).
- The 5 second timeout of a Runner is not asserted (task 6.6).
- The other 27 controllers still read the body with `request.body()`, so a body in chunks is unbounded in memory there; only the dependency list counts it (D13).
