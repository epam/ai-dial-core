# Proposal

## Why

`POST /v1/ops/resource/list-dependencies` leaves an Alias out: a Deployment that names an alias, and a Router that links one, give no node, and each alias link is logged as `unsupported` at WARN on every request, also for a valid configuration. A graph that reaches an alias stops there, so a Router that reaches its models through aliases looks smaller than it is.

## What Changes

- An Alias is listed as a node of `type` `alias`, and the walk follows its `target.path` and its `icon_url`. The other fields of a Deployment do not apply to an alias, so they are not read.
- A target path of a config deployment (`<models|applications|toolsets|routers>/<name>`) is found by its type and name, so a target that only `aidial.config.json` defines is a node with `url` null. A target path of a resource (`<applications|toolsets>/<bucket>/<path>`) is classified as any URL. An alias never targets an alias, so aliases do not chain.
- A platform alias (a blob of `platform/` or an entity of the file configuration) is in the merged configuration: a short name finds it, and a caller who is not an admin sees it when its `user_roles` admit them. A public alias is a stored resource at `aliases/public/<name>` that the merged configuration does not hold: it is reached by its URL only, and a caller who is not an admin sees it when they may read it, whatever its `userRoles`.
- The delegated link of a Router to `aliases/platform/<name>` is found by name and to `aliases/public/<name>` by URL, so the record `unsupported` for an alias link is gone.
- An Alias is not a root: its URL as a root is still a `400` that names the five types.
- What a client sees: an alias that a listed Deployment names was left out and is now a node with its edge, so some answers grow. The format of the request and of the answer, the limits and the access rules of the walk do not change.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the types the walk lists and follows, the references of an Alias, the access to a platform and to a public alias, the delegated links of a Router, and the values of the node `type`.

## Out of scope

- An Alias as a root, and an alias in a user bucket, which the configuration API does not allow.
- `presentAs`, `defaultHeaders`, `userRoles` as a source of the roles of the target, and the retargeting of a toolset alias.
- The `resource_dependencies` of an Application, `Model.tokenizerModel`, `interfaces.*.translator`, `function.source_folder`, and a request form `{type, name}` for an entity that only `aidial.config.json` defines.
- The format of the answer, the limits and the access rules of the walk.

## Impact

- Code: `DependencyTypePolicy`, `DeploymentEdgeDiscovery` (the edge of an alias, the links of a Router), `UserAccessPolicy` (the roles of a platform alias), `PlatformBlobPaths` (the platform blobs of aliases), `docs/dependency-list.md`, and the texts of `DependencyListController` and `docs/open_api_core.yaml` if they name the types. No new setting and no new read.
- Tests: the type policy, the access policies, the discovery, the short-name resolver, the blob paths, the walker and the API tests of the endpoint.
- Builds on: the change `dependency-graph-router-roots`, archived in this branch as `2026-12-22-dependency-graph-router-roots` and not merged into `development` yet, so this change is made on the same branch and goes with it.
- Motivation: the Out of scope of `dependency-graph-router-roots`, which named the Alias as the next change. This change covers the Alias as a node and its target, and leaves out the rest of the list above.
- Supersedes: `2026-12-22-dependency-graph-router-roots` D6 (a link to an alias is not followed).
