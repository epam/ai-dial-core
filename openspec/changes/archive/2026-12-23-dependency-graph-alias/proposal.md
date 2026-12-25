# Proposal

## Why

`POST /v1/ops/resource/list-dependencies` leaves an Alias out. A Deployment that names an alias, and a Router that links one, give no node, and each alias link is logged as `unsupported` at WARN on every request, also for a valid configuration. The URL of an alias as a root is a `400`. A graph that reaches an alias stops there, so a Router that reaches its models through aliases looks smaller than it is, and an operator who wants to know what one alias needs has to find a resource that names it.

## What Changes

- An Alias is listed as a node of `type` `alias`, and the walk follows its `target.path` and its `icon_url`. The other fields of a Deployment do not apply to an alias, so they are not read.
- A target path of a config deployment (`<models|applications|toolsets|routers>/<name>`) is found by its type and name, so a target that only `aidial.config.json` defines is a node with `url` null. A target path of a resource (`<applications|toolsets>/<bucket>/<path>`) is classified as any URL. An alias never targets an alias, so aliases do not chain.
- A platform alias (a blob of `platform/` or an entity of the file configuration) is in the merged configuration: a short name finds it, and a caller who is not an admin sees it when its `user_roles` admit them. A public alias is a stored resource at `aliases/public/<name>` that the merged configuration does not hold: it is reached by its URL only, and a caller who is not an admin sees it when they may read it, whatever its `userRoles`.
- The delegated link of a Router to `aliases/platform/<name>` is found by name and to `aliases/public/<name>` by URL, so the record `unsupported` for an alias link is gone.
- A URL of an Alias is accepted as a root, and the Alias is listed as the first node with the edges of its `target.path` and `icon_url`. A platform alias is a root for an explicit admin only, as every root in `platform/` is: any other caller is refused with `403`, whether or not it exists. A public alias is a root for a caller who may read it, whatever its `userRoles`, as a public ToolSet is. A body that Core ignores at run time, an alias that does not exist and an alias that only `aidial.config.json` defines are `404`. An alias in a folder of `aliases/public/` or in a user bucket is not a root: a `400` for an explicit admin and a `403` for any other caller.
- The `400` for a URL of a type that cannot be a root names six types: an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet.
- What a client sees: an alias that a listed Deployment names was left out and is now a node with its edge, so some answers grow, and a request that named an Alias and got a `400` is served. The format of the request and of the answer and the limits do not change.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the types the walk lists, follows and accepts as a root, the references of an Alias, the access to a platform and to a public alias, the delegated links of a Router, the values of the node `type` and the message of the `400` for a type that cannot be a root.

## Out of scope

- An alias in a user bucket, which the configuration API does not allow: it is refused as a root and is not followed.
- A root named by a short name, or by `{type, name}`, for an entity that only `aidial.config.json` defines.
- Listing a platform alias to a caller who is not an admin as a root by its `user_roles`: no root in `platform/` is listed to such a caller.
- `presentAs`, `defaultHeaders`, `userRoles` as a source of the roles of the target, and the retargeting of toolset aliases.
- The `resource_dependencies` of an Application, `Model.tokenizerModel`, `interfaces.*.translator` and `function.source_folder`.
- The format of the answer and the limits.

## Impact

- Code: `DependencyTypePolicy` (the Alias entry, its root flag, where a public alias is supported), `DeploymentEdgeDiscovery` (the edge of an alias, the links of a Router), `DependencyWalker` (how an alias is read), `UserAccessPolicy` (the roles of a platform alias, the user bucket types), `AdminAccessPolicy` (the message of a refused root), `PlatformBlobPaths` (the platform blobs of aliases), `DependencyRequestParser` and `DependencyListController` (the six types), `docs/dependency-list.md`, `docs/error_codes.md` and `docs/open_api_core.yaml`. No new setting and no new read.
- Tests: the type policy, the request parser, the access policies, the discovery, the short-name resolver, the blob paths, the walker and the API tests of the endpoint.
- Builds on: the change `dependency-graph-router-roots`, archived in this branch as `2026-12-22-dependency-graph-router-roots` and not merged into `development` yet, so this change is made on the same branch and goes with it.
- Motivation: the Out of scope of `dependency-graph-router-roots`, which named the Alias as the next change.
- Supersedes: `2026-12-22-dependency-graph-router-roots` D6 (a link to an alias is not followed).
