# Design

## Context

A root is checked before the walk starts: the parser accepts a URL when the type of the table is a root type, and the access policy of the caller then decides which roots are used. An explicit admin may use any root in `public/` and `platform/` that holds its type; any other caller may use a root in `public/` or in a bucket they own or share, when they may read it, and is refused with `403` for a root in `platform/`, whether or not it exists. The walk reads a root as it reads any other resource, so a root that is missing or that Core would not serve is a `404`. An Alias is in the table as a node: it is examined, its two references are followed and each of its homes has its rule for who sees it, but its root flag is off, so a URL of an Alias is a `400`. A platform alias is a blob of `platform/` or an entity of the file configuration. A public alias is a stored resource directly in `aliases/public/`, read by the walk through the parser that Core itself uses, so a body that Core ignores is not found.

## Decisions

### D1. An Alias is a root by the rule of its home
The root flag of the Alias is turned on and no rule is added. The rules already in place give the answer for each home. A platform alias is in `platform/`, so a caller who is not an admin is refused with `403` and an explicit admin is served. A public alias is a stored resource, so the right to read decides, whatever its `userRoles`, as for a public ToolSet. An alias in a folder of `aliases/public/` and an alias in a user bucket are no aliases to the walk (`DependencyTypePolicy.isSupported`), so they are refused. This overrides `dependency-graph-alias-nodes` D1, which kept the Alias out of the roots until the rule of each home was known.

**Rejected: a platform alias is a root for a caller whose roles admit it** - no root in `platform/` is listed by roles, so this would be a second rule for roots and would tell such a caller whether the alias exists.

**Rejected: only an explicit admin may name an Alias** - a public alias is a stored resource that the right to read already decides for the nodes, and a caller who may read it may see the Alias as a node, so a root gives them nothing more.

### D2. A refused Alias is told as any other root is
The messages for a refused root stay, with one correction for a type that no user bucket holds: an explicit admin is told that the location does not hold the type of the item (an Alias in a folder of `aliases/public/`, and an Alias, a Model, an Interceptor or a Router in a user bucket, where moving it to another readable bucket would not help), or that the item must be in `public/`, `platform/` or a bucket they may read (an Application or a ToolSet in a bucket they may not read), and any other caller gets `403`. The `400` for a URL of a type that cannot be a root names six types, with the Alias added.

**Rejected: a message of its own for an Alias** - the existing messages are true for the Alias, and a second wording for one type would be one more text to keep in step with the docs.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A URL of a platform Alias as a root, for an explicit admin | `400` (five types) | served: the Alias is node `0` | The request names the roots |
| A URL of a platform Alias as a root, for another caller | `400` (five types) | `403`, whether or not it exists | An Alias is a root by its home |
| A URL of a public Alias as a root | `400` (five types) | served when the caller may read it; `404` when it is missing or Core ignores it | An Alias is a root by its home |
| An Alias in a folder of `aliases/public/` or in a user bucket as a root | `400` (five types) | `400` for an explicit admin (a message about the location) and `403` for another caller | An Alias is a root by its home |
| The `400` for a URL of a type that cannot be a root | names five types | names six types, with the Alias | An invalid request is refused with 400 |

## Effect per request

None: the root flag is read once per root by the parser and by the access policy, and a root that is an Alias is read as any other root is. No pass, copy, Redis call or blob read is added.

## Risks / Trade-offs

- **An admin reads no `user_roles` of the Alias, so an Alias that no caller may call can be named as a root** → an explicit admin is served every root of `platform/` without roles, as for a Model and a Router.
- **A public Alias is shown as a root to a caller who may read its blob and may not call it** → as for a node (`dependency-graph-alias-nodes` D3): the graph shows no more than the blob, and the target is decided on its own.
- **The `403` for a platform Alias tells nothing about whether it exists** → as for every root in `platform/`; the tests ask for an alias that exists and one that does not.

## Migration Plan

None: no stored data, setting or stored shape changes. A request that was a `400` is served.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**Changed**
- `service/dependency/AdminAccessPolicy.java:describeRefusedRoot` and `UserAccessPolicy.java:isUserBucketType`: a root in a user bucket of a type that no user bucket holds is told as a location that does not hold its type.
- `service/dependency/DependencyTypePolicy.java:TRAITS` and the Javadoc of `Traits.isRoot`: the Alias entry is a root.
- `service/dependency/DependencyRequestParser.java:toRoot`: the message names six types.
- `controller/DependencyListController.java`: the class Javadoc and the descriptions of the `400` and `403` responses name the Alias; `docs/open_api_core.yaml` is merged from them by `:openapi-generator:mergeOpenApiSpec`.
- `docs/dependency-list.md`, `docs/error_codes.md` and the Purpose of `openspec/specs/dependency-listing/spec.md`.
- Tests: `DependencyTypePolicyTest`, `DependencyRequestParserTest`, `DependencyAccessPolicyTest`, `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`.

**Relied on unchanged**
- `service/dependency/AdminAccessPolicy.java:isAdminRoot` and `describeRefusedRoot`, and `UserAccessPolicy.java:isRootCandidate` and `selectAllowedRoots`: a root is accepted when its type is a root type, it is supported and, for a caller who is not an admin, readable; a root in `platform/` is not a candidate for such a caller.
- `service/dependency/DependencyTypePolicy.java:isSupported`: a public alias is supported only directly in `aliases/public/`, and no user bucket holds an Alias.
- `service/dependency/DependencyWalker.java:Exploration.examine` and `loadDeployment`: a root is read as any resource; a public alias that Core ignores, a file-only alias and a missing alias are `404`.
- `controller/DependencyListController.java:buildList`: the `403` or `400` for a refused root, by the standing of the caller.
