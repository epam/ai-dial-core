# Review

## What shipped

- An explicit admin names as a root, and is told the dependencies in, a user bucket (`Users/`, `Keys/`) that they may read: their own bucket or one
  shared with them, decided by `lookupInitiatorPermissions` as for any other caller. `public/`, `platform/` and the file configuration keep the admin
  treatment. The `400` for any other root now says "must be in public/, platform/ or a bucket you may read".
- A folder (a URL ending with `/`) named in `dependencies` or under a `dial:resource` / `dial:file` marker is listed as `{"url": ".../dir/"}`
  for every caller, in `public/` or in a user bucket, with no read, no existence check, no check of the caller's right and no policy call.
  `icon_url` still lists a file only.
- `docs/dependency-list.md`, `docs/error_codes.md` and the text of the `400` (annotation and `docs/open_api_core.yaml`) updated.

## Measurement

`DependencyWalkerTest`, with a permission function that records the size of each lookup:

| Walk | Lookups of the right to read |
|---|---|
| Admin, user-bucket root with 2 files and 1 Application in its bucket, a platform Model, a public File, and a file one level down | 2: 2 targets in the first level, 1 in the second. The Model and the public File are never looked up |
| Admin, `public/` and `platform/` only | 0 |
| Admin, only a folder of a user bucket | 0 |
| Folder next to a file, policy that lists nothing | the policy is called once (for the file), and not at all for a level of folders only |

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- `:server:test --tests` for `DependencyAccessPolicyTest`, `DependencyWalkerTest`, `DependencyTypePolicyTest`, `DeploymentEdgeDiscoveryTest`,
  `PlatformBlobReachedByUrlWalkTest`, `DependencyListControllerSelectionTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`,
  `DependencyListLimitApiTest`, `DependencyRequestParserTest`: pass (183 tests).
- `./gradlew mergeOpenApiSpec lintMergedOpenApi`: passes; its 134 warnings are about `oneOf` schemas of the admin manifests, none about this route.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: 36 passed.
- The tests ran with `AnalyticsLogContextTest.java` (an untracked file of the working tree that does not compile against `development`) excluded
  from test compilation by an init script outside the repository; the file was not touched.

## Drift from design.md

- A folder in `platform/` is not a candidate. The first reading of "supported as a resource of that type" would have listed a folder of Models in
  `platform/`, which would let a folder URL bypass the roles of a deployment. D2, the differences table and the folder requirement now say
  `public/` and user buckets only.
- Task 1.2 named `DependencyListControllerSelectionTest` for the message of the `400`; the message is made inside the walk on the task executor, so
  `DependencyListApiTest` covers it.

## Not done

None.
