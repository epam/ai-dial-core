# Review

## What shipped

- `POST /v1/ops/resource/list-dependencies` lists an Alias as a node of `type` `alias`, whether a Deployment names it by short name or by URL or a Router links it, and follows its `target.path` (pointer `/target/path`) and its `icon_url`. The other fields of a Deployment do not apply to an alias, so they are not read.
- A target path of a deployment of the configuration (`models|applications|toolsets|routers/<name>`) is found by its type and name, so a target that only `aidial.config.json` defines is a node with `url` null; a path of a stored Application or ToolSet is classified as a URL. A path of another form, a path to a folder and a path that starts with `aliases/` are not followed, so aliases do not chain.
- A platform alias is in the merged configuration: a short name finds it, and a caller who is not an admin sees it when its own `user_roles` admit them, the roles of its target being decided on the target. A public alias lies directly in `aliases/public/` and is reached by its URL only; a caller who is not an admin sees it when they may read it, whatever its `userRoles`. A public alias that breaks the rules of a stored alias (a target that is a router, for example) is ignored at run time and is not listed.
- The delegated link of a Router to `aliases/platform/<name>` is found by name and to `aliases/public/<name>` by URL, so the record `unsupported` for an alias link is gone.
- An Alias is not a root: its URL as a root is still a `400` that names the five types.
- The platform blobs of aliases are indexed by short name, like the other Deployment types.
- Docs: `docs/dependency-list.md`. The texts of the controller, `docs/open_api_core.yaml` and `docs/error_codes.md` name only the types of a root and did not change.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- Passing on the final code: `DependencyTypePolicyTest`, `DependencyRequestParserTest`, `DependencyAccessPolicyTest`, `PlatformBlobPathsTest`, `ConfigStatePublicationTest`, `ShortNameResolverTest`, `DeploymentEdgeDiscoveryTest`, `DependencyWalkerTest`, `PlatformBlobReachedByUrlWalkTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DependencyListControllerSelectionTest`, `DependencyListSettingsTest`, `RouterApiTest`, `MergedConfigStore*Test` and the alias tests.
- `./gradlew :openapi-generator:mergeOpenApiSpec`: no difference from `docs/open_api_core.yaml`.
- `openspec validate --all --strict` passes, before and after the archive.

## Drift from design.md

- D3 first said that a caller sees a public alias when they may read it, and the spec had a scenario for a caller who may not. A public alias lies directly in `aliases/public/`, where the rule of a folder did not hide it in a test, so that scenario cannot be shown. It became "Public Alias in a folder", and D3 and the docs no longer promise that every caller reads one.
- A public alias must lie directly in `aliases/public/`: `DependencyTypePolicy.isSupported` takes it from `AliasService.isStoredAliasLocation`, and an existing test of folder candidates now leaves the Alias out. This was not in the first design.
- A review showed that the walk read a public alias with the lenient binder, so an alias that Core ignores (a target that is a router) was listed. `DependencyWalker.loadDeployment` now reads a public alias through `StoredAliases.parse`, as `AliasService` does; D3, the Code map and the spec say so.
- A later review showed that the same read was applied to a platform alias blob, which the configuration validates by its own rules and which may target a resource of a user bucket, so such an alias was dropped. The stored-alias rules now apply to a public alias only, and the spec has the scenario "Platform Alias that targets a resource of a user bucket".
- The claim "no cycle goes through an alias" was wrong: a cycle through an alias is possible and is cut by the visited set. The texts now say that aliases do not chain.

## Not done

- The Router change `dependency-graph-router-roots` is archived on the same branch and is not merged into `development` yet; this change goes with it.
- The pre-read count of references charges an alias for `interceptors` and `dependencies`, which are not read; it is an upper bound, as for the other declared lists.
- An Alias as a root, an alias in a user bucket, `presentAs`, `defaultHeaders` and the retargeting of toolset aliases are not covered.
- For a caller who is not an admin the targets of a Router's links are shown only when their own roles admit them, so the graph is the caller's view and not the reach of the Router; the same holds for the target of an alias.
- A manual run of a local Core with aliases was not done.
