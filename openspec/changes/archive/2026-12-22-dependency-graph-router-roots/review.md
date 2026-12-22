# Review

## What shipped

- `POST /v1/ops/resource/list-dependencies` lists a Router as a node of `type` `router`, whether a Deployment names it by short name or by URL or another Router links it, and follows its references: `dependencies`, `icon_url`, the catalog schema and markers, and, as for an Application, the application type schema and the markers of `application_properties`.
- A Router is a root for an explicit admin only, in `platform/`: `403` for anyone else whether or not it exists, and the `400` of the location for an admin in `public/`. The `400` for a type that cannot be a root names five types.
- The delegated links of a Router (`resource_dependencies`) are edges with the pointer `/resource_dependencies/<i>/target/url`. A target is a Model, an Application or a Router, found by its type and name, so one that only `aidial.config.json` defines is a node with `url` null. An entry is a link only when its `delegate` is true; any other entry gives no edge and no record. Links are counted with the other declared references before they are classified.
- Any other link target is not followed and is logged as `unsupported`: an alias, a URL of another form, a path below a folder.
- A caller who is not an admin sees a Router when its `user_roles` admit them, and each link target is decided on its own.
- The platform blobs of Routers are indexed by short name, like the other Deployment types.
- Docs: `docs/dependency-list.md`, `docs/error_codes.md`, the texts of `DependencyListController` and `docs/open_api_core.yaml`, and the Purpose of the `dependency-listing` spec.

## Verification

- `./gradlew checkstyleMain checkstyleTest`: clean.
- Passing: `DependencyTypePolicyTest`, `DependencyRequestParserTest`, `DependencyAccessPolicyTest`, `PlatformBlobPathsTest`, `ConfigStatePublicationTest`, `ShortNameResolverTest`, `DeploymentEdgeDiscoveryTest`, `DependencyWalkerTest`, `PlatformBlobReachedByUrlWalkTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DependencyListControllerSelectionTest`, `DependencyListSettingsTest`, `RouterApiTest`, `MergedConfigStore*Test`.
- `./gradlew :openapi-generator:mergeOpenApiSpec`: no difference from `docs/open_api_core.yaml`.
- `openspec validate --all --strict` passes, before and after the archive.

## Drift from design.md

- D5 first classified a link of another form as a URL. A review showed that a path below a folder would be looked up by its last segment, and that the spec says such a link is not followed, so D5 and the Code map now say it is not followed.
- D4 first followed every entry of `resource_dependencies`, trusting the configuration to allow delegated links only. A stored Router is not validated like that, so D4 now follows an entry only when its `delegate` is true.
- The spec delta was regenerated from the main spec after `development` was merged, because #2538 changed two of the requirements that it modifies.

## Not done

- An Alias as a root, as a node or as the target of a link; each alias link is logged as `unsupported` at WARN on every request. It is the next change.
- For a caller who is not an admin the targets of a Router's links are shown only when their own roles admit them, so the graph is the caller's view and not the reach of the Router. To be decided.
- The `resource_dependencies` of an Application, which holds requests as well as delegated links.
- The markers of `application_properties` are counted after discovery, not before; this is older than the change and now holds for Routers too.
- A manual run of a local Core with Routers was not repeated.
