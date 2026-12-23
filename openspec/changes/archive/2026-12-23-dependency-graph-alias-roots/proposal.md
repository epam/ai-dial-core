# Proposal

## Why

An Alias is a node of `POST /v1/ops/resource/list-dependencies` but not a root: a request that names `aliases/platform/<name>` or `aliases/public/<name>` is a `400`. An operator who wants to know what one alias needs, for example a tier alias of a Router, has to find an Application or a Router that names it. The decision that kept the Alias out of the roots (`dependency-graph-alias-nodes` D1) waited for the access rule of each home of an alias. Both rules exist now, for the nodes, so a root needs no new rule.

## What Changes

- A URL of an Alias is accepted as a root, and the Alias is listed as the first node with the edges of its `target.path` and `icon_url`. The walk, the nodes, the edges and the pointers are the ones of an Alias that is reached from another resource.
- A platform Alias (`aliases/platform/<name>`) is a root for an explicit admin only, as every root in `platform/` is: any other caller is refused with `403`, whether or not the Alias exists.
- A public Alias (directly in `aliases/public/`) is a root for a caller who may read it, whatever its `userRoles`, as a public ToolSet is. A body that Core ignores at run time, an Alias that does not exist and an Alias that only `aidial.config.json` defines are `404`.
- An Alias in a folder of `aliases/public/` or in a user bucket is not a root: a `400` for an explicit admin and a `403` for any other caller.
- The `400` for a URL of a type that cannot be a root names six types: an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet.
- What a client sees: a request that named an Alias and got a `400` is served. Nothing else in the format of the request, the answer, the limits or the access rules changes.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the types that can be a root, the message of the `400` for a type that cannot, and the access to an Alias named as a root.

## Out of scope

- A root named by a short name, or by `{type, name}`, for an entity that only `aidial.config.json` defines.
- Listing a platform Alias to a caller who is not an admin by its `user_roles`: no root in `platform/` is listed to such a caller.
- The references of an Alias, the roles of its target and the trade-off that an Alias without `user_roles` is listed by its own roles (`dependency-graph-alias-nodes` D2).

## Impact

- Code: the root flag of the Alias in `DependencyTypePolicy`, the message in `DependencyRequestParser`, the texts of `DependencyListController`, `docs/dependency-list.md` and `docs/error_codes.md`. No new setting, no new read, no new access rule.
- Tests: the type policy, the request parser, the access policies, the walker and the API tests of the endpoint.
- Builds on: `dependency-graph-alias-nodes`, archived in this branch as `2026-12-22-dependency-graph-alias-nodes` and not merged into `development` yet, so this change is made on the same branch and goes with it.
- Motivation: the Out of scope of `dependency-graph-alias-nodes`, which named the Alias as a root as a change of its own.
- Supersedes: `2026-12-22-dependency-graph-alias-nodes` D1 (an Alias is a node and not a root).
