# Proposal

## Why

`POST /v1/ops/resource/list-dependencies` leaves a Router out: a Router that an Application, a Model or a ToolSet names gives no node, and a Router cannot be a root, although its `resource_dependencies` are the list of deployments it may reach. A caller cannot ask what a Router needs, and a graph that reaches a Router stops at it.

## What Changes

- A Router is listed as a node of `type` `router`, whether a Deployment names it by short name or by URL, or another Router links it. Its references are followed: `interceptors` (a Router declares none), `dependencies`, `icon_url`, `catalog_schema_id`, the markers of `catalog_properties`, and, as for an Application, `application_type_schema_id` and the markers of `application_properties`.
- A Router may be a root. It lies only in `platform/`, so the rules of a Model and an Interceptor apply: an explicit admin names it, anyone else gets `403` whether or not it exists, and an admin who names one in `public/` gets the `400` of the location. The `400` for a type that cannot be a root names five types.
- The walk follows the `resource_dependencies` of a Router. Every entry is a delegated link, and its `target.url` names a Model, an Application or a Router of the configuration: the edge has the pointer `/resource_dependencies/<i>/target/url`, and the target is found by its type and name, so one that only `aidial.config.json` defines is a node with `url` null. A link to an alias is not followed.
- A caller who is not an admin sees a Router only when its `user_roles` admit them, as for a Model, and each target of a link is decided on its own.
- What a caller sees: a Router that a listed Deployment names was left out and is now a node with its edges. A Router root was a `400` for every caller; it is now a `200` for an admin and a `403` for anyone else. The format of the request and of the answer, the limits and the access rules of the walk do not change.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the types that can be a root and a node, the references of a Router, the roles of a Router, the text of the `400` for a type that cannot be a root, and the platform blobs that are looked up by short name.

## Out of scope

- An Alias, as a root, as a node, or as the target of a link; a link to an alias is left out and logged as unsupported. It is the next change.
- `resource_dependencies` of an Application, which holds requests as well as delegated links.
- `Model.tokenizerModel`, `interfaces.*.translator`, `function.source_folder` and the `editor_url` of a Router.
- A request form `{type, name}` for an entity that only `aidial.config.json` defines; roots stay stored resources with a URL.
- The format of the answer, the limits and the access rules of the walk.

## Impact

- Code: `DependencyTypePolicy`, `DependencyRequestParser` (the `400` text), `DeploymentEdgeDiscovery` (the pair of the application type schema, the links), `ShortNameResolver` (a lookup by type), `DependencyWalker` (the count of declared links), `UserAccessPolicy` (the roles of a Router), `PlatformBlobPaths` (the platform blobs of Routers), `docs/dependency-list.md`, `docs/error_codes.md` and the texts of `DependencyListController` and `docs/open_api_core.yaml`. No new setting.
- Tests: the type policy, the parser, the access policies, the discovery, the short-name resolver, the blob paths, the walker and the API tests of the endpoint.
- Builds on: #2532 (change `dependency-graph-more-roots`, merged), whose decisions D1, D4 and D7 this change applies to a fourth type.
- Motivation: the Out of scope of `dependency-graph-more-roots`, which named the Router and the Alias and left them for later. This change covers the Router and the links of its `resource_dependencies`, and leaves out the rest of the list above.
- Supersedes: none. The Router was a line of Out of scope in `dependency-graph-more-roots`, not a decision `D<n>`.
