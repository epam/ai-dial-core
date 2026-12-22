# Design

## Context

The walk lists the types of one table, and the table decides which are read for references, which are roots and how a short name is found. An Alias is not in it: a reference to one gives no node, and a link of a Router to one is logged as `unsupported` on every request. An Alias is a Deployment of its own that forwards calls to one target and grants them; of the fields of a Deployment only the display fields apply to it, the target comes from `target.path`, and a target is never another alias. It has two homes. A platform alias is a blob of `platform/` or an entity of the file configuration, so the merged configuration holds it, its name is in the one namespace of deployments, and its `user_roles` decide who may call it. A public alias is a stored resource directly in `aliases/public/` that the merged configuration does not hold: the alias service reads it from the storage by its URL, and a body in a folder below is no alias. The target path has two forms, the name of a deployment of the configuration (`models/<name>`) and the URL of a stored Application or ToolSet.

## Decisions

### D1. An Alias is a node and not a root
The table gets an Alias entry with its content examined and the root flag off, so a URL of an alias as a root is still a `400` that names the five types. A root would need an access rule for each home, and the two homes are decided differently (D2, D3).

**Rejected: an Alias is also a root** - a platform alias would follow the rule of a Model and a Router, and a public alias would need one more, by the right to read; that is a change of its own.

### D2. A platform alias is listed by its own roles
For a caller who is not an admin a platform alias is listed when its `user_roles` admit the caller, as a Model, a Router and a ToolSet are, and an alias without roles is admitted. The roles of its target are not looked at here: the target is decided on its own, as every dependency is.

**Rejected: admit an alias by the roles of its target when it has none** - the walk would have to find and judge the target before it can say whether the alias is listed, and the target is decided again one level down.

### D3. A public alias is listed by the right to read
A public alias is a stored resource, so a caller who is not an admin sees it when they may read it, whatever its `userRoles`, as #2532 D3 decided for a public ToolSet. The graph shows no more than the stored body does for a caller who may read it. A public alias is the one that Core serves: a body that breaks the rules of a stored alias, such as a target that is a router, is ignored at run time, so the walk reads it through the same parser and lists no alias for it.

**Rejected: list a public alias by its `userRoles`** - a second rule for a stored resource, and its body would have to be read before the decision.

### D4. The target is found by type and name, or as a URL
A path `<models|applications|toolsets|routers>/<name>` names a deployment of the configuration, which is a stored blob or an entity that only the file configuration defines, so the walk asks the resolver for that type and name, as it does for the link of a Router (the Router change, D5); a file-only target is a node with `url` null. A path `<applications|toolsets>/<bucket>/<path>` names a stored resource and is classified as any URL. A path of another form, or one that names nothing, is not followed. The two helpers that already read an alias, `AliasTargets.parse` and `AliasTargets.isResourcePath`, are reused.

**Rejected: take the target as the stored blob that its URL would name** - a Model that only the file defines has no blob, and the edge would be lost.

**Rejected: look the name up among every examined type** - the type of the path would be ignored, and a name held by two types, which the configuration does not allow, would hide a valid target.

### D5. A Router's link to an alias is found by the home of the alias
`aliases/platform/<name>` is found by name, as the other targets of a link are, so an alias that only the file defines is found too. `aliases/public/<name>` is a stored resource and is classified as a URL. This replaces the Router change D6, which left an alias link out.

**Rejected: take both as URLs** - an alias that only the file configuration defines, or one whose name is held by a blob in a folder, would not be found.

### D6. Only `target.path` and `icon_url` of an Alias are references
The fields of a Deployment other than the display fields do not apply to an alias, and a stored alias rejects them on write. The configuration does not, so an alias of the file could carry an `interceptors` or a `dependencies` that nothing at run time follows; the walk does not read them, so the graph does not show a reach that does not exist.

**Rejected: read every field of a Deployment** - one code path for every Deployment, at the price of edges that the run time never takes.

### D7. The platform blobs of aliases are indexed by short name
The index of platform blob paths gets the Alias among its types, as the Router change D7 did for the Router: without it the resolver asks for a type that has no paths and fails, and a platform alias that exists only as a blob would be of unknown origin and not followed. A public alias is not in the index, because it is not in the merged configuration.

**Rejected: leave the Alias out of the index and reach it by URL only** - an Application that names a platform alias by its short name would find nothing.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| An Alias that a Deployment names, by short name (platform) or by URL | no node, no edge | a node of `type` `alias` with the edge `/target/path` | The walk follows Deployments and stops at the other types |
| The target of an alias, `models/<name>` or a resource URL | not read | found by type and name, or as a URL | An Alias is followed to its target |
| A link of a Router to `aliases/platform/<name>` | not followed, `unsupported` at WARN | found by name | A delegated link of a Router names a deployment by its type and name |
| A link of a Router to `aliases/public/<name>` | not followed, `unsupported` at WARN | found as a stored resource | A delegated link of a Router names a deployment by its type and name |
| A platform alias for a caller who is not an admin | not listed | listed when its `user_roles` admit the caller | A platform Alias and a public Alias are reached and seen differently |
| A public alias for a caller who is not an admin | not listed | listed when the caller may read it, whatever its `userRoles` | A platform Alias and a public Alias are reached and seen differently |
| A short name that a public alias would hold | no element | no element, as the merged configuration does not hold it | A platform Alias and a public Alias are reached and seen differently |
| An Alias URL as a root | `400` (five types) | `400` (five types) | An invalid request is refused with 400 |
| The values of `type` of a node | ten | eleven, with `alias` | A node holds its id, type, url, name and origin |
| The pointer of the edge of an alias | not applicable | `/target/path` | A pointer addresses the entity in its normalized form |

## Effect per request

None per request: an Alias is read once as any Deployment is, and a short name is one more lookup in a map. The index of platform blob paths now also covers aliases. A rebuild fills it from the blobs it reads already, and a publication that changes an alias leaves its paths to be listed once by the first reader, as for the other indexed types, so the cost is one listing of `platform/aliases/` after such a publication. It is not measured: the folder holds the aliases of one installation.

## Risks / Trade-offs

- **An answer can grow: a Deployment that names an alias now lists it and its target, and what the target links** → the limits `maxResources` and `maxReferences` count the new nodes and references as any others, and the endpoint is `x-preview`.
- **A public alias is shown to a caller who may read its blob and may not call it (D3)** → the graph shows no more than the blob itself, and the target is decided on its own.
- **A platform alias without roles is listed for a caller who the roles of its target would not admit (D2)** → the target is not listed for that caller, so the graph does not disclose it.
- **A writer of the blob paths that misses aliases would make a platform alias of unknown origin** → tests of the rebuild, of a write and of a delete over an alias, as for the Router.
- **The right to read `aliases/public/<name>` is asked of the lookup that serves the other public resources** → an API test of a caller who reads it; a body in a folder below is not an alias and is not followed.

## Migration Plan

None: no stored data, setting or stored shape changes. It is a release of an `x-preview` endpoint that lists one more type.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**Changed**
- `service/dependency/DependencyWalker.java:Exploration.loadDeployment`: a public alias is bound by `StoredAliases.parse`, as `AliasService` does, and one that Core ignores is not found; a platform alias is bound like any entity of the configuration, which accepts a target in a user bucket that a stored alias may not have.
- `service/dependency/DependencyTypePolicy.java:TRAITS`, `ALIAS_ENTITY` and `isSupported`: the Alias is examined, not a root, with `Config::getAliases`, and a public alias is supported only directly in `aliases/public/` (`AliasService.isStoredAliasLocation`).
- `service/dependency/DeploymentEdgeDiscovery.java:discover`: an Alias gives the edges of its `target.path` and `icon_url` only; `classifyAliasTarget` uses `AliasTargets.parse` with `ShortNameResolver.resolve(type, name)` and `AliasTargets.isResourcePath` with `ReferenceClassifier.classify`; `classifyLinkTarget` finds `aliases/platform/<name>` by name and takes `aliases/public/<name>` as a URL.
- `service/dependency/UserAccessPolicy.java:ROLE_CHECKED_TYPES`: the Alias is role-checked; a public alias is a stored resource and is decided by `selectReadable` as it is.
- `config/PlatformBlobPaths.java:INDEXED_TYPES` and the comment of `shortNameKey`: the Alias is indexed.
- `docs/dependency-list.md` and the Purpose of `openspec/specs/dependency-listing/spec.md`.
- Tests: `DependencyTypePolicyTest`, `DependencyAccessPolicyTest`, `DeploymentEdgeDiscoveryTest`, `ShortNameResolverTest`, `PlatformBlobPathsTest`, `ConfigStatePublicationTest`, `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`.

**Relied on unchanged**
- `config/PlatformEntityLocationStrategy.java`: an Alias lives in the platform bucket of the configuration, and `security/EntityBucketBinding.java:ALLOWED_BUCKETS` allows it in `public/` and `platform/`, so `DependencyTypePolicy.isBound` accepts a public alias as a stored resource.
- `alias/AliasService.java:isStoredAliasLocation` and `alias/AliasTargets.java:validateFields`: where a public alias lies, and that a target never starts with `aliases/`, so aliases do not chain.
- `service/dependency/ShortNameResolver.java:resolve`, `DependencyWalker.java:Exploration.loadDeployment` and `bindStored`: an alias is found and read as any Deployment of its type.
- `service/dependency/AdminAccessPolicy.java` and `UserAccessPolicy.java:selectAllowedRoots`: the refusal of a root that is not of a root type.
