# Spec Delta

## ADDED Requirements

### Requirement: A folder that a reference names is a folder node
Core SHALL report a folder as a node of type `folder` when a value of `dependencies` or under a `dial:file` or `dial:resource` marker names it by URL, the folder holds Applications, ToolSets, Files or Prompts, and it lies in `public/` or in a user bucket. The caller's right on the folder SHALL NOT matter. An edge from each resource that names it SHALL carry the pointers. A folder of another type or location SHALL stay unsupported.

#### Scenario: Folder under a marker
- **WHEN** a user's own Application holds the `dial:file` value `files/<own bucket>/docs/` at `application_properties.kb`
- **THEN** the answer holds a node `{"id": <n>, "type": "folder", "url": "files/<own bucket>/docs/", "name": "docs", "origin": "private"}` and an edge from the Application to it with the pointers `["/application_properties/kb"]`

#### Scenario: Folder in dependencies
- **WHEN** an Application names `files/public/team/docs/` in `dependencies[0]`
- **THEN** the folder is a node with `origin` `public`, and the edge to it has the pointers `["/dependencies/0"]`

#### Scenario: Folder the caller may not read
- **WHEN** a user's own Application names a folder in another user's bucket that is not shared with them
- **THEN** the answer is `200`, the folder is a node with the encrypted bucket in its `url` and `origin` `private`, and an edge joins the Application to it

#### Scenario: Public folder whose rules do not allow the caller
- **WHEN** a user's Application names a folder of `public/` whose folder rules do not let the user read it
- **THEN** the folder is a node

#### Scenario: One folder named in several places
- **WHEN** two listed Applications both name `files/public/docs/`, and one of them names it at `dependencies/0` and at `dependencies/1`
- **THEN** the folder is one node, and two edges end in it, one with the pointers `["/dependencies/0", "/dependencies/1"]`

#### Scenario: Folder of a type or location that is not supported
- **WHEN** an Application names a Conversations folder, a Skills folder such as `skills/public/team/`, or the `platform/` folder `models/platform/team/`
- **THEN** no element is produced for it, and the log holds a record with the pointer and the reason `unsupported`

#### Scenario: Folder in icon_url
- **WHEN** an Application's `icon_url` is `files/public/icons/`
- **THEN** no element is produced for it

### Requirement: A folder is reported only from a body the caller may read
Core SHALL report a folder only when a listed resource that the caller may read names it. For an explicit admin, every listed resource counts. For any other caller, only a listed resource in `public/`, in their own bucket or in a bucket shared with them counts. A `platform/` or file-configuration entity that such a caller sees by roles, or an Interceptor, does not count. A folder named only by an entity that does not count SHALL NOT be reported and SHALL produce no log record.

#### Scenario: Folder named by a platform Model for a user
- **WHEN** a user's Application names a platform Model that the user's roles admit, and the Model names `files/public/docs/` in `dependencies[0]`
- **THEN** the Model is listed, no node is the folder, no edge starts at the Model for it, and the log holds no record about that reference

#### Scenario: Folder named by a platform Model for an admin
- **WHEN** an explicit admin lists a platform Application that names the same Model
- **THEN** the folder is a node, with an edge from the Model whose pointers are `["/dependencies/0"]`

#### Scenario: Folder named by a readable and by a platform resource
- **WHEN** a user's own Application and a platform Model that it names both name `files/public/docs/`
- **THEN** the folder is a node, and the only edge to it starts at the Application

### Requirement: A folder is never read
Core SHALL NOT read, list, expand or check for existence a folder that it reports, and SHALL NOT look up the caller's right on it, so the answer does not depend on what the folder holds. A reported folder SHALL produce no log record and SHALL have no outgoing edge.

#### Scenario: Folder that holds nothing
- **WHEN** an Application names `files/public/empty/` and no resource lies under it
- **THEN** the folder is a node

#### Scenario: No storage call and no permission lookup
- **WHEN** an Application names a folder
- **THEN** the walk asks the storage nothing about the folder and no permission lookup includes it

#### Scenario: No log record
- **WHEN** a platform Application that an explicit admin lists names a folder in `dependencies`
- **THEN** the log holds no record about that reference

## MODIFIED Requirements

### Requirement: url is the resource URL the caller can send back
`url` SHALL be the URL of the resource, in the form that the endpoint accepts as a root: for a resource in a user bucket the bucket is in its encrypted form, never the decrypted location. A deployment in `platform/` SHALL have its URL for every caller, and so SHALL an Interceptor and a schema. A folder SHALL have the URL of the folder, ending in `/`, with the bucket in the same form; the endpoint does not accept it as a root. `url` SHALL be `null` only for an entity of the file configuration, which has no path in the storage.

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

#### Scenario: Folder URL
- **WHEN** a folder in a user bucket is reported
- **THEN** its `url` holds the encrypted bucket and ends in `/`, and no field holds the decrypted bucket location or the user id

### Requirement: The walk follows Deployments and stops at the other types
Core SHALL examine the references of an Application, a Model, a ToolSet and an Interceptor it lists. It SHALL list an application type schema, a catalog schema, a File, a Skill and a Prompt and SHALL NOT examine their content. A reference to any other type or to an alias SHALL NOT produce an element. A reference to a folder SHALL produce an element only as the requirements on folders say.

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

### Requirement: An explicit admin walks public, platform and the file configuration
For a caller with explicit admin access (`access.admin.rules`), Core SHALL accept roots in `public/` and `platform/` and SHALL list dependencies in `public/`, in `platform/` and in the file configuration. It SHALL NOT check the `user_roles` of a deployment. In a user bucket Core SHALL apply the rule of a caller who is not an explicit admin: the admin's own bucket and what is shared with them, and admin standing SHALL NOT widen it. Any other location, such as a review bucket or an app bucket, SHALL be unsupported. A root there SHALL be refused with `400`, and the message SHALL name its index and say that it must be in `public/`, `platform/` or a user bucket.

#### Scenario: Platform dependency
- **WHEN** an explicit admin lists an Application that depends on the platform Model `m`
- **THEN** the Model is listed with the URL `models/platform/m`

#### Scenario: Restricted deployment
- **WHEN** a short name resolves to a deployment whose `user_roles` the admin does not hold
- **THEN** it is listed

#### Scenario: Admin's own bucket
- **WHEN** an explicit admin lists an Application in their own bucket that depends on a file in that bucket
- **THEN** the response is `200`, and both are listed with `origin` `private` and their URLs, and an edge joins them

#### Scenario: Application shared with the admin
- **WHEN** an explicit admin lists an Application that another user shared with them
- **THEN** the response is `200` and the Application is listed

#### Scenario: User bucket for an admin
- **WHEN** an explicit admin names a root, or a listed Application references a file, in another user's bucket that is not shared with the admin
- **THEN** a root is refused with `403`, the same whether it exists or not, and the message holds no submitted value; a reference produces no node and no edge, and the log holds no record about it

#### Scenario: Review bucket for an admin
- **WHEN** an explicit admin names an Application in a review bucket, or a listed Application references a resource there
- **THEN** a root is refused with `400`, the message names the index of the root, says that it must be in `public/`, `platform/` or a user bucket and holds no submitted value, and a reference produces no element

### Requirement: Any other caller walks what they may read
For a caller who is not an explicit admin, Core SHALL accept a root in the caller's own bucket, in a bucket shared with the caller, or in `public/`, when the caller may read it, and SHALL list a resource by URL only when the caller may read it. A resource that the caller may not read SHALL be left out without a trace: not read, not checked for existence, with no node, no edge and no change to the status. A folder is not decided by this rule: the requirements on folders say when it is reported.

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

### Requirement: A root is authorized before it is looked up
For a caller who is not an explicit admin, and for an explicit admin who names a root in a user bucket, Core SHALL answer `403` for a root the caller may not read, whether or not the resource exists, and SHALL answer `404` only for a root the caller may read and that does not exist. A root in `platform/` SHALL be refused with `403` for a caller who is not an explicit admin. A root that passed that check and no longer exists when the walk reads it, because it was deleted meanwhile, SHALL be answered with `404` too. An explicit admin SHALL be answered with `404` for a root in `public/` or `platform/` that does not exist.

#### Scenario: Another user's Application
- **WHEN** a user names an Application in a bucket that is not theirs and not shared with them
- **THEN** the response is `403`, the same whether the Application exists or not

#### Scenario: Missing root the caller may read
- **WHEN** a user names `applications/public/gone` that the folder rules let them read, and it does not exist
- **THEN** the response is `404`

#### Scenario: Missing root for an administrator
- **WHEN** an explicit admin names `applications/platform/gone` and it does not exist
- **THEN** the response is `404`

#### Scenario: Missing root in the admin's own bucket
- **WHEN** an explicit admin names an Application in their own bucket that does not exist
- **THEN** the response is `404`

#### Scenario: Platform root
- **WHEN** a user names `applications/platform/x`
- **THEN** the response is `403`

#### Scenario: Root deleted after the access check
- **WHEN** a root passes the access check and is gone when the walk reads it
- **THEN** the response is `404`, with the same message as for a root that never existed

### Requirement: A walk that reaches more resources than the limit is refused with 400
Core SHALL count the distinct resources that the roots reach, the roots included and whether or not a resource exists or may be read, and SHALL answer `400` as soon as a resource it has read names one more than the limit, before any target of that resource is read, checked or authorized. A folder SHALL NOT count, because it is never read. The limit is `dependencyList.maxResources`, 1000 by default, and Core SHALL not start when it is below 1. The message SHALL name the limit and hold no submitted value, and no partial graph SHALL be answered.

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

#### Scenario: Folders do not count
- **WHEN** the limit is 1 and the root names 3 folders
- **THEN** the response is `200` and `nodes` holds the root and the 3 folders

#### Scenario: Limit left at its default
- **WHEN** `dependencyList.maxResources` is not set
- **THEN** the limit is 1000

#### Scenario: Limit below 1
- **WHEN** `dependencyList.maxResources` is 0 or negative
- **THEN** Core does not start, because every request would be refused

### Requirement: A resource is one node, in the order reached
Every resource the walk lists SHALL be exactly one node, however many paths, reference forms, cycles or roots reach it, and so SHALL every folder it reports. `id` SHALL be the position of the node in `nodes`, counted from 0, and is meaningful in one answer only. The roots come first, in the order of the request, then the other resources breadth first in the order reached, then the folders, ordered by `url` as text, character by character. A folder SHALL NOT change the id of a resource node. A resource SHALL be read once.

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

#### Scenario: Folders come after the resources
- **WHEN** a root names `files/public/b/` in `dependencies[0]`, the existing file `files/public/x.png` in `dependencies[1]` and `files/public/a/` in `dependencies[2]`
- **THEN** `nodes` lists the root, `x.png`, `files/public/a/` and `files/public/b/` in that order, and the root and `x.png` have the ids they have when the root names no folder

### Requirement: A node holds its id, type, url, name and origin
A node SHALL hold `id`, `type`, `url`, `name` and `origin`, and no other field. `type` SHALL be one of `application`, `model`, `toolset`, `interceptor`, `application-type-schema`, `catalog-schema`, `file`, `skill`, `prompt` or `folder`. `name` SHALL be the name of the resource: the last segment of its path, the name of a deployment of the file configuration, and the digest of its `$id` for a schema of the file configuration, which has no path. For a folder it SHALL be the last segment of its path without the `/`, and empty for the root folder of a bucket.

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

#### Scenario: Folder
- **WHEN** `files/public/team/docs/` is reported
- **THEN** its node is `{"id": <n>, "type": "folder", "url": "files/public/team/docs/", "name": "docs", "origin": "public"}`

#### Scenario: Root folder of a bucket
- **WHEN** an Application names `files/public/`
- **THEN** its node has `type` `folder`, `url` `files/public/` and `name` the empty string
