# Spec Delta

## ADDED Requirements

### Requirement: The answer is a graph of roots, nodes and edges
A successful answer SHALL be `{"roots": [...], "nodes": [...], "edges": [...]}` and no other field. All three SHALL always be present; `edges` is an empty list when no listed resource references another. The answer SHALL hold no flag, count or warning. A resource that the walk lists is a node, and an element is a node.

#### Scenario: Shape of the answer
- **WHEN** an Application with one Model dependency in `platform/` is the root
- **THEN** the answer has exactly the fields `roots`, `nodes` and `edges`, `roots` is `[0]`, `nodes` holds the Application and the Model, and `edges` holds one edge from `0` to `1`

#### Scenario: Application without dependencies
- **WHEN** the root references nothing
- **THEN** `roots` is `[0]`, `nodes` holds one node and `edges` is an empty list

#### Scenario: Two roots with shared dependencies
- **WHEN** `support-bot` (its `application_type_schema_id` names the platform schema `quick-app`, its `interceptors` names `pii-filter` of the file configuration, its `dependencies[0]` is the platform Application `summarizer`, its `icon_url` names a public file) and `summarizer` (its `application_type_schema_id` names `quick-app` too, its `interceptors` names `pii-filter`, its `dependencies[0]` and its `application_properties/model` name the platform Model `gpt-4o`) are the two roots, and `pii-filter` names the file-configuration Model `gpt-4o-mini` in its `dependencies[0]`
- **THEN** `roots` is `[0, 1]`, `nodes` holds seven nodes (`support-bot`, `summarizer`, the schema, `pii-filter`, the file, `gpt-4o`, `gpt-4o-mini`) and `edges` holds eight edges, among them the edge from `summarizer` to `gpt-4o` with the pointers `/application_properties/model` and `/dependencies/0`

### Requirement: The roots are named by their node ids
`roots` SHALL hold the node id of each distinct requested Application, in the order of the request. A root SHALL be a node. A root that another root references SHALL be one node, and the edge to it SHALL be an edge like any other.

#### Scenario: Root named twice
- **WHEN** the same Application is named twice in `resources`
- **THEN** `roots` holds one id for it

#### Scenario: Several roots
- **WHEN** `resources` names two Applications, `x` and then `y`
- **THEN** `roots` is `[0, 1]`, and node `0` is `x` and node `1` is `y`

#### Scenario: Root that another root needs
- **WHEN** Application `a` depends on Application `b`, both are roots, and `b` is named first
- **THEN** `roots` is `[0, 1]`, node `0` is `b`, node `1` is `a`, and `b` is not listed a second time

### Requirement: A resource is one node, in the order reached
Every resource the walk lists SHALL be exactly one node, however many paths, reference forms, cycles or roots reach it. `id` SHALL be the position of the node in `nodes`, counted from 0, and is meaningful in one answer only. The roots come first, in the order of the request, then the other resources breadth first in the order reached. A resource SHALL be read once.

#### Scenario: Cycle between two Applications
- **WHEN** Application `a` depends on `b`, `b` on `a`, and `a` is the root
- **THEN** `nodes` holds `a` and `b` once each, and `edges` holds the edge from `a` to `b` and the edge from `b` to `a`

#### Scenario: Cycle between a Model and an Interceptor
- **WHEN** a Model names an Interceptor in `interceptors`, that Interceptor names the Model in `dependencies`, and an Application names the Model
- **THEN** `nodes` holds the Application, the Model and the Interceptor once each, and the answer holds the edges between them

#### Scenario: Diamond
- **WHEN** a root depends on two Applications, and both name the same Model
- **THEN** the Model is one node, and two edges end in it

#### Scenario: A shared dependency is read once
- **WHEN** two roots both depend on the same Model
- **THEN** the body of the Model is read once and the Model is one node, with an edge from each root

#### Scenario: Order
- **WHEN** a root depends on `x` and `y`, and `x` depends on `z`
- **THEN** `nodes` lists the root, `x`, `y`, `z` in that order

### Requirement: A node holds its id, type, url, name and origin
A node SHALL hold `id`, `type`, `url`, `name` and `origin`, and no other field. `type` SHALL be one of `application`, `model`, `toolset`, `interceptor`, `application-type-schema`, `catalog-schema`, `file`, `skill` or `prompt`. `name` SHALL be the name of the resource: the last segment of its path, the name of a deployment of the file configuration, and the digest of its `$id` for a schema of the file configuration, which has no path.

#### Scenario: Versioned Application
- **WHEN** `applications/public/team/bot__1.0.0` is listed
- **THEN** its node is `{"id": <n>, "type": "application", "url": "applications/public/team/bot__1.0.0", "name": "bot__1.0.0", "origin": "public"}`

#### Scenario: Interceptor of the file configuration
- **WHEN** a dependency is an Interceptor that only `aidial.config.json` defines
- **THEN** its node is `{"id": <n>, "type": "interceptor", "url": null, "name": "<name>", "origin": "file"}`

#### Scenario: File
- **WHEN** `files/public/team/bot/icon.png` is listed
- **THEN** its node has `type` `file`, `name` `icon.png` and `origin` `public`

#### Scenario: Schema of the file configuration
- **WHEN** a schema that only the file configuration defines is listed
- **THEN** its node has `url` null and `name` the digest of its `$id`

### Requirement: origin tells where a resource is kept and never whose it is
`origin` SHALL be `public` for a resource in `public/`, `platform` for one in `platform/`, `file` for an entity of the file configuration, and `private` for a resource in a user bucket. The answer SHALL NOT hold the location of a user, the decrypted bucket or the user id.

#### Scenario: Resource in a user bucket
- **WHEN** a user lists an Application in their own bucket
- **THEN** its node has `origin` `private`, its `url` holds the encrypted bucket, and no field holds the decrypted bucket

### Requirement: An edge records every place where a resource names another
`edges` SHALL hold one edge `{"from", "to", "pointers"}` for each ordered pair of nodes where a reference of the `from` resource names the `to` resource, and no other field. `from` and `to` are node ids. `pointers` SHALL be a non-empty list of the pointer of every reference that names `to`. A reference whose target is not a node SHALL produce no edge.

#### Scenario: One reference
- **WHEN** an Application's `icon_url` names an existing public file
- **THEN** `edges` holds one edge from the Application to the file with the pointers `["/icon_url"]`

#### Scenario: Several places name one target
- **WHEN** an Application names the same Model in `dependencies[0]` and under a `dial:resource` marker at `application_properties/model`
- **THEN** one edge ends in the Model, with both pointers

#### Scenario: One list names a target twice
- **WHEN** `dependencies` names the same Application at index 0 and at index 1
- **THEN** one edge ends in it, with the pointers `/dependencies/0` and `/dependencies/1`

#### Scenario: Reference to itself
- **WHEN** an Application names itself in `dependencies`
- **THEN** `edges` holds an edge whose `from` and `to` are the same id, with the pointers `["/dependencies/0"]`

#### Scenario: Target that is not a node
- **WHEN** an Application has a missing dependency, an external URL, an unresolved short name and a dependency in another user's bucket that the caller may not read
- **THEN** the answer holds no edge for them and no node

### Requirement: A pointer is an RFC 6901 JSON Pointer into the source resource
A pointer SHALL be an RFC 6901 JSON Pointer into the `from` resource. It SHALL write `~` as `~0` and `/` as `~1`, count array indices from zero, and change no other character. A marked value SHALL be at `/application_properties/...` or `/catalog_properties/...`.

#### Scenario: Fixed fields
- **WHEN** an Application names resources in `application_type_schema_id`, `interceptors`, `dependencies`, `catalog_schema_id` and `icon_url`
- **THEN** its pointers are `/application_type_schema_id`, `/interceptors/<i>`, `/dependencies/<i>`, `/catalog_schema_id` and `/icon_url`

#### Scenario: Marked value
- **WHEN** a `dial:file` value sits at `application_properties.logo`
- **THEN** its pointer is `/application_properties/logo`

#### Scenario: Property name with a slash and a tilde
- **WHEN** a marked property is named `a/b~c`
- **THEN** its pointer is `/application_properties/a~1b~0c`

#### Scenario: Property name with a line break
- **WHEN** a marked property is named `x`, a line break and `y`
- **THEN** the pointer in the answer holds the line break as the character, JSON-escaped like any string, and the log record about the same value still writes it as `{U+000A}`

### Requirement: A pointer addresses the entity in its normalized form
A pointer SHALL use the names `application_type_schema_id`, `icon_url`, `catalog_schema_id`, `application_properties`, `catalog_properties`, `interceptors` and `dependencies`, whichever spelling the stored body uses. For an entity of the file configuration it SHALL address the entity itself, not the file that holds it.

#### Scenario: Body that spells a field in camel case
- **WHEN** a stored Application has `iconUrl` and names an existing file in it
- **THEN** the pointer of the edge is `/icon_url`

#### Scenario: Entity of the file configuration
- **WHEN** an Interceptor of `aidial.config.json` names a Model in its `dependencies`
- **THEN** the pointer of the edge is `/dependencies/0`, and not a pointer that starts with `/interceptors/` and the name of the Interceptor

### Requirement: Edges and pointers are in a fixed order
`edges` SHALL be ordered by `from`, then by `to`, both ascending. `pointers` of an edge SHALL be ordered ascending as text, character by character, so `/dependencies/10` comes before `/dependencies/2`. The order SHALL NOT depend on the order in which Core finds references.

#### Scenario: Order of edges
- **WHEN** node `1` has edges to nodes `5` and `3`
- **THEN** `edges` lists the edge to `3` before the edge to `5`, and every edge of node `0` comes before the edges of node `1`

#### Scenario: Order of pointers
- **WHEN** one edge has the pointers `/dependencies/0` and `/application_properties/model`
- **THEN** `pointers` is `["/application_properties/model", "/dependencies/0"]`

#### Scenario: Pointers are compared as text
- **WHEN** an Application names one Model at `dependencies/2` and `dependencies/10`
- **THEN** `pointers` is `["/dependencies/10", "/dependencies/2"]`

### Requirement: A walk that holds more references than the limit is refused with 400
Core SHALL count the references of every resource it examines, followed or not, a resource named twice counting twice, and SHALL answer `400` when the count passes the limit, counting the entries of `interceptors` and `dependencies` of a resource before it classifies any of them. The limit is `dependencyList.maxReferences`, 50000 by default; Core SHALL not start when it is below 1. The message SHALL name the limit and hold no submitted value, and no partial graph SHALL be answered.

#### Scenario: Walk of exactly the limit
- **WHEN** the limit is 4 and the resources of a walk hold 4 references
- **THEN** the response is `200`

#### Scenario: Walk over the limit
- **WHEN** the limit is 4 and the resources of a walk hold 5 references
- **THEN** the response is `400`, the message names the limit of 4, and the answer holds no node

#### Scenario: One resource named many times
- **WHEN** the limit is 5 and one Application names one existing Model 6 times
- **THEN** the response is `400`, although the walk reaches 2 resources

#### Scenario: References that are not followed count
- **WHEN** the limit is 3 and an Application holds 3 external URLs and a reference to a Model that does not exist
- **THEN** the response is `400`

#### Scenario: References of all the resources count together
- **WHEN** the limit is 3, a root names 2 Applications and the first of them names 2 more
- **THEN** the response is `400`, and the same walk with the limit 4 is answered

#### Scenario: A declared list is counted before it is classified
- **WHEN** the limit is 2 and an Application declares 4 `dependencies`, of which 3 name a Model that does not exist
- **THEN** the response is `400`, nothing that the list names is checked, and the log holds no record about those references

#### Scenario: Limit left at its default
- **WHEN** `dependencyList.maxReferences` is not set
- **THEN** the limit is 50000

#### Scenario: Limit below 1
- **WHEN** `dependencyList.maxReferences` is 0 or negative
- **THEN** Core does not start, because every request would be refused

## MODIFIED Requirements

### Requirement: The request names the root Applications
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, not a folder. The same Application named twice SHALL be listed once.

#### Scenario: Root named twice
- **WHEN** the same Application is named twice in `resources`
- **THEN** `roots` holds one id for it and `nodes` holds it once

#### Scenario: Several roots
- **WHEN** `resources` names two Applications
- **THEN** `roots` holds two ids, in the order of the request

### Requirement: url is the resource URL the caller can send back
`url` SHALL be the URL of the resource, in the form that the endpoint accepts as a root: for a resource in a user bucket the bucket is in its encrypted form, never the decrypted location. A deployment in `platform/` SHALL have its URL for every caller, and so SHALL an Interceptor and a schema. `url` SHALL be `null` only for an entity of the file configuration, which has no path in the storage.

#### Scenario: Root URL round trip
- **WHEN** the `url` of a listed Application is sent in `resources` of a second request
- **THEN** the second request is accepted and lists that Application

#### Scenario: Entity of the file configuration
- **WHEN** a dependency is a Model that only `aidial.config.json` defines
- **THEN** its node has `url` null, `type` `model`, `name` the name of the deployment and `origin` `file`

#### Scenario: Platform Model for a caller who is not an admin
- **WHEN** a user's Application names a platform Model whose `user_roles` admit the user
- **THEN** its node has the `url` `models/platform/<name>`, `type` `model` and `origin` `platform`

#### Scenario: No decrypted bucket
- **WHEN** a resource in a user bucket is listed
- **THEN** no field of the answer holds the decrypted bucket location or the user id

### Requirement: A short name is resolved against one configuration pair
Core SHALL resolve a short name of `dependencies`, `interceptors` or a marker against the merged configuration, the file-sourced configuration that it was merged from and the skipped-entity records of one publication, read together. It SHALL look up an `interceptors` entry among interceptors only and any other short name among the Deployment types.

#### Scenario: Platform-only entity
- **WHEN** a short name is held only by a platform blob that the merged configuration holds
- **THEN** the resource is listed with its `platform/` URL

#### Scenario: File-only entity
- **WHEN** a short name is held only by the file configuration
- **THEN** the resource is listed as a node with `url` null and `origin` `file`

#### Scenario: Type hint of an interceptors entry
- **WHEN** an Application's `interceptors` names `x`, and a Model named `x` is also held
- **THEN** only interceptors are searched

#### Scenario: Platform entity in a folder
- **WHEN** a Model lies in a folder of the platform, as `platform/models/team/m`, and an Application names `m`
- **THEN** the Model is listed with the URL of that blob, `models/platform/team/m`, what it refers to is followed, and a skipped record of that blob makes the name skipped

#### Scenario: Blobs of one name in two folders
- **WHEN** Models lie in `platform/models/a/m` and `platform/models/b/m`, and an Application names `m`
- **THEN** the name is not followed, because the merged configuration does not say which of the two it holds

### Requirement: A platform blob wins over a file entity of the same name
When a valid platform blob and an entity of the file configuration share a type and a name (for a schema, the `$id`), Core SHALL list the platform blob by its `platform/` URL and SHALL NOT list the file entity. A file entity that no valid blob replaces SHALL be listed as a node with `url` null and `origin` `file`.

#### Scenario: Blob and file entity share a name
- **WHEN** a valid platform Model blob and a file Model share a short name
- **THEN** one node is listed, with the `platform/` URL

#### Scenario: File entity that no blob replaces
- **WHEN** a file entity has no platform blob of its type and name
- **THEN** it is listed as a node with `url` null and `origin` `file`

### Requirement: A reference that is not followed never changes the answer
A reference that is missing, unsupported, external, an unresolved short name, of unknown origin, or hidden by an unavailable schema SHALL NOT change the status, SHALL NOT end the walk, and SHALL NOT produce a node or an edge. Each SHALL be one log record with the key of the referring resource, the JSON pointer and a reason, at WARN, and INFO for an external URL, and SHALL hold no reference value, credential, schema body or exception message.

#### Scenario: Findings do not fail the request
- **WHEN** an Application has a missing dependency, an unsupported one, an external URL, an unresolved short name and a schema that cannot be loaded
- **THEN** the response is `200`, the answer holds no node and no edge for them, and the log holds one record for each with the key, the pointer and the reason

#### Scenario: Token-like value
- **WHEN** a marked value is `sk-abc123` and no entity holds it
- **THEN** the log record holds the pointer and the reason `unresolved-short-name` and not the value

#### Scenario: External URL
- **WHEN** a dependency of a platform Application is `https://example.com/x`
- **THEN** the log holds one INFO record with the key, the pointer and the reason `external`

#### Scenario: Missing resource that several references name
- **WHEN** two references, in one resource or in two, name a resource that does not exist
- **THEN** the log holds one record for it, with the key and the pointer of the first reference that named it

#### Scenario: Value that does not match its schema
- **WHEN** a value of `application_properties` does not match its schema
- **THEN** the answer is `200` and the log holds one WARN record that the references of the resource may be incomplete, with the reason `instance-invalid` and the pointer, and not the value

#### Scenario: Property name with a line break
- **WHEN** a marked property of an Application is named `x`, a line break and `WARN forged`
- **THEN** the log holds one record for it, and its pointer writes the line break as `{U+000A}`

### Requirement: Any other caller walks what they may read
For a caller who is not an explicit admin, Core SHALL accept a root in the caller's own bucket, in a bucket shared with the caller, or in `public/`, when the caller may read it, and SHALL list a resource by URL only when the caller may read it. A resource that the caller may not read SHALL be left out without a trace: not read, not checked for existence, with no node, no edge and no change to the status.

#### Scenario: Own bucket
- **WHEN** a user lists an Application in their own bucket that depends on a file in that bucket
- **THEN** both are listed, each with its URL, and an edge joins them

#### Scenario: Shared resource
- **WHEN** a user lists an Application shared with them that depends on a public Application
- **THEN** the shared Application and the public Application are listed, each with its URL

#### Scenario: Dependency the caller may not read
- **WHEN** a user's Application names a file in another user's bucket that is not shared with them
- **THEN** the answer is `200` and holds no node and no edge for the file

#### Scenario: Public folder rules
- **WHEN** a dependency is in a public folder whose rules do not allow the caller
- **THEN** it is left out

### Requirement: A caller sees the deployments their roles allow and the interceptors
For a caller who is not an explicit admin, Core SHALL list a Model, an Application or a ToolSet of the configuration that a short name or a platform URL resolves to only when the deployment's `user_roles` admit the caller, and SHALL follow the references of a listed deployment. It SHALL list an Interceptor and follow it. A deployment in `platform/` SHALL have its URL, as it has for an admin; an entity that only the file configuration defines SHALL be a node with `url` null.

#### Scenario: Role allows
- **WHEN** a user's Application names a Model whose `user_roles` the user holds
- **THEN** the Model is listed with its `platform/` URL

#### Scenario: Role does not allow
- **WHEN** the named Model's `user_roles` do not include any role of the user
- **THEN** the Model is not listed, no edge ends in it, and its references are not followed

#### Scenario: ToolSet and its roles
- **WHEN** a user's Application names a platform ToolSet, once whose `user_roles` the user holds and once whose `user_roles` the user does not hold
- **THEN** the first ToolSet is listed with its `platform/` URL, and the second is neither listed nor followed

#### Scenario: Through a platform Model
- **WHEN** a user's Application names a platform Model that the user's roles admit, and the Model names a public File in `icon_url` that the user may read
- **THEN** the Model and the File are listed, with an edge from the Model to the File whose pointers are `["/icon_url"]`

#### Scenario: Interceptor
- **WHEN** an Application names an Interceptor
- **THEN** the Interceptor is listed

#### Scenario: Which deployment names an Interceptor
- **WHEN** a platform Model that the user's roles admit names an Interceptor in `interceptors`
- **THEN** the answer holds an edge from the Model to the Interceptor with the pointers `["/interceptors/0"]`

### Requirement: The answer holds no body, secret, endpoint or role
An element SHALL NOT carry the body of a resource, a secret, an endpoint, an upstream, a key, a role, or an absolute storage path. A pointer SHALL hold the names of fields and properties of the source resource and no value of it. A property name that the body chooses is written as it is. Nothing of the answer or of a log record SHALL depend on a value of a resource that the caller may not read.

#### Scenario: Application with an endpoint and upstream keys
- **WHEN** a listed Application has an `endpoint`, routes with upstream keys and `user_roles`
- **THEN** no field of the answer holds them

#### Scenario: Pointer of a marked value
- **WHEN** a marked value of an Application is the file URL `files/public/a/logo.svg`
- **THEN** the pointer in the answer holds the property name and not the URL

#### Scenario: Property name that the body chooses
- **WHEN** a marked property is named `acme-launch` because the schema allows any property name
- **THEN** the pointer is `/application_properties/acme-launch`, for every caller who may see the Application

### Requirement: A walk that reaches more resources than the limit is refused with 400
Core SHALL count the distinct resources that the roots reach, the roots included and whether or not a resource exists or may be read, and SHALL answer `400` as soon as a resource it has read names one more than the limit, before any target of that resource is read, checked or authorized. The limit is `dependencyList.maxResources`, 1000 by default, and Core SHALL not start when it is below 1. The message SHALL name the limit and hold no submitted value, and no partial graph SHALL be answered.

#### Scenario: Walk of exactly the limit
- **WHEN** the limit is 3 and the roots and what they reach are 3 resources
- **THEN** the response is `200` and `nodes` holds the 3 resources

#### Scenario: Walk over the limit
- **WHEN** the limit is 3 and the roots and what they reach are 4 resources
- **THEN** the response is `400`, the 4th resource is not read, and the message names the limit of 3

#### Scenario: Resource that does not exist
- **WHEN** the walk meets more resources than the limit and some of them do not exist
- **THEN** the missing ones count too, and the response is `400`

#### Scenario: Resource that names more resources than the limit
- **WHEN** the limit is 5 and a root names 10 resources
- **THEN** the response is `400` and none of the 10 is read, checked or authorized

#### Scenario: Limit left at its default
- **WHEN** `dependencyList.maxResources` is not set
- **THEN** the limit is 1000

#### Scenario: Limit below 1
- **WHEN** `dependencyList.maxResources` is 0 or negative
- **THEN** Core does not start, because every request would be refused

## REMOVED Requirements

### Requirement: The answer holds one entry per root, each with its dependencies
**Reason**: The answer is a graph. A list per root repeated every shared resource and said nothing about why a resource was listed.
**Migration**: Read `roots` for the requested Applications, `nodes` for the resources, and `edges` for the references between them.

### Requirement: The dependencies of a root are every resource it reaches, each once
**Reason**: The answer holds each resource once for all roots, so there is no list per root.
**Migration**: Follow the edges from the node of a root; the nodes reached are what the list held. "Resource is one node, in the order reached" and "An edge records every place where a resource names another" state the new rules.

### Requirement: An item without a URL is identified by type, name and origin
**Reason**: Every node now holds `type`, `name` and `origin`, so an edge can name a resource that has no URL.
**Migration**: Read `type`, `name` and `origin` from the node, whether or not it has a `url`.
