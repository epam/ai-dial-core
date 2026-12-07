# Design

## Context

An Application names the resources it needs by short name, by URL and under `dial:` markers in its properties, and Core has no call that lists them. This change adds one read-only call that returns, for each selected Application, the flat list of the resources it reaches. The graph is explored once, breadth first, for all roots: each resource is read once, and only its identity and what it refers to are kept, never its body. Each root's list is then taken from those references. The check of what a caller may see lives in a policy, not in the walk. An explicit admin walks `public/`, `platform/` and the file configuration. Any other caller walks what they may read, and the deployments their roles allow, and an element they may not see is left out. The walk reads a few records and streams nothing, so it takes no bucket lock.

```mermaid
sequenceDiagram
    participant Client
    participant Controller
    participant Walker
    participant Policy
    participant Storage
    Client->>Controller: POST resources
    Controller->>Controller: choose the admin or the initiator policy
    Controller->>Walker: roots and policy
    Walker->>Policy: may the caller read each root
    loop for each queued resource
        Walker->>Storage: read one resource
        Walker->>Policy: may the caller see each target
    end
    Walker->>Walker: take each root's dependencies from the references found
    Walker-->>Controller: resources with their dependencies
    Controller-->>Client: 200 resources
```

## Decisions

### D1. The answer is one flat list of dependencies per root, in one fixed shape
Each entry carries the flat list of everything it reaches, so a client reads "what does this Application need" from one entry, with no flag to interpret and no graph to join. The request holds `resources` and nothing else, and the answer mirrors it: `resources`, in the same order, each entry holding the `url` of the selected Application and its `dependencies`. The type, the name and the origin of a resource are the segments of its URL, so an item that has a `url` holds that field and nothing else, and a `url` taken from any element is a valid `url` of a later request. The one resource without a path is an entity of the file configuration: its item holds `url` null and `type`, `name` and `origin`, the only fields that tell a reader what it is. An Application that is selected and is also needed by another selected Application is an entry of its own and an item in the other's list. `dependencies` is always present, an empty list when the entry references nothing. The answer has no flag, no count, no warning and no reference between resources, so memory does not grow with the number of references.

Request:

```json
{
  "resources": [
    { "url": "applications/public/team/support-bot__1.0" },
    { "url": "applications/platform/summarizer" }
  ]
}
```

Answer:

```json
{
  "resources": [
    {
      "url": "applications/public/team/support-bot__1.0",
      "dependencies": [
        { "url": "applications/platform/summarizer" },
        { "url": "schemas/platform/quick-app" },
        { "url": null, "type": "interceptor", "name": "pii-filter", "origin": "file" },
        { "url": "files/public/team/support-bot/icon.png" },
        { "url": "models/platform/gpt-4o" },
        { "url": null, "type": "model", "name": "gpt-4o-mini", "origin": "file" }
      ]
    },
    {
      "url": "applications/platform/summarizer",
      "dependencies": [
        { "url": null, "type": "interceptor", "name": "pii-filter", "origin": "file" },
        { "url": "models/platform/gpt-4o" },
        { "url": null, "type": "model", "name": "gpt-4o-mini", "origin": "file" }
      ]
    }
  ]
}
```

| Field | Where | Value |
|---|---|---|
| `url` | entry and item | The resource URL (a user-bucket URL keeps its encrypted bucket); `null` only for an entity of the file configuration (D7) |
| `type` | item without a URL | `application`, `model`, `toolset`, `interceptor`, `application-type-schema` or `catalog-schema` |
| `name` | item without a URL | The name of the deployment; the digest of its `$id` for a schema of the file configuration |
| `origin` | item without a URL | `file` |
| `dependencies` | entry only | The flat list of everything the entry reaches, each once, breadth first, never the entry itself |

In the example `summarizer` is selected and is also a dependency of `support-bot`, and the resources the two entries share are in both lists.

### D2. One operation of the resource route for every caller
`list-dependencies` is an operation of `POST /v1/ops/resource/{operation}`, next to `move`, `copy` and `subscribe`, because it takes resource URLs as they do. It names the operation, not a use of it, so the same operation serves a transfer between environments, a preview and any later consumer, and a later type of root needs no new operation. The caller decides the policy: an explicit admin gets the admin policy, any other authenticated caller the initiator policy.

### D3. One walk, two access policies, each resource authorized on its own
The walk asks the policy two questions: may this root be used, and may these targets be read and listed (asked once for a whole level of the walk; a listed target is always walked). Reference discovery also asks the policy which locations and types it walks at all (`isSupported`), so that a reference to anything else is logged as unsupported and one the caller may not read is left out without a trace. The walk hands the policy the configuration it resolved names against (the merged one and the file-sourced one), so the roles of a deployment are checked on the same publication as the discovery of its references, and a publication that lands mid-walk cannot make the two disagree. Selecting a root never authorizes its dependencies, because a reference can name a resource in another user's bucket. The admin policy accepts `public/`, `platform/` and the file configuration through the admin gate and checks neither the right to read nor the roles of a deployment.

### D4. The initiator policy asks for the caller's own reach, never the combined permissions
It uses the right to read from the caller's own bucket, resources shared with the caller and the public folder rules (`lookupInitiatorPermissions`), asked once per level of the walk, and the roles of a deployment for the deployments of the configuration. The combined `lookupPermissions` adds admin standing, global-reader standing and the grants of a calling key, so a global reader would read every `platform/` descriptor and the stand-ins of the file configuration.

### D5. The initiator walks inside configuration deployments
A user's Application works because the platform applies the interceptors and the dependencies of the Models it calls, so the list shows what the Application uses at run time, not only what it declares. Every found element is checked on its own (READ for a URL, roles for a deployment), and the answer holds no references between resources, so a reader sees that an element is used, not which deployment pulled it in. This was chosen by the product owner.

**Cost accepted:** a user may learn that a platform Model carries a particular Interceptor. The rule lives only in the initiator policy and can be tightened without a change of the answer.

### D6. An element the caller may not see is left out without a trace
Not read, not checked for existence, no change of status, no marker in the answer: a marker or a warning would confirm that something exists, and one hidden dependency must not empty the answer. For a root, the right to read is checked before the lookup: a root the caller may not read is `403` whether or not it exists, and `404` only follows a confirmed right to read.

### D7. `url` is the resource URL the caller can send back; `null` only for an entity of the file configuration
A user-bucket URL keeps its encrypted bucket, so a URL from the answer is a valid `url` of a request and the decrypted location never leaves. A deployment in `platform/` has its URL for every caller, as an Interceptor and a schema of `platform/` do: the item is listed only when the caller's roles admit it, and the storage layout of deployments the user can already call is not a secret. An entity of the file configuration has no path in the storage, so it has `url` null and is identified by `type`, `name` and `origin`; a synthetic path would look like a resource that does not exist and could not be sent back. The type, the name and the origin of any other resource are the segments of its URL, so they are not written.

### D8. No bucket lock, and no lock on the configuration
The walk only reads records and returns, like a plain `GET` of a resource, so it takes no bucket lock: an admin write would otherwise wait for a read, and a held lock would turn a read into `409`. It does not lock the configuration either. `MergedConfigStore` publishes the merged configuration, the file-sourced configuration that it was merged from, the skipped-entity records and the platform blob paths as one immutable `ConfigState`, so one volatile read gives the four of one publication, and a rebuild or an apply that is in progress does not delay a walk. The file-sourced configuration in the state is the one that the last full rebuild read, not the live one of the file store: after a reload of the file and before the rebuild that follows it, the walk still pairs the merged configuration with the file it came from, so an entity of the file is never judged against a newer file than the merged configuration holds. The inspection of the file configuration under `/v1/admin/config/file/` keeps reading the live one. What the state does not cover is the other callers that read the pair, which still take `get()` and `getInvalidEntities()` one after the other.

### D9. The graph is explored once for all roots, and each root's list is taken from what the resources refer to
The walk reads each resource once, however many roots reach it, and keeps for each examined resource its identity and the list of the resources it refers to that the policy allows, never the body. Memory holds only the queue of resources to examine, the set of resources met, those identities and references, and the answer built so far; a body is dropped as soon as its references are found, so memory does not depend on the size of any resource. Each root's list is then a breadth-first pass over those references, with no read. The root is in its own set of resources met from the start, so it never appears in its own list, in a cycle or through a reference to itself. The kept references are metadata of the same order as the answer, which holds each reachable resource once per root that reaches it. A finding about a shared resource is logged once, not once per root.

### D10. Reference discovery follows fixed rules; the spec requirements state each one
For an Application, a Model, a ToolSet and an Interceptor Core reads `interceptors`, `dependencies`, `catalog_schema_id`, `icon_url` and the marked values of `catalog_properties`, and for an Application also `application_type_schema_id` and the marked values of `application_properties`. The markers are found by validating the properties against their schema with a recorder, so one bad value does not hide the others. A value is classified in a fixed order: blank, external URL (never fetched), a value without a slash (a short name, only looked up by name), unsafe path (never read), resource URL, anything else malformed. A short name is resolved with its origin from three read-only signals (the merged configuration, the file-sourced configuration and the platform blob) and the skipped-entity records, because the merged configuration does not say where an entity came from; a name that no entity holds, that more than one type holds or whose signals disagree is not followed, and a valid platform blob wins over a file entity of the same name. A schema is found by the `$id` in its body, a remote application type schema is requested live with local `$ref` only, and a schema that cannot be read makes its references unreliable without failing the request. A reference that is not followed is one log record with the key of the referring resource, the JSON pointer and a reason, never the value.

### D11. The store publishes the paths of the platform blobs; the walk does not scan the storage
A short name is placed by whether a platform blob of its type holds it, and a schema is placed by the `$id` in its body, which only reading the blob shows. Probing `platform/<name>` finds nothing for an entity in a folder, and scanning every schema blob after each publication makes the first walk pay for it while the others wait. `MergedConfigStore` publishes `PlatformBlobPaths` instead, as a part of the `ConfigState` of the publication: a full rebuild fills it from the blobs that it has just read, at no extra I/O, and a publication by a write, a delete, a batch or a replica event shares the paths of the types that it did not change, so only the first reader after a write of an entity of one type scans that type (a listing of names for a Deployment type, kept for the blobs whose resource exists, which `ResourceService.loadMetadata` answers from the cache in batches without reading a body, because the listing is of the blob storage and a rebuild never sees the blob of a deleted resource; a listing and one body at a time for a schema type, where a deleted resource has no body to give an `$id`). Every publication goes through the store, so none can leave the paths behind. A scan holds on to the storage and the type only, never to the state it was made for, so older states are collected.

**Cost accepted:** a blob written around the store, with no event, is seen at the next full rebuild and not at the next write of another type. Before, the next publication of any kind rescanned. This is the freshness of the merged configuration itself, which does not see such a blob either.

### D12. A walk is limited to 1000 resources by default, a setting, and refused with 400
The roots (100) and the body (409600 bytes) bound the request, not the graph that its walk reaches, so one call could make Core read any number of resources. The walk counts the distinct resources that it meets: the roots and every target that a resource names, whether or not the target exists or the caller may read it. It ends with a `400` as soon as a resource that it has read names the one that passes the limit, before any target of that resource is read, checked or passed to the access policy, so a resource with a very long list of references costs no more than reading it. The three limits of a request are therefore the roots, the body and the resources of a walk. Only the last is a setting, `dependencyList.maxResources` (at least 1, 1000 by default): the cost of a read differs between stores, so an operator can lower it, while the roots and the body follow from the shape of the request, like the 100 declared dependencies of an Application. In the API test (embedded Redis, blobs on the local disk, not production) 1000 resources took 10-16 s cold and about 1 s warm.

**Rejected: a deadline of the walk** - the same request would get another status under another load, and a partial list is not an answer.

**Rejected: a cap on the size of the answer** - the answer is at most the roots times the resources of a walk, which the other limits already bound; the cost of a walk is in its reads.

**Rejected: a constant** - one number does not suit every store (the API test took 10-16 s per 1000 resources cold), and a test would need 1000 resources to reach it.

**Rejected: a key under `applications`** - the list is to serve toolsets, models and other entities after Applications, so the setting names the list and not one type, and `ApplicationService` does not hold the setting of another feature.

**Rejected: a dynamic setting in `aidial.config.json`** - it is a guard of the server, not a behaviour that an administrator changes at run time, and it would reach the `Config` model, the settings API, apply and validate.

**Rejected: `413`** - the body is small; the request is refused for what it reaches, as a request with too many roots is.

### D13. A body without a declared length is counted as it arrives
The project checks a body in two places: `Proxy.handle` compares the declared `Content-Length` with `resources.maxSize` (64 MiB), and a controller reads the whole body with `request.body()` and checks its length afterwards, as `ResourceController.putResource` does. A body sent in chunks has no declared length, so it was buffered whole before any check, and the 409600 bytes bounded what was parsed, not what was held. `DependencyListController` reads the body with a count instead: it keeps at most the limit, answers `413` with `Connection: close` as soon as the limit is passed, and drops the rest. In an experiment a 20 MB chunked body was answered `413` in about 0.3 s in each of three runs, and the next request was served.

**Rejected: the pattern of the project (a declared length, then a check after the read)** - it leaves a body in chunks unbounded in memory.

**Rejected: the same count in every controller** - 27 controllers read the body with `request.body()`, which cannot be combined with another handler on the request, so it is a change of the whole project.

**Rejected: `411` when the length is missing** - it breaks clients that stream a body and changes the status that the spec gives.

**Rejected: a limit at the ingress only** - the right place for a general limit, but Core cannot rely on how it is deployed.

## Differences from today

None: `development` has no call that lists dependencies, so no existing behaviour changes. The additions to existing classes are additive and request-time behaviour of those classes is unchanged.

## Effect per request

`development` has no such request. The cost of one call, and how it is measured:

| | After | Measured by |
|---|---|---|
| Storage round trips | one read per examined resource (the body is bound once and dropped after its references are found), one existence check per leaf; no scan, because the store publishes the paths of the platform blobs (a type is scanned only for the first reader after a write of an entity of that type) | counting `ResourceService` in `DependencyWalkerTest` and in the API tests |
| Permission lookups | initiator policy: one batched `lookupInitiatorPermissions` per level of the walk, which reads the caller's shared-with-me record once per resource type; admin policy: none, the admin gate has passed | `DependencyWalkerTest` with a counting policy |
| Remote schema | one HTTP request per endpoint in 30 seconds, however many requests name an Application whose type schema has it; a non-admin can cause it by naming such an Application | `DeploymentEdgeDiscoveryTest` (one build per schema id) and the runner tests of `ApplicationSchemaServiceTest` |
| Locks | none | an API test with a concurrent admin write |

## Risks / Trade-offs

- **The platform wiring is visible to a user (D5)** → only elements the caller may see are listed, the answer holds no references between resources, and the policy is one class that can be tightened.
- **A short name resolves without roles** (`ShortNameResolver` ignores `user_roles`) → the initiator policy applies the roles after the name resolves; a test lists a Model the caller's roles do not admit.
- **A user can make Core call a runner** by naming an Application whose type schema has an endpoint → the endpoint comes from a stored type schema and never from the request, a schema is built once per request and the document of a Runner is kept for 30 seconds, so the calls to one endpoint are bounded to one in 30 seconds; a rate limit or an outbound allow-list is a platform concern outside this change.
- **Memory and time grow with the reachable graph (D9)** → the kept references are identities and links, never bodies, and the answer holds each reachable resource once per root, so the answer is the larger of the two; the walk costs one read per examined resource, and a request is limited to 100 roots, as the declaration of the `resourceDependencies` of an Application is, to 409600 bytes of body and to 1000 resources of a walk (D12).
- **Not a snapshot** → a write during the walk may or may not be in the list; the answer is an overview, not a transfer set.
- **User-bucket Applications are not covered by today's bucket binding**, which allows them in `public/` and `platform/` only → the initiator policy has its own rule for them (a user bucket holds an Application, a File, a Prompt and a Skill; the other types are configuration entities), confirmed against the code (see the Code map).

## Migration Plan

None: the endpoint is new and `x-preview`, no setting is added, and nothing on `development` changes behaviour.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**New classes**
- `config/ConfigState`: what the store publishes in one piece (the merged configuration, the file-sourced configuration it was merged from, the skipped entities, the platform blob paths). `config/PlatformBlobPaths`: where the platform blobs of the Deployment and schema types are, by short name and by schema `$id`.
- `controller/DependencyListController`: the route handler; chooses the policy, answers `403` for a per-request key, decides every status before the body.
- `service/dependency/DependencyWalker`: the one exploration, the references of each examined resource, the list of each root.
- `service/dependency/DependencyRequestParser` (`DependencyRequestBody`, `DependencyRequest`): the body, a list of `ResourceLink`, parsed with the `EncryptionService`.
- `service/dependency/DependencyAccessPolicy`, `AdminAccessPolicy`, `UserAccessPolicy`, `DependencyTypePolicy`: the two questions of D3 and the type rules.
- `service/dependency/DependencyResource`, `DependencyRootEntry`, `DependencyListResponse`: the answer. A stored body is bound to its entity in `DependencyWalker.bindStored`.
- Reference discovery, also in `service/dependency`: `DeploymentEdgeDiscovery`, `DiscoveredEdge`, `DiscoveryResult`, `ShortNameResolver`, `ShortNameResolution`, `SchemaReferenceResolver`, `FileConfigEntities`, `DependencyResourceNames`.
- Marker capture: `validation/MarkerRecorder`, `MarkerCollection`, `CollectionIssue`, `CollectionIssueKind`.

**Existing classes, changed additively**
- `config/MergedConfigStore.java`: publishes `ConfigState` (`getState`), fills the paths in the rebuild (`indexPlatformBlob`) and derives them at every other publication (`PlatformBlobPaths.deriveForPublication`).
- `service/ApplicationSchemaService.java:buildReferenceSchema`, a `quiet` schema download and the 30-second cache of the documents of the Runners; `service/CatalogSchemaService.java:buildReferenceSchema`; the hooks in `validation/DialFileKeyword`, `DialResourceKeyKeyword` and `CatalogFileKeyword`.
- `data/RouteTemplate.java` (the `list-dependencies` operation in `RESOURCE_OPERATIONS`), `controller/ControllerSelector.java` (which hands that operation to `DependencyListController`), and `openapi-generator` `AnnotationEndpointCollector.java:CONTROLLER_CLASSES`: the route and the OpenAPI entry.

**Existing classes, relied on unchanged**
- `security/AccessService.java:lookupInitiatorPermissions`; `security/ConfigAuthorizationService.java:isAdmin`; `config/Deployment` through `RoleBasedEntity:hasAccess`.
- `controller/AccessControlBaseController.java`: the access-before-existence status order; `service/ConsentService.java:buildConsent`: the precedent for a role- and READ-checked walk over `dependencies`.
- `util/ResourceDescriptorFactory.java:fromAnyUrl`; `storage` `ResourceService:getResource`, `hasResource`, `getResourceMetadata`; `service/resource/ComplexResourceService.java:getMarker`.
- `config/MergedConfigStore.java:get`, `getInvalidEntities`, `getFileSourcedConfig`.
- `controller/ResourceController.java:getApplicationData`: a caller with READ already sees `interceptors` and `dependencies` of a stored Application.
- `service/ApplicationService.java:getApplication`: how an Application in a user bucket is read by URL. It reads the stored body with `ResourceService.getResourceWithMetadata` and converts it to `Application`, so the walker's plain `ResourceService.getResource` and `DependencyWalker.bindStored` read the same body for it; the decryption of route secrets is not needed because no secret is used. The URL carries the encrypted bucket, which `ResourceDescriptorFactory.fromAnyUrl` decrypts and `ResourceDescriptor.getUrl` encrypts again.
- `security/AccessService.java:lookupInitiatorPermissions` (own bucket, shared, public folder rules) and `config/RoleBasedEntity.java:hasAccess`: what `UserAccessPolicy` asks. A deployment in `platform/` keeps its URL for the initiator too (D7), so only an entity of the file configuration has none.
- `service/dependency/DependencyWalker.java`: the `maxResources` of the constructor and the counter of `Exploration.run` (D12); `service/dependency/DependencyListSettings` reads the setting `dependencyList.maxResources`, `Proxy` holds it and `AiDial` builds it; `DependencyRequestBody` and `DependencyRootEntry` are the shapes of the request and of an entry in OpenAPI.
- `DependencyListController.readBody`: the count of a body as it arrives (D13).
