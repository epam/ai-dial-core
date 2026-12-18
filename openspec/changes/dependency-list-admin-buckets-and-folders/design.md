# Design

## Context

The controller picks one of two access policies by the caller. An explicit admin gets the admin policy, which accepts
`public/`, `platform/` and the file configuration and calls everything else unsupported. Any other caller gets the user
policy, which checks the right to read through one batched `lookupInitiatorPermissions` per level of the walk. The
controller refuses a root the policy does not allow: `400` with "must be in public/ or platform/" for an admin, `403`
for anyone else. Discovery classifies every reference of an examined Deployment. A folder value parses as a folder
descriptor, the type rules call it unsupported, and the walk logs it and moves on. The answer lists the examined
resources in the order the walk read them, then the edges between them.

```mermaid
sequenceDiagram
    participant C as Controller
    participant A as Admin policy
    participant U as User policy
    participant W as Walker
    C->>A: may the admin name these roots
    A->>U: roots in user buckets
    U-->>A: the ones the admin may read
    C->>W: walk the allowed roots
    W->>A: which targets of this level may be listed
    A->>U: targets in user buckets
    W->>W: keep folders apart, never read them
    W-->>C: resource nodes, then folder nodes, and edges
```

## Decisions

### D1. The admin policy hands user-bucket resources to the user policy
`AdminAccessPolicy` holds a `UserAccessPolicy` built for the same caller. For a root or a target in a user bucket it
returns what the user policy answers. For anything else it answers as today. This is the owner's rule as code: in a
user bucket, an admin has the non-admin's rule, so the non-admin's code decides. The controller builds the user policy
the same way for both callers, so the two can't drift apart.
**Rejected: one policy class with an `isAdmin` flag** - the two rule sets would mix in every method, and today's tests
of each policy would have to be split again.
**Rejected: ask `lookupInitiatorPermissions` for every admin target** - for an admin it adds read on all of `public/`
and on every review copy, and it costs a lookup for walks that never leave `public/` and `platform/`.

### D2. A review bucket stays unsupported for an admin
For an admin, `lookupInitiatorPermissions` grants read on every review copy (`getInitiatorAdminAccess`), so handing a
review bucket to the user policy would let admin standing widen the list, which the owner ruled out. The admin's user
buckets are therefore the user policy's buckets minus review buckets (`PublicationService.isReviewBucket`). A review
copy is a `400` as a root and is unsupported as a target, as today.
**Rejected: allow the admin's own review copies only** - it needs a rule of its own for a case neither consumer
workflow uses.

### D3. An admin's refused root is `403` in a user bucket and `400` elsewhere
In a user bucket the admin gets the non-admin's answer: `403`, the same whether the root exists or not, so an admin
can't probe another user's bucket. A root in an unsupported location is still a `400` that names the index. Its
message now reads "must be in public/, platform/ or a user bucket". The controller tells the two apart by
`policy.isSupported(root)`.
**Rejected: `400` for every refused admin root** - "wrong location" would be false for a supported location, and it
would differ from the non-admin's answer for the same bucket.

### D4. A folder is a node of type `folder`, joined by ordinary edges
A folder gets the node fields a resource has (`id`, `type` `folder`, `url`, `name`, `origin`). Each resource that names
it gets an edge with the pointers. The graph keeps one id space and one kind of edge, so the consumer finds folders by
`type` and follows `edges` to them the same way as to any node. The `url` tells a Files folder from a Prompts folder.
**Rejected: a separate `folders` list** - an edge would need a second id space, or folders a second edge list, and the
consumer would have to merge the two.
**Rejected: the folder's own type (`file`) with a URL ending in `/`** - a client would have to parse the URL to tell a
folder from a file, and every existing `type == "file"` check would start to match folders.

### D5. A folder is reported without a right, a read or an existence check
The owner decided that the caller's right on the folder doesn't matter. Checking that the folder exists would make the
answer depend on what a folder the caller may not read holds, and it would cost a storage listing per folder. Expanding
a folder would make the walk unbounded. A folder is reported as written, deduplicated by its descriptor.
**Rejected: check existence only for folders the caller may read** - one node type with two meanings, depending on the
caller.

### D6. Only a body the caller may read reports its folders
A folder URL is a value of the body that names it, and a value of a body the caller may not read must not reach the
answer. An admin may read every resource they list. A non-admin may read a listed resource in `public/`, their own
bucket or a shared bucket. They may not read a `platform/` or file-configuration entity they see by roles, or an
Interceptor: `GET` on those is admin-only, and the deployment view does not show `dependencies`. The policy answers a
third question, `isBodyReadable(listed)`: `true` for the admin policy; for the user policy, `true` only outside the
configuration.
**Rejected: report folders from every node** - it shows a non-admin values from platform bodies.
**Rejected: report what the deployment view shows, field by field** - it ties the walk to the view code, and the
consumer's roots are the caller's own Applications anyway.

### D7. Folders come from `dependencies` and markers only
These are the values the consumer's schema walk reads today: `dial:file` / `dial:resource` markers, plus `dependencies`,
which the walk already classifies the same way. An `icon_url` that names a folder stays unsupported, because an icon is
a file.
**Rejected: `function.source_folder`** - the walk does not examine it, and it holds the code of the Application, not a
reference that the consumer workflows walk.
**Rejected: `resource_dependencies`** - its targets are consent-governed and often `{current-user}` placeholders, which
name no concrete folder. The per-request key grants that access, so sharing isn't needed for it.

### D8. A folder is reported when it holds Applications, ToolSets, Files or Prompts, in `public/` or a user bucket
These are the bucket types the walk lists as resources. A Skill is itself stored as a folder, so a Skills folder URL
can't be told apart from a Skill. A `platform/` folder holds configuration entities, which nobody shares or copies. Any
other folder stays unsupported and is logged as today.
**Rejected: every folder that parses** - it would report Skills folders that may be Skills, and folders of types the
walk never follows.

### D9. Folder nodes follow every resource node, ordered by `url`
The resource nodes keep the ids and order they have without folders, so a client that ignores folders sees the same
ids as today. The walk never reads a folder, so a folder has no place in the order the walk reads resources. Ordering
by `url`, as text, makes the folder order independent of the order in which discovery finds references, which is the
rule the edges and pointers already follow.
**Rejected: breadth-first order of reach** - every resource reached after the first folder would get a new id, and the
order would depend on the discovery order inside a body.
**Rejected: the order of the first reference** - it depends on the discovery order, which the spec keeps out of every
other ordering rule.

### D10. A folder does not count against `maxResources`, and its references count as before
Counting folders would turn some answers that are `200` today into a `400`. A folder costs no storage call. The answer
stays bounded: a folder node needs at least one reference, and `maxReferences` already counts every reference,
including the folder references it logs as unsupported today.
**Rejected: count folders as resources** - it breaks walks that pass today and protects nothing.

### D11. A folder produces no log record, reported or not
A reported folder is a reference that was followed. A folder that D6 holds back is a valid reference too, not a
problem for the operator to fix, and logging it would add one WARN per user call. Unsupported folders (D7, D8) keep
their `unsupported` record.
**Rejected: keep the `unsupported` record for a folder held back by D6** - it tells the operator about a reference
that has nothing wrong with it.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Admin root in their own or a shared bucket | `400` | `200` | An explicit admin walks public, platform and the file configuration |
| Admin root in another user's unshared bucket | `400` | `403`, whether or not it exists | A root is authorized before it is looked up |
| Admin root in their own bucket that does not exist | `400` | `404` | A root is authorized before it is looked up |
| Admin `400` message for an unsupported root | "must be in public/ or platform/" | "must be in public/, platform/ or a user bucket" | An explicit admin walks public, platform and the file configuration |
| Admin reference to a readable user-bucket resource | no element, `unsupported` record | listed | An explicit admin walks public, platform and the file configuration |
| Admin reference to an unreadable user-bucket resource | `unsupported` record, not counted | no element, no record, counted against `maxResources` | An explicit admin walks public, platform and the file configuration |
| Folder in `dependencies` or a marker, in a readable body | `unsupported` record | `folder` node and edge, no record | A folder that a reference names is a folder node |
| The same folder, named by a platform entity for a non-admin | `unsupported` record | nothing, no record | A folder is reported only from a body the caller may read |
| Node types | nine | plus `folder` | A node holds its id, type, url, name and origin |
| Node order | roots, then breadth first | the same for resources, then folders by `url` | A resource is one node, in the order reached |

## Effect per request

| What | Today | After | How it is measured |
|---|---|---|---|
| Storage calls for a folder | none (unsupported) | none | `DependencyWalkerTest` with a mocked `ResourceService`: no call names a folder |
| Permission lookups, admin | none | one batched `lookupInitiatorPermissions` for user-bucket roots, and one per level that holds user-bucket targets; none for a walk without them | `DependencyWalkerTest` and `DependencyAccessPolicyTest` with a counting lookup |
| Permission lookups, non-admin | one per level | unchanged; no folder is in them | the same counting lookup |
| Answer size | resources and edges | plus one node per distinct folder and one edge per naming resource, bounded by `maxReferences` | `DependencyListLimitApiTest` |

## Risks / Trade-offs

- [A client that switches on `type` without a default fails on `folder`] → the endpoint is `x-preview`, the consumer
  asked for folders, and `docs/dependency-list.md` documents the new type.
- [An admin walk that reaches many user-bucket references can now hit `maxResources`] → it counts them as a
  non-admin's walk already does. The default is 1000.
- [A reported folder URL shows a bucket the caller may not open] → it is the encrypted form, and it is already in a
  body the caller may read (D6). Core adds nothing to it, not even whether the folder exists (D5).
- [The admin's walk now reads the shared-with-me records] → only when a root or a target lies in a user bucket.

## Migration Plan

None. No stored record or setting changes. An `x-preview` client that does not expect `folder` nodes can drop them by
`type`.

## Code map

- `controller/DependencyListController.java:buildList` - picks the policy and refuses roots. After: `new
  AdminAccessPolicy(newUserPolicy())`, and for an admin `400` only when `!policy.isSupported(root)`, otherwise `403`
  (D3). `controller/DependencyListController.java:handle` - the OpenAPI `400` and `403` descriptions; the merge keeps
  the old text, so `docs/open_api_core.yaml` takes the same text in the same commit.
- `service/dependency/DependencyAccessPolicy.java` - add `isBodyReadable` (D6).
- `service/dependency/AdminAccessPolicy.java:selectAllowedRoots`, `isSupported`, `selectListable` - split user-bucket,
  non-review resources out to the user policy (D1, D2).
- `service/dependency/UserAccessPolicy.java:isUserBucketResource`, `isUserBucket`, `isConfiguration`, `selectReadable` - reused
  through the policy, not copied; the first two are package-visible for `AdminAccessPolicy` and `DependencyTypePolicy`. `isBodyReadable` is
  `!isConfiguration(listed)`.
- `service/dependency/DependencyTypePolicy.java:isSupported` - folders stay unsupported there. `isReportedFolder` is the check of
  D8, and `FOLDER` the type name `folder`.
- `service/dependency/DeploymentEdgeDiscovery.java:classifyValue`, `classifyDescriptor` - a reportable folder becomes a
  candidate edge. `classifyIcon` must keep a folder unsupported, because it calls `classifyDescriptor` for any
  `files/` URL (D7).
- `service/dependency/DependencyWalker.java:Exploration.listTargets`, `run`, `buildAnswer`, `toNode` - folders stay out
  of `seen` and the levels (D10), are kept per source only when `policy.isBodyReadable` (D6), and become nodes after the
  resources, sorted by `url` (D9). For the root folder of a bucket, `toNode` writes `name` as `""`.
- `service/dependency/DependencyNode.java`, `DependencyGraphResponse.java` - Javadoc of the type list and the order.
- `service/dependency/DependencyResourceNames.java:resolveOrigin` - already answers `public` / `private` for a folder.
- `service/dependency/ReferenceClassifier.java:classify` and `util/ResourceDescriptorFactory.java:fromAnyUrl` - a
  folder value (one trailing `/`) already parses, with the bucket decrypted.
- `service/PublicationService.java:isReviewBucket` - D2.
- `security/AccessService.java:lookupInitiatorPermissions`, `getInitiatorAdminAccess`, `adminResourcesAccess` - why D2
  is needed.
- Tests that change: `DependencyListApiTest:testRootInUserBucketIsRefusedForExplicitAdmin` (now `403`),
  `DependencyListApiTest:testRefusedRootIsReportedWithItsIndexInTheRequestWhateverTheDuplicatesBeforeIt` (needs a
  review-bucket root), `DependencyAccessPolicyTest:testUserBucketAndOtherLocationsAreNotSupported`, and the
  `new AdminAccessPolicy()` calls in `DependencyWalkerTest`, `DeploymentEdgeDiscoveryTest`,
  `PlatformBlobReachedByUrlWalkTest` and `DependencyAccessPolicyTest`.
- Docs: `docs/dependency-list.md` ("Who sees what", "Answer", "What the list follows", "Statuses") and
  `docs/error_codes.md` (the `400` and `403` lines).
