# Design

## Context

The walk reads the stored body of each Deployment it lists, binds it to the entity of its type and follows its references; which types are read, which can be roots and how a short name is found are decided by one table of types. A Router is not in it. It lies only in `platform/` as a Deployment of its own, with `user_roles`, `dependencies`, `icon_url`, a catalog schema, an optional application type schema with properties, and `resource_dependencies`, which for a Router are all delegated links that name the deployments it may reach. Today a reference to a Router, by short name or by URL, is left out of the answer, and a Router named as a root is a `400`. A short name is found among the examined types in the merged configuration, the file configuration and an index of platform blob paths that is kept for four Deployment types and two schema types; asking that index about any other type is an error, not an empty answer. A caller who is not an admin sees a Model, an Application or a ToolSet of the configuration only when its roles admit them, and an Interceptor always. A delegated link names its target by type and name, as `models/platform/<name>`, and does not say whether the target is a stored blob or an entity that only the file configuration defines.

## Decisions

### D1. A Router is a root and a node by its own entry in the table of types
The table gets a Router entry with the root flag on and its content examined, as #2532 D1 chose for the Model, the Interceptor and the ToolSet. The table stays the one place where a reviewer reads what the endpoint accepts, and the messages, the access rules and the short-name lookup follow from it.

**Rejected: a Router is a root and a node by the rule "every examined type"** - the Alias, which is examined later, would become a root without anyone deciding its access rules.

### D2. A Router is a root for an explicit admin only
A Router lies only in `platform/`, so the rules of #2532 apply as they are: an explicit admin names it, anyone else is answered `403` whether or not it exists (D4), and an admin who names one in `public/` is told that the location does not hold its type (D7). No access code changes for roots.

**Rejected: admit a caller to a platform Router root when its `user_roles` admit them** - a second rule for roots beside the rule for dependencies, and a `403` that would depend on whether the Router exists.

### D3. A caller who is not an admin sees a Router when its roles admit them
A Router has `user_roles`, so it joins the types whose roles decide for such a caller: a Router named by an Application, a Model or a ToolSet is listed and followed only when a role of the caller admits it, and a short name that several platform blobs hold admits no caller, as for the other three.

**Rejected: list a Router as an Interceptor is listed** - the roles of a Router would not be asked, and the walk would disclose a Router that the caller may not call.

### D4. The links are followed for a Router only
`resource_dependencies` of a Router holds nothing but delegated links, and the configuration checks the shape of each entry, so a link names a deployment that the Router may reach, with the same meaning for every caller. A stored Router is not checked like that, so the walk follows an entry only when it is a delegated link, and any other entry gives no edge and no record. The pointer is `/resource_dependencies/<i>/target/url`, and the entries are counted with the other declared references before any is classified.

**Rejected: follow `resource_dependencies` of every Deployment** - an Application holds requests for access, with `{current-user}` placeholders, consent and `required`, beside its delegated links; whether those are dependencies, and what a caller who is not the owner may see of them, is another decision and another change.

### D5. The target of a link is found by its type and name, as a short name of that type is
`models/platform/<name>` in a link names a deployment of the configuration, which may be a platform blob or an entity that only the file configuration defines. The walk takes the type and the name from the URL and asks the resolver for that type alone, so the answer is the blob, the entity of the file (a node with `url` null), or nothing, by the same origin rules as for a short name. A URL of another form (not `platform/`, a path below a folder, not a Model, an Application or a Router) is not followed, an alias included: the configuration allows no other link, and a stored Router is not checked as the configuration is.

**Rejected: take the target as the stored resource, as a URL-form reference is** - a link to a Model that only the file defines would find no blob and be dropped, although the link is valid.

**Rejected: look the name up among every examined type** - the type in the URL would be ignored, and a name held by two types, which the configuration does not allow, would hide a valid link.

### D6. A link to an alias is not followed
An alias is not a type of the walk. A link to one is a reference to an unsupported type: no node, no edge, one log record with the reason `unsupported`, the answer `200`. The Alias is the next change, with its places of storage, its two forms of target and its access.

**Rejected: list the alias as a node and read nothing more** - the answer would show that a Router names an alias and hide where it leads, and a leaf of this kind would have to be taken back when the Alias gets its own rules.

**Rejected: make the Alias a full type in this change** - two places of storage, two forms of target and its own roles and root rules are a second subject.

### D7. The platform blobs of Routers are indexed by short name
The index of platform blob paths gets the Router among its types. Without it the resolver asks for the paths of a type that has none and fails, so the first request that resolves any short name would end in `500`; a Router that exists only as a blob would be of unknown origin and not followed. The rebuild, a write and a delete treat the Router as the other indexed types: nothing else changes.

**Rejected: leave the Router out of the index and resolve it only by URL** - an Application that names a Router by short name would find nothing.

**Rejected: make the resolver tolerate a type without paths** - the index fails on purpose, so that a type without paths cannot silently resolve to nothing.

### D8. A Router reads its application type schema and properties as an Application does
Both classes have the same two fields, with no common type. The discovery reads the pair from either class and feeds it to the code that finds the markers, so the schema, the markers and the pointers are as for an Application.

**Rejected: a common supertype for the two classes** - it changes the classes of the `config` module and their binding for one reader.

### D9. The `400` for a type that cannot be a root names five types
The message of the parser says that the item must be an Application, a Model, an Interceptor, a Router or a ToolSet, and holds no submitted value. #2532 D5 chose to name the types, because the message is the one place a client reads what a root may be.

**Rejected: say "a Deployment"** - the word does not say that an Alias, which is a Deployment, is refused.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| A Router that a Deployment names, by short name or by URL | no node, no edge | a node of `type` `router`, with the edges of its references | The walk follows Deployments and stops at the other types |
| A Router as a root, explicit admin | `400` | `200` | The request names the roots |
| A Router as a root, any other caller | `400` | `403`, whether or not it exists | A root is authorized before it is looked up |
| A Router in `public/` as a root | `400` (`must be an Application, ...`) | explicit admin: `400` with the message of the location; another caller: `403` | A root in a location that does not hold its type is refused |
| The text of the `400` for a type that cannot be a root | `... an Interceptor or a ToolSet` | `... an Interceptor, a Router or a ToolSet` | An invalid request is refused with 400 |
| `application_type_schema_id` and the markers of `application_properties` of a Router | not read | read, with the pointers of an Application | References come from fixed fields and schema markers |
| `resource_dependencies` of a Router | not read | an edge to each Model, Application or Router that a link names, pointer `/resource_dependencies/<i>/target/url`; an alias is not followed | A delegated link of a Router names a deployment by its type and name |
| A link to a Model that only the file configuration defines | not applicable | a node with `url` null and `origin` `file` | A delegated link of a Router names a deployment by its type and name |
| An entry of `resource_dependencies` of a stored Router whose `delegate` is not true | not applicable | no edge and no record | An entry of a Router that is not a delegated link is not a reference |
| The entries of `resource_dependencies` of a Router | not counted | counted with the other declared references before any is classified | The links of a Router are counted before they are classified |
| A Router for a caller who is not an admin | not listed | listed when its `user_roles` admit the caller | A caller sees the deployments their roles allow and the interceptors |
| The values of `type` of a node | nine | ten, with `router` | A node holds its id, type, url, name and origin |
| A platform blob of a Router found by its short name | not looked up | looked up like a Model | A short name is resolved against one configuration pair |

## Effect per request

None per request: a Router is read once as any Deployment is, and a short name is one more lookup in a map. The index of platform blob paths now also covers Routers. A rebuild fills it from the blobs it reads already, and a publication that changes a Router leaves its paths to be listed once by the first reader, as for the four types indexed today, so the cost is one listing of `platform/routers/` after such a publication, not one for each request. It is not measured: the folder holds the Routers of one installation.

## Risks / Trade-offs

- **An answer can grow: an Application that names a Router now lists it, what it links and what those link** → the limits `maxResources` and `maxReferences` count the new nodes and references as any others, and the endpoint is `x-preview`.
- **An edge shows a declared link, not a grant in effect: a decision Router ignores a link to a Router** → the edge says that one resource names another, as for every edge.
- **A link to an alias is left out, so a Router that reaches models through an alias looks smaller than it is (D6)** → one log record with the reason `unsupported`, a line in the docs, and the Alias is the next change.
- **A writer of the blob paths that misses Routers would make a platform Router of unknown origin** → tests of the rebuild, of a write and of a delete over a Router, and of a short name that names a Router.
- **An admin sees every target of a link, and another caller sees the Router and only the targets their roles admit** → each target is decided on its own, as any dependency, so a hidden Model is not disclosed by the Router that links it.

## Migration Plan

None: no stored data, setting or stored shape changes. It is a release of an `x-preview` endpoint that accepts one more root and lists one more type.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**Changed**
- `service/dependency/DependencyTypePolicy.java:TRAITS` and `ROUTER_ENTITY`, the comment of `Traits.isRoot`: the Router is a root, examined, with `Config::getRouters`.
- `service/dependency/DependencyRequestParser.java:toRoot`: the message that names five types.
- `service/dependency/ShortNameResolver.java:resolve`: a lookup among one type, with `resolveAmong`.
- `service/dependency/DeploymentEdgeDiscovery.java:discover`: the application type schema and properties of a Router, and one edge for each entry of `resource_dependencies` with the pointer `/resource_dependencies/<i>/target/url`; a target is classified by `ReferenceClassifier.classify`, by the type and name in the URL through the resolver when it is a Model, an Application or a Router in `platform/` with no folder in its path, and otherwise as unsupported.
- `service/dependency/DependencyWalker.java:Exploration.listTargets` and `countEntries`: the entries of `resource_dependencies` of a Router are counted before the discovery.
- `service/dependency/UserAccessPolicy.java:ROLE_CHECKED_TYPES`, `isAdmittedConfigurationEntity`: the Router is role-checked.
- `config/PlatformBlobPaths.java:INDEXED_TYPES` and the comment of `shortNameKey`: the Router is indexed.
- `controller/DependencyListController.java` and its OpenAPI texts, `docs/dependency-list.md`, `docs/error_codes.md`, the same texts in `docs/open_api_core.yaml`, which the merger keeps over the annotation, and the Purpose of `openspec/specs/dependency-listing/spec.md`.
- Tests: `DependencyTypePolicyTest`, `DependencyRequestParserTest`, `ShortNameResolverTest`, `DeploymentEdgeDiscoveryTest`, `PlatformBlobPathsTest`, `DependencyAccessPolicyTest`, `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`.

**Relied on unchanged**
- `security/EntityBucketBinding.java:ALLOWED_BUCKETS`: `routers` lie in `platform` only, so `DependencyTypePolicy.isBound` refuses a Router elsewhere.
- `service/dependency/AdminAccessPolicy.java:selectAllowedRoots`, `describeRefusedRoot`, and `service/dependency/UserAccessPolicy.java:selectAllowedRoots`, `isRootCandidate`: the rules of #2532 for a root that lies in `platform/`.
- `service/ResourceDependencyValidator.java:findRouterError`, `checkLinkTarget`: a Router in the configuration holds delegated links only, with a target of the form `<models|applications|routers|aliases>/platform/<name>` or `aliases/public/<name>`; a stored Router is not checked so, which is why the walk follows only an entry whose `delegate` is true.
- `config/ConfigPostProcessor.java:processRouters`: a Router that is invalid or a duplicate is skipped, which `ShortNameResolver` already reads as skipped.
- `config/MergedConfigStore.java:indexPlatformBlob`, `deriveForPublication`: the rebuild and a publication handle every indexed type alike.
- `service/dependency/DependencyWalker.java:Exploration.loadDeployment`, `bindStored`, and `service/dependency/FileConfigEntities.java:findDeployment`: a Router is read and bound as any Deployment of its type.
