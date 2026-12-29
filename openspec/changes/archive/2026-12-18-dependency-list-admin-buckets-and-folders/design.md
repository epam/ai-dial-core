## Context

`list-dependencies` walks the references of the selected Applications once, level by level, and answers a graph: the roots, the nodes
reached and the edges that carry the pointers of the references. For each level the walker asks the caller's
access policy which of the new targets may be listed. Reference discovery asks the same policy which locations and types it walks at all
(`isSupported`): anything else is logged as unsupported and gives no node. An explicit admin gets the admin policy, which supports
`public/`, `platform/` and the file configuration and checks nothing else; every other caller gets the user policy, which also supports
user buckets and decides each resource by the right to read from `lookupInitiatorPermissions` (the caller's own bucket, what is shared
with them, the public folder rules; never the combined lookup that adds admin and global-reader standing). A reference to a folder
is classified as a folder descriptor, but `isSupported` refuses every folder, so it is only logged. The spec says that an admin's root in
a user bucket is `400`; this change reverses that for the buckets the admin may read, and adds folders to the answer.

## Decisions

### D1. For a user bucket the admin policy asks the same question as the user policy
An explicit admin keeps the admin treatment of `public/`, `platform/` and the file configuration. A resource in a user bucket (`Users/`
or `Keys/`) goes through the user policy's rule: supported for the types a user bucket holds, listed and accepted as a root when
`lookupInitiatorPermissions` gives `READ`. The admin policy holds a user policy for that and delegates to it; no rule is written twice.
`lookupInitiatorPermissions` gives an admin read access to `public/`, review buckets and public application sources only, and nothing in
another user's bucket, so the admin's reach into user buckets is their own and what is shared with them. The support rule must change
for references as well as roots, or a root in the admin's bucket would be accepted and the files and prompts in that bucket would be
dropped as unsupported.

**Rejected: the admin's own bucket only** - an admin would see less in user buckets than a user does: an Application shared with the
admin, or a shared file that their own Application names, would be refused or dropped.

**Rejected: the combined `lookupPermissions`** - it adds admin and global-reader standing and the grants of a calling key (D4 of the
archived change), so an admin could name any user's bucket and the list would depend on a role and not on the caller's own reach.

**Rejected: a check of the bucket location only** (accept `Users/<admin id>/`) - it would not cover a bucket shared with the admin and
it would repeat the rule of ownership that `AccessService` already holds.

### D2. A folder is a node that the walk does not read, check or authorize
A folder has no body and no existence of its own (it is a prefix of blobs), so the walker makes a node of it as soon as it finds the
reference, without `hasResource`, without a call to the policy's `selectListable` and without queueing it, as it holds no references, and the
edge to it carries the pointers like every edge. Its node therefore comes right after the first resource that names it, even ahead of that
resource's later siblings, and "A resource is one node, in the order reached" says so. The policy only decides, through `isSupported`, whether a folder of that type in that location is
a candidate. `isSupported` today answers `false` for any folder; it answers by the type and the location, as for a resource of that
type, but only in `public/` and in a user bucket: a folder in `platform/` is never a candidate, as there are no folder rules there and a folder URL must
not bypass the roles of a deployment, and the root folder of a bucket is never one, as it has no name for the node. The roots stay as they are: the parser refuses a folder root, and both policies still require a root that is not a folder. A
folder node is a node like another: its `url` ends with `/`, its `type` is the type of its group, its `name` is the last folder and its
`origin` is where it lies. A folder is a resource met, so it counts toward `dependencyList.maxResources` and is kept once in `seen`.

**Rejected: list a folder only when the caller may read it** - the reason for the change is the caller who may not: a non-admin gets
`403` for the folders that application copy and folder sharing must name. The value of the reference is in a body that the caller has
already been allowed to read, and a folder is not probed, so the node confirms nothing about the storage.

**Rejected: a separate `folders` field of the answer** - the answer has one shape (`roots`, `nodes` and `edges`), and a consumer that
follows the edges keeps working. A second list would also need its own order, dedupe and limit rule, and no pointer.

**Rejected: a `folder` flag on the node** - the URL holds it (a trailing `/`), and a flag would repeat it. The `type` is the type of the group, as for a file or a prompt.

### D2a. A folder is named only by a body the caller may read
The body of a resource of `platform/` or of the file configuration is listed by roles (or always), but it is not the caller's to read. A folder
that such a body names would give the caller a value of a body they may not read, so the walker leaves that folder out, with no node, no edge and
no log record, for a caller who is not an explicit admin; the admin gets it, as the admin gate opens those bodies. The question is
`DependencyAccessPolicy.isBodyReadable(listed)`: `true` for the admin policy, and for the user policy `false` for a resource of the configuration.
The other references of that body are decided as before. A folder of a review bucket is no candidate either, and is told by the rule that grants an
admin READ there (`PublicationService.isReviewBucket`), so the two policies agree; the same rule keeps a review root out of the admin's reach (D1).

### D3. `icon_url` keeps listing a file only
`icon_url` is a fixed field for an image. A folder there is not a reference that a consumer needs, and listing it would give a folder
for a value that the platform does not read as one. `classifyIcon` refuses a folder descriptor; `dependencies` and the markers, where
a folder is a declared target (the `resource-dependencies` capability already accepts a folder there), list it.

### D4. The refusal of a root names what is accepted
The `400` for an admin's root outside the accepted places keeps its shape (the index, no submitted value) and says that the root must be
in `public/`, `platform/` or a bucket the caller may read. The admin still gets `400` and not `403` or `404` for a user-bucket root that
they may not read, so nothing depends on whether it exists.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Admin, root in own or shared bucket | `400` | `200` (or `404` if it does not exist) | An explicit admin also walks the user buckets they may read |
| Admin, own-bucket file or prompt that an Application names | unsupported, no node | node with its URL | same |
| Admin, root in another user's unshared bucket | `400`, "must be in public/ or platform/" | `400`, the message names the accepted places | same |
| Admin, root or reference in a review or app bucket | `400` / no node | no change | An explicit admin walks public, platform and the file configuration |
| Folder in `dependencies` or under a marker | logged unsupported, no node | node with the `url` `.../dir/`, and an edge with the pointers | A folder reference is a node that holds nothing |
| Folder the caller may not read | no node | node | same |
| Folder named by a platform Model or an entity of the file configuration, caller not an explicit admin | no node | no node | A folder is named only by a body the caller may read |
| Folder in a review bucket | no node | no node | same as the unsupported places |
| Folder in `icon_url` | no node | no node | same |
| Folder as a root | `400` | `400` | An invalid request is refused with 400 |
| Reference to a folder of an unsupported type or place (a Conversation, `platform/`, a review bucket) | logged, no node | logged, no node | same |

## Effect per request

| | Today | After | Measured by |
|---|---|---|---|
| Admin walk, `public/` and `platform/` only | no permission lookup | no permission lookup | `DependencyWalkerTest` counting policy |
| Admin walk that reaches user-bucket resources | none | one batched `lookupInitiatorPermissions` per level that has user-bucket targets, as the user policy | same |
| Walk with folders | none | no read, no existence check and no permission lookup for a folder | `DependencyWalkerTest` counting `ResourceService` calls |
| Redis / blob round trips for a user walk | unchanged | unchanged | - |

## Risks / Trade-offs

- A caller learns the folder URLs that an Application they may read names. The folders that a platform Model or an entity of the file
  configuration names are not shown to them (D2a). Only the URL string is shown, nothing about the folder is read. A folder in `platform/` is not a
  supported location.
- A bucket whose location contains `publications` is a review bucket for the rule that grants an admin READ, so a folder in the bucket of a user whose
  id contains it is no node, and an admin's root there is `400`. A narrower rule would leave that bucket open to the admin; the fix is in
  `AccessService`, outside this change.
- Consumers that treat every `url` as a resource they can send back as a root now meet folder URLs, which are `400` as a root. The
  trailing `/` tells them apart. This is stated in the spec and in `docs/dependency-list.md`.
- The admin policy now depends on the user policy for one location, so a change to the user-bucket rule moves both. This is the point
  of D1, and the tests of the two policies share the cases.
- A folder that a caller names for a bucket they cannot read is listed with no trace in the log, as it is not examined.

## Migration Plan

None: no setting, no stored record. Nodes and edges are added, none removed. `docs/open_api_core.yaml` is generated by CI.

## Code map

- `controller/DependencyListController.java:buildList` - chooses the policy; builds the admin policy with the initiator-permissions
  function, as `newUserPolicy` does; the `400` message for an admin; the `@ApiResponse` text of the `400`.
- `service/dependency/AdminAccessPolicy.java` - `selectAllowedRoots`, `isSupported`, `selectListable`: delegate a user-bucket resource to the
  user policy; keep public, platform and the file configuration as they are.
- `service/dependency/UserAccessPolicy.java` - `isUserBucketResource` (the `!isFolder` test becomes `!isRootFolder()`), `isRootCandidate` (keeps it),
  `selectListable`, `selectReadable`, `isInStoredBucket`: the rule to reuse for user buckets.
- `service/dependency/DependencyTypePolicy.java:isSupported` and `isSupportedDependency` - the folder test goes; the type and location rules
  decide. `isBound` and `EntityBucketBinding.isAllowed` bind the types to buckets.
- `service/dependency/DependencyWalker.java:Exploration.run`, `readTargets`, `isStored` - a folder is recorded in `references` when it is found, without a
  check, and is never queued or passed to `selectListable`; `toNode` already writes the node of a folder from its descriptor; `checkLimit` counts the
  folder through `seen`.
- `service/dependency/DeploymentEdgeDiscovery.java:classifyDescriptor`, `classifyIcon` - `classifyDescriptor` already carries a folder
  descriptor to `supportsTarget`; `classifyIcon` refuses a folder.
- `service/dependency/ReferenceClassifier.java:classify` - already returns a folder descriptor for a URL with one trailing `/`.
- `security/AccessService.java:lookupInitiatorPermissions` and `getInitiatorAdminAccess` - the initiator's reach; an admin's extra read
  access there is `public/`, review buckets and public application sources.
- `storage/.../ResourceDescriptor.java:getUrl` - writes the trailing `/` of a folder and the encrypted bucket.
- Tests to extend: `DependencyListApiTest` (`testRootInUserBucketIsRefusedForExplicitAdmin` changes), `DependencyListAccessApiTest`,
  `DependencyWalkerTest`, `DependencyAccessPolicyTest`, `DeploymentEdgeDiscoveryTest`, `DependencyTypePolicyTest`.
- `docs/dependency-list.md` lines on the admin policy, the folder rule and the statuses; `docs/error_codes.md` text for the `400`.
