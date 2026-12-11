# Design

## Context

Core walks the references of the selected Applications once, breadth first, for all roots together. For each resource it examines, discovery finds every reference together with the JSON Pointer of the place that holds it, and classifies it as a resource to follow or as something not followed. The walk then throws the pointers away: it keeps a set of target resources per resource, and one pointer per target for a log line. When the walk ends, Core cuts that shared structure into one flat list per root, which repeats every resource that two roots share. An access policy decides which targets the caller may see, so a resource the caller may not see is never read and never enters the structure. The change returns the shared structure itself, with the pointers it already has, instead of the per-root cut.

## Decisions

### D1. The graph replaces the flat list on the same path
The endpoint is `x-preview` and nothing in this repository reads the answer except its tests, so the old fields are removed and the new ones take their place on `POST /v1/ops/resource/list-dependencies`.

**Rejected: both shapes in one response** - the answer grows, and the spec carries two models of the same data that must agree.

**Rejected: a flag or a second path for the graph** - two code paths and two specs for one fact, and the flat list would outlive its reason.

### D2. One graph for all roots; what a root reaches is derived from the edges
The walk already holds one structure for all roots, so the answer is that structure: each resource once, each relation once. A client that wants "what does this root need" follows edges from its node.

**Rejected: one graph per root** - it brings back the repeated resources that the change removes.

**Rejected: the graph plus the per-root lists** - the second copy is what the graph replaces, and it must be kept in step.

### D3. A node id is its position in `nodes`
`id` is an integer counted from 0, equal to the index, and meaningful in one answer only. File-configuration entities have no URL, so an edge cannot name its ends by URL.

**Rejected: the URL as identity, with a made-up key for a file entity** - a second identity scheme that a client must parse.

**Rejected: an index with no `id` field** - the node would not say what an edge points at when a client reads it alone.

**Rejected: a string id such as `n0`** - no gain over an integer, and it suggests a stable name.

### D4. A root is a node, and `roots` holds ids
A root that another root needs is one node, so an edge can end in a root without a second place to look. `roots` keeps the request order.

**Rejected: `nodes` without the roots** - an edge would end in `roots` or in `nodes` depending on the target.

### D5. Every node holds `type`, `url`, `name` and `origin`; a user bucket is `private`
A reader of an edge needs to know what each end is without parsing a URL, and a file-configuration entity has no URL to parse. `origin` of a resource in a user bucket is `private`, the word the log already uses, because the list never discloses whose bucket it is.

**Rejected: `url` alone for a stored resource, as today** - the answer then has two node shapes, and the example the change is built on has one.

**Rejected: `null` or no `origin` for a user bucket** - a client could not tell a user's resource from a file entity by origin.

### D6. An edge exists only between two nodes; what is not followed stays in the log
A missing, external, unresolved, unsupported or unreadable reference produces no node, no edge and no status, exactly as it produces no list item today. A status would confirm that something exists, which the archived design refused for an unreadable target.

**Rejected: a `warnings` list or a `status` on an edge** - a new observable that needs its own disclosure rule; the log keeps the finding.

### D7. One edge per ordered pair of nodes, with every pointer
When one resource names another in several places, the edge lists them all, so no reference is lost and a pair is never repeated. Today the walk keeps the first pointer only, for its log.

**Rejected: one edge per reference** - a client would group them to learn the relations.

**Rejected: the first pointer only** - it hides references; the brief asks for all of them.

### D8. A reference to itself is an edge from a node to itself
The old list left the root out of its own list because a list of "what X needs" that holds X is odd. An edge has no such problem, and dropping it would report a reference that the stored body has as absent.

**Rejected: dropping the self edge** - the graph would no longer say what the body says.

### D9. Edges are ordered by `from`, then `to`; pointers are ordered as text
The order must not depend on the order in which discovery happens to find references, which changes whenever a field is added. Pointers are compared as strings, so `/dependencies/10` precedes `/dependencies/2`. That is the cost of a rule a client can state in one line. The example file used to propose this shape lists the edges of node 1 as `5` then `3`; that is not an order any rule gives, so the spec follows the rule and the example is not the contract.

**Rejected: the order in which discovery finds references** - it is a fact about the code, and the order of the fixed fields is not part of the contract.

**Rejected: numeric order of array indices** - it needs a comparator that every client would have to copy.

### D10. The answer carries exact RFC 6901 pointers; only the log keeps the `{U+000A}` form
The pointer that discovery produces already writes a control character in a property name as `{U+000A}`, so that a log line never splits. That form cannot be resolved by a client, and a property literally named `{U+000A}` would look the same. Discovery keeps the exact pointer, and the log record renders it when it is written. JSON escapes the character in the answer like any string.

**Rejected: the log form in the answer** - not RFC 6901, and ambiguous.

**Rejected: leaving out pointers into marked properties** - a marked value is the main way a reference hides, and it is what a client most needs located.

### D11. The graph is built from what the walk already holds
The walk keeps, for each examined resource, a map from target to the pointers that name it, instead of a set of targets. The nodes are the examined resources in the order the walk reached them, and an edge is kept when its target is itself an examined resource. No resource is read again, and the per-root pass over the structure is deleted.

**Rejected: re-reading each resource to find pointers** - an extra read per resource for data discovery already had.

### D12. An edge shows which resource named another, to every caller who may see both ends
The archived design said the answer holds no references between resources, so a user learns that a platform Model carries an Interceptor but not which Model. An edge now says which. The rule that decides what a caller sees is unchanged and applies to the nodes, so an edge never ends in or starts from a resource the caller may not see.

**Rejected: edges for an explicit admin only** - two answer shapes by caller, and the walk cost is the same.

**Rejected: hiding an edge that starts in a platform deployment** - it removes most edges of a non-admin's answer, and the nodes already tell the user the Model and the Interceptor are used.

### D13. The number of pointers is not capped
The limit counts distinct resources, not references. The pointers of one edge grow with the stored body, which Core already reads and binds in full. No new bound is added in this change, because a cap that drops pointers would contradict D7, and a setting is a larger decision than this change. The risk is recorded and measured (tasks), and a cap is a follow-up if the measurement asks for one.

**Rejected: a cap on pointers per edge** - it hides references without saying so.

**Rejected: a new setting for the size of the answer** - the archived design rejected a cap on the answer because the other limits bounded it; this change is what moves that, so the decision belongs in a review of the measurement.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Shape of the answer | `resources[]` with `url` and `dependencies[]` per root | `roots`, `nodes`, `edges` | The answer is a graph of roots, nodes and edges |
| A resource two roots reach | Listed in each root's list | One node | A resource is one node, in the order reached |
| Fields of a resource | `url` alone, or `url` null with `type`, `name`, `origin` | Every node: `id`, `type`, `url`, `name`, `origin` | A node holds its id, type, url, name and origin |
| `origin` | `file` only, for a node without a URL | `public`, `platform`, `file`, `private` on every node | origin tells where a resource is kept and never whose it is |
| References between resources | Not in the answer | An edge with all pointers | An edge records every place where a resource names another |
| JSON Pointers | In the log only | In the answer, as exact RFC 6901 | A pointer is an RFC 6901 JSON Pointer into the source resource |
| Reference to itself | The root has an empty list | An edge from the node to itself | An edge records every place where a resource names another |
| Per-root order of items | Breadth first per root | One order for all roots, roots first | A resource is one node, in the order reached |
| Pointer in the log for a control character | `{U+000A}` | `{U+000A}`, written when the record is written | A reference that is not followed never changes the answer |

## Effect per request

| | Today | After | Measured by |
|---|---|---|---|
| Storage reads and existence checks | One read per examined resource, one check per leaf | The same | The `ResourceService` counts in `DependencyWalkerTest`, unchanged |
| Permission lookups | One batch per level | The same | The counting policy in `DependencyWalkerTest`, unchanged |
| Building the answer | One pass over the structure for every root: roots times resources | One pass over the structure | Not measured: it is in memory and small next to the reads |
| Memory of the walk | A set of targets per resource | A map from target to pointers per resource | The size task in `tasks.md` |
| Size of the answer | At most roots times resources, each an object with a URL | Nodes, plus edges with their pointers | The size task in `tasks.md`; expected smaller for roots that share resources and larger where a body names one resource many times |

## Risks / Trade-offs

- **An edge shows which deployment pulled a resource in (D12)** → only edges between resources the caller may see are returned, and the policy that decides is the one that exists; the spec has a scenario for it.
- **Pointers are unbounded by the limit (D13)** → measured in the size task; a cap is a follow-up if needed. Not yet measured: whether the stored body of an Application is bounded in the number of `dependencies` before it reaches the walk.
- **Pointers name properties of platform deployments** → marked property names come from the application type schema or the catalog schema, which the caller can read. Property names under `additionalProperties` are free text and are written as they are in the stored body.
- **A client that read the flat list breaks (D1)** → the endpoint is `x-preview`; the proposal says so, and the owners of outside consumers must confirm.
- **Per-root membership is no longer a field (D2)** → a client follows edges from the node of a root. The spec scenarios show the case of two roots that share resources.
- **`/dependencies/10` before `/dependencies/2` (D9)** → stated in the spec and tested.

## Migration Plan

None for stored data. The shape of an `x-preview` answer changes in one release; a consumer outside this repository moves at the same time. There is no rollback other than reverting the change.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**Changed**
- `service/dependency/DependencyWalker.java:Exploration.listTargets` keeps a map from target to pointers; `Exploration.references` becomes a map from resource to that map; `Exploration.buildAnswer` and `Exploration.listDependencies` are replaced by one build of `nodes` and `edges`; `Exploration.toResource` becomes the node mapping.
- `service/dependency/DependencyListResponse`, `DependencyRootEntry`, `DependencyResource` are replaced by records for the graph answer and its node and edge.
- `service/dependency/DependencyResourceNames.java:resolveOrigin` and `DependencyTypePolicy.resolveTypeName` give `origin` and `type` of every node; a helper that writes a pointer for the log (the `{U+XXXX}` form) lives next to `buildKey`.
- `service/dependency/DeploymentEdgeDiscovery.java:discover` and `DiscoveredEdge`: the pointer stays exact; `validation/MarkerRecorder.java:toPointer` and `validation/MarkerCollection.java:MarkerReference` stop writing `{U+XXXX}` and keep the exact pointer; `MarkerCollection.collect` and the issue pointers follow.
- `controller/DependencyListController.java:buildList` and its `@ApiOperation` response type; `docs/dependency-list.md`.
- Tests: `DependencyWalkerTest`, `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DeploymentEdgeDiscoveryTest`, and the tests of `MarkerRecorder` and `MarkerCollection` in the validation package.

**Relied on unchanged**
- `service/dependency/DependencyWalker.java:Exploration.run` (the breadth-first loop, the `seen` set, the limit), `isSkipped`, `bindStored`, `logFinding` (the user-bucket DEBUG rule).
- `service/dependency/DependencyAccessPolicy`, `AdminAccessPolicy`, `UserAccessPolicy:selectListable`: what a caller may see.
- `service/dependency/FileConfigEntities.java`: the descriptor of a file-configuration entity, which has the name and no URL.
- `docs/open_api_core.yaml` is generated by CI from the annotations; it is not edited by hand.
