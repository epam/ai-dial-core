## ADDED Requirements

### Requirement: An explicit admin also walks the user buckets they may read
For an explicit admin, Core SHALL accept a root in a user bucket, and list a resource in one, only when the caller may read it: their own bucket or one shared with them, decided as for any other caller, so admin standing does not widen it. A root that fails is refused with `400`, whether or not it exists, in a message that names its index and holds no submitted value. A resource that fails is left out without a trace.

#### Scenario: Own bucket
- **WHEN** an explicit admin lists an Application in their own bucket that depends on a file in that bucket and on a platform Model whose `user_roles` the admin does not hold
- **THEN** the response is `200`, and the graph holds the Application, the file and the Model, with their URLs and the edges between them

#### Scenario: Shared bucket
- **WHEN** an explicit admin lists an Application that another user shared with them
- **THEN** the response is `200` and the graph holds its dependencies that the admin may read

#### Scenario: Missing root in the admin's own bucket
- **WHEN** an explicit admin names an Application in their own bucket that does not exist
- **THEN** the response is `404`

#### Scenario: Dependency in a bucket the admin may not read
- **WHEN** an explicit admin's Application names a file in another user's bucket that is not shared with them
- **THEN** the answer is `200` and holds no node and no edge for the file

### Requirement: A folder reference is a node that holds nothing
Core SHALL make a node of a folder (a URL that ends with `/`) named in `dependencies` or under a `dial:resource` or `dial:file` marker of a resource it examines, for every caller, in `public/` or in a user bucket where a resource of that type is supported, with an edge from the resource that names it. It SHALL NOT check that the folder exists or the caller's right on it, and SHALL NOT list or examine what lies under it. The root folder of a bucket SHALL NOT be a candidate.

#### Scenario: Folder in dependencies
- **WHEN** a user's Application names a folder `dir` of its own bucket in `dependencies`
- **THEN** the graph holds a node `{"type": "file", "url": "files/<encrypted bucket>/dir/", "name": "dir", "origin": "private"}` and an edge from the Application to it with the pointer `/dependencies/0`

#### Scenario: Folder under a marker
- **WHEN** a value of `application_properties` under a `dial:resource` marker names `files/public/shared/`
- **THEN** the graph holds the folder as a node, and the edge to it holds the pointer of that value

#### Scenario: Folder the caller may not read
- **WHEN** a user's Application names a folder in another user's bucket that is not shared with them
- **THEN** the answer is `200`, the folder is a node, and Core made no check of the caller's right on it

#### Scenario: Folder that does not exist
- **WHEN** an Application names a folder that holds no resource
- **THEN** the folder is a node and the log holds no record for it

#### Scenario: What lies under a folder
- **WHEN** a listed folder holds files and a sub-folder that nothing names
- **THEN** none of them is a node

#### Scenario: Folder named twice
- **WHEN** a dependency and a marked value name the same folder URL
- **THEN** the folder is one node, and the edge to it holds both pointers

#### Scenario: Folder for an explicit admin
- **WHEN** an explicit admin lists an Application that names `files/public/shared/`
- **THEN** the folder is a node, as for any other caller

#### Scenario: Folder of an unsupported place
- **WHEN** an Application names a folder of Conversations, a folder of Models in `platform/`, a folder of Files in a review bucket, or the root folder of a bucket
- **THEN** no node and no edge is produced for it

#### Scenario: Folder in icon_url
- **WHEN** `icon_url` is `files/public/a/`
- **THEN** no node and no edge is produced for it

#### Scenario: Folders count toward the limit
- **WHEN** the limit is 3 and a root names 3 folders
- **THEN** the response is `400`, as the root and the folders are 4 resources

## MODIFIED Requirements

### Requirement: The walk follows Deployments and stops at the other types
Core SHALL examine the references of an Application, a Model, a ToolSet and an Interceptor it lists. It SHALL list an application type schema, a catalog schema, a File, a Skill and a Prompt and SHALL NOT examine their content. A reference to any other type or to an alias SHALL NOT produce an element. A reference to a folder has its own requirement.

#### Scenario: Model to Interceptor to File
- **WHEN** a root Application depends on a platform Model whose `interceptors` names an Interceptor and whose `icon_url` is `files/public/a/t.png`
- **THEN** the Model, the Interceptor and the File are listed

#### Scenario: ToolSet to File
- **WHEN** a root Application names a platform ToolSet in `dependencies`, by URL or by short name, and the ToolSet's `icon_url` is `files/public/a/t.png`
- **THEN** the ToolSet, with `type` `toolset`, and the File are listed, and the ToolSet is not a root

#### Scenario: A leaf is not examined
- **WHEN** a listed Prompt, Skill or File holds text that names an Application
- **THEN** that Application is not listed

#### Scenario: Other types
- **WHEN** an Application names a Project, a Conversation or a Router
- **THEN** no element is produced for it

### Requirement: url is the resource URL the caller can send back
`url` SHALL be the URL of the resource, in the form that the endpoint accepts as a root, except for a folder, which the endpoint does not accept as a root: for a resource in a user bucket the bucket is in its encrypted form, never the decrypted location. A deployment in `platform/` SHALL have its URL for every caller, and so SHALL an Interceptor and a schema. `url` SHALL be `null` only for an entity of the file configuration, which has no path in the storage.

#### Scenario: Root URL round trip
- **WHEN** the `url` of a listed Application is sent in `resources` of a second request
- **THEN** the second request is accepted and lists that Application

#### Scenario: Folder URL is not a root
- **WHEN** the `url` of a listed folder is sent in `resources` of a second request
- **THEN** the second request is refused with `400`

#### Scenario: Entity of the file configuration
- **WHEN** a dependency is a Model that only `aidial.config.json` defines
- **THEN** its node has `url` null, `type` `model`, `name` the name of the deployment and `origin` `file`

#### Scenario: Platform Model for a caller who is not an admin
- **WHEN** a user's Application names a platform Model whose `user_roles` admit the user
- **THEN** its node has the `url` `models/platform/<name>`, `type` `model` and `origin` `platform`

#### Scenario: No decrypted bucket
- **WHEN** a resource in a user bucket is listed
- **THEN** no field of the answer holds the decrypted bucket location or the user id

### Requirement: An explicit admin walks public, platform and the file configuration
For a caller with explicit admin access (`access.admin.rules`), Core SHALL accept roots in `public/` and `platform/` and SHALL list dependencies in `public/`, in `platform/` and in the file configuration, without a check of the right to read. It SHALL NOT check the `user_roles` of a deployment. A review bucket and an app bucket SHALL be unsupported, and a root there SHALL be refused with `400` that names its index. A user bucket has its own requirement.

#### Scenario: Platform dependency
- **WHEN** an explicit admin lists an Application that depends on the platform Model `m`
- **THEN** the Model is listed with the URL `models/platform/m`

#### Scenario: Restricted deployment
- **WHEN** a short name resolves to a deployment whose `user_roles` the admin does not hold
- **THEN** it is listed

#### Scenario: User bucket for an admin
- **WHEN** an explicit admin names a root in another user's bucket that is not shared with them, whether the Application exists or not
- **THEN** the response is `400` in both cases, the message names the index of the root, says that it must be in `public/`, `platform/` or a bucket the caller may read, and holds no submitted value, and nothing is read

#### Scenario: Review bucket for an admin
- **WHEN** an explicit admin names a root, or an Application references a resource, in a review bucket
- **THEN** a root is refused with `400`, the message names the index of the root and holds no submitted value, and a reference produces no element

### Requirement: Any other caller walks what they may read
For a caller who is not an explicit admin, Core SHALL accept a root in the caller's own bucket, in a bucket shared with the caller, or in `public/`, when the caller may read it, and SHALL list a resource by URL only when the caller may read it. A resource that the caller may not read SHALL be left out without a trace: not read, not checked for existence, with no node, no edge and no change to the status. A folder is the exception, which has its own requirement.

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

### Requirement: A resource is one node, in the order reached
Every resource the walk lists SHALL be exactly one node, however many paths, reference forms, cycles or roots reach it. `id` SHALL be the position of the node in `nodes`, counted from 0, and is meaningful in one answer only. The roots come first, in the order of the request, then the other resources breadth first in the order reached. A folder is the exception: it comes right after the first resource that names it. A resource SHALL be read once.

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

#### Scenario: Order with a folder
- **WHEN** a root depends on Application `x`, folder `d` and Application `y`, and `x` depends on `z`
- **THEN** `nodes` lists the root, `d`, `x`, `y`, `z` in that order

#### Scenario: Folder ahead of a sibling
- **WHEN** a root depends on Applications `x` and `y`, and `x` depends on folder `d`
- **THEN** `nodes` lists the root, `x`, `d`, `y` in that order
