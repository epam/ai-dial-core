# Review

## What shipped

- An explicit admin names as a root, and is told the dependencies in, a user bucket (`Users/`, `Keys/`) that they may read: their own bucket or one
  shared with them, decided by `lookupInitiatorPermissions` as for any other caller. `public/`, `platform/` and the file configuration keep the admin
  treatment. The `400` for any other root now says "must be in public/, platform/ or a bucket you may read".
- A folder (a URL ending with `/`) named in `dependencies` or under a `dial:resource` / `dial:file` marker is a node of the graph for every caller,
  in `public/` or in a user bucket, with an edge from the resource that names it and the pointers of the references. It is made with no read, no
  existence check, no check of the caller's right and no policy call, and nothing under it is listed. `icon_url` still lists a file only; a folder
  in `platform/` and the root folder of a bucket are not candidates.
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
  `DependencyListLimitApiTest`, `DependencyRequestParserTest`, `DependencyListSettingsTest`, `DependencyNamesTest`: pass (221 tests).
- `./gradlew mergeOpenApiSpec lintMergedOpenApi`: passes; the warnings are about `oneOf` schemas of the admin manifests, none about this route.
- `npx -y @fission-ai/openspec@1.14.3 validate --all --strict`: passes.

## Drift from design.md

- A folder in `platform/` is not a candidate. The first reading of "supported as a resource of that type" would have listed a folder of Models in
  `platform/`, which would let a folder URL bypass the roles of a deployment. D2, the differences table and the folder requirement say `public/` and
  user buckets only.
- The root folder of a bucket is not a candidate either: it has no name, so a node could not be given one. The folder requirement says so.
- Task 1.2 named `DependencyListControllerSelectionTest` for the message of the `400`; the message is made inside the walk on the task executor, so
  `DependencyListApiTest` covers it.
- The change was first written against the list answer and was ported to the graph answer of `2026-12-14-dependency-graph-response`: a folder is a
  node with an edge and pointers, where it was an item with a `url` only. The order of the nodes follows the order reached; a folder is not read, so
  its node comes right after the first resource that names it, even ahead of that resource's later siblings.
- A folder that a platform Model or an entity of the file configuration names is no node for a caller who is not an explicit admin: its body is
  not theirs to read (D2a, `DependencyAccessPolicy.isBodyReadable`). The first draft listed it for every caller.
- A review bucket also lies under `Users/<id>/publications/<publicationId>/`, so the user-bucket rule of D1 reached it: an admin could name, and
  probe the existence of, the Application of any user there, as the admin READ on a review copy applies. The admin policy now refuses it by the rule
  that grants that READ (`PublicationService.isReviewBucket`), and a folder in it is no node. A bucket of a user whose id contains `publications` is
  refused with it.

## Not done

None.
