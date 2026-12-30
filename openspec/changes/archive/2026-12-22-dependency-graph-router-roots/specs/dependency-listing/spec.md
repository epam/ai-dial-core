# Spec Delta

## MODIFIED Requirements

### Requirement: The request names the roots
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, a Model, an Interceptor, a Router or a ToolSet, not a folder. An entity that only `aidial.config.json` defines has no URL and cannot be named. The same resource named twice SHALL be listed once.

#### Scenario: Root named twice
- **WHEN** the same Application is named twice in `resources`
- **THEN** `roots` holds one id for it and `nodes` holds it once

#### Scenario: Several roots
- **WHEN** `resources` names two Applications
- **THEN** `roots` holds two ids, in the order of the request

#### Scenario: Model as a root
- **WHEN** an explicit admin names `models/platform/m`, whose `interceptors` names the Interceptor `i`
- **THEN** `roots` is `[0]`, node `0` has `type` `model`, and `edges` holds the edge from the Model to the Interceptor with the pointer `/interceptors/0`

#### Scenario: Interceptor as a root
- **WHEN** an explicit admin names `interceptors/platform/i`, whose `dependencies` names the platform Model `m`
- **THEN** node `0` has `type` `interceptor` and `edges` holds the edge from it to the Model with the pointer `/dependencies/0`

#### Scenario: ToolSet as a root
- **WHEN** a caller names `toolsets/public/t`, whose `icon_url` names an existing public file, and the caller may read the ToolSet
- **THEN** node `0` has `type` `toolset` and `edges` holds the edge from it to the file with the pointer `/icon_url`

#### Scenario: Entity of the file configuration
- **WHEN** an explicit admin names `models/platform/fm` and the Model `fm` is defined only by `aidial.config.json`
- **THEN** the response is `404`, because there is no stored resource at that URL

#### Scenario: Router as a root
- **WHEN** an explicit admin names `routers/platform/r`, whose `resource_dependencies` holds a delegated link to `models/platform/m`, a Model that exists
- **THEN** `roots` is `[0]`, node `0` has `type` `router`, and `edges` holds the edge from the Router to the Model with the pointer `/resource_dependencies/0/target/url`

### Requirement: An invalid request is refused with 400
Core SHALL answer `400` for an empty or whitespace-only body, a body that is not valid JSON (text after the JSON included), a field other than `resources`, a missing or empty `resources`, more than 100 items in `resources`, a field other than `url` in an item (a `type` included), a URL that does not parse, a URL of a type that cannot be a root, and a folder. The message SHALL name at most `resources` or the index of an item and say what is wrong with it, and SHALL hold no submitted value.

#### Scenario: Body that is not a selection
- **WHEN** a caller sends no body, a body of only whitespace, a body that is not valid JSON, or `{"resources":[]}`
- **THEN** the response is `400`

#### Scenario: Text after the JSON
- **WHEN** a valid selection is followed by other text
- **THEN** the response is `400` and the message does not contain that text

#### Scenario: Too many roots
- **WHEN** `resources` holds 101 items, whoever the caller is
- **THEN** the response is `400`, no root is read, and the message names `resources` and the limit of 100 and holds no submitted value

#### Scenario: Field that is not part of the request
- **WHEN** the body holds a field besides `resources`, for example `"extra":"sk-abc123"`, or an item holds a `type`
- **THEN** the response is `400` and the message does not contain the submitted value

#### Scenario: Root that is not an Application
- **WHEN** an item's URL names a Prompt, a File, a Skill, a schema or a folder, which are not among the types that can be a root
- **THEN** the response is `400`, the message says that the item must be an Application, a Model, an Interceptor, a Router or a ToolSet, and it does not contain the URL

### Requirement: The walk follows Deployments and stops at the other types
Core SHALL examine the references of an Application, a Model, a Router, a ToolSet and an Interceptor it lists. It SHALL list an application type schema, a catalog schema, a File, a Skill and a Prompt and SHALL NOT examine their content. A reference to any other type or to an alias SHALL NOT produce an element. A reference to a folder has its own requirement.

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
- **WHEN** an Application names a Project, a Conversation or an Alias
- **THEN** no element is produced for it

#### Scenario: Router named by a Deployment
- **WHEN** a root Application names the platform Router `r` in `dependencies` by its short name, and the `icon_url` of `r` is `files/public/a/t.png`
- **THEN** the Router, with `type` `router`, and the File are listed, and the Router is not a root

### Requirement: A stored body that cannot be bound to its type
A stored Deployment whose body is not a JSON object, or does not bind to the entity of its type, SHALL end the walk with `500` when it is a root, and SHALL be listed with no references followed when it is a dependency. A log record SHALL name the resource and nothing of the body, and the answer to a root SHALL hold neither the resource nor any part of the body. Core SHALL keep no exception cause, because the message of the parser can quote a value of the body.

#### Scenario: Root with an unreadable body
- **WHEN** a root's stored body is `{ sk-abc123 not json`
- **THEN** the response is `500`, a log record names the root, and neither the message nor a log line holds `sk-abc123`

#### Scenario: Dependency with an unreadable body
- **WHEN** an Application names a dependency whose stored body cannot be bound
- **THEN** the answer is `200`, the dependency is listed, nothing it refers to is listed through it, and the log holds one WARN record with its key

#### Scenario: Body with a field that its type does not have
- **WHEN** a Model body holds a field that a Model does not have, such as `application_type_schema_id`, and names an Application in `dependencies`
- **THEN** the Model is listed, neither the field nor the Application is read as a reference, and the log holds one WARN record with its key

#### Scenario: Unreadable body in a user bucket
- **WHEN** the root is in a user bucket and its stored body cannot be bound
- **THEN** the response is `500`, the log record is at DEBUG and no WARN record is written for it

### Requirement: References come from fixed fields and schema markers
For every Deployment it examines, Core SHALL find references in `interceptors`, `dependencies`, `catalog_schema_id`, `icon_url` and the values under `dial:resource` and `dial:file` markers of `catalog_properties`. For an Application or a Router it SHALL also examine `application_type_schema_id` and the markers of `application_properties`. It SHALL NOT examine `function.source_folder`, `user_roles`, `interfaces.*.translator` or inline `routes`.

#### Scenario: Fixed fields of an Application
- **WHEN** an Application has `application_type_schema_id`, `interceptors: ["i1"]` and `dependencies` with a platform Model URL
- **THEN** the schema, `i1` and the Model are listed when they exist

#### Scenario: Marker in application properties
- **WHEN** an `application_properties` value under a `dial:file` marker names `files/public/a/logo.svg`, and the file exists
- **THEN** the file is listed

#### Scenario: Fields that are not examined
- **WHEN** an Application sets `function.source_folder` and `user_roles`
- **THEN** no element is produced from them

#### Scenario: Schema id of a Model
- **WHEN** a Model body holds a field that looks like `application_type_schema_id`
- **THEN** it is not read as a reference

#### Scenario: Fixed fields of a Router
- **WHEN** a Router has `application_type_schema_id` that names a platform schema, `dependencies` with a platform Model URL, and a `dial:resource` value that names a Model in `application_properties.model`
- **THEN** the schema and both Models are listed when they exist, with the pointers `/application_type_schema_id`, `/dependencies/0` and `/application_properties/model`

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

#### Scenario: Platform Router
- **WHEN** a short name is held only by a platform Router blob that the merged configuration holds
- **THEN** the Router is listed with its `routers/platform/` URL

### Requirement: A URL-form reference names the stored resource
A reference in URL form, such as `applications/platform/x`, SHALL be taken as the stored resource that its type, bucket and name identify, whatever the merged configuration holds under the same short name, except the target of a delegated link. A target that does not exist SHALL NOT be listed, and neither SHALL a platform blob that the merged configuration skipped as invalid, as it is not when reached by its short name. A selected root is examined in either case.

#### Scenario: URL form beside a Model of the same name
- **WHEN** an Application's `dependencies` names `applications/platform/x` and a Model holds the short name `x`
- **THEN** the Application `x` is listed and the Model is not

#### Scenario: URL form of a skipped platform blob
- **WHEN** an Application's `dependencies` names `applications/platform/x` by URL and the merged configuration skipped that blob as invalid
- **THEN** nothing is listed for it and its references are not followed

#### Scenario: Skipped platform Model as a root
- **WHEN** an explicit admin names `models/platform/x` as a root, the merged configuration skipped that blob as invalid, and its `dependencies` names the platform Interceptor `i`
- **THEN** the Model is the root and is listed with the edge to `i`, while the same Model reached as a dependency by an Application is not listed

### Requirement: A caller sees the deployments their roles allow and the interceptors
For a caller who is not an explicit admin, Core SHALL list a Model, an Application, a Router or a ToolSet of the configuration that a short name or a platform URL resolves to only when the deployment's `user_roles` admit the caller, and SHALL follow the references of a listed deployment. It SHALL list an Interceptor and follow it. A deployment in `platform/` SHALL have its URL, as it has for an admin; an entity that only the file configuration defines SHALL be a node with `url` null.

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

#### Scenario: Router and its roles
- **WHEN** a user's Application names a platform Router, once whose `user_roles` the user holds and once whose `user_roles` the user does not hold
- **THEN** the first Router is listed with its `routers/platform/` URL and its references are followed, and the second is neither listed nor followed

### Requirement: A short name that several platform blobs hold admits no caller by roles
For a caller who is not an explicit admin, Core SHALL NOT list a `platform/` Model, Application, Router or ToolSet whose short name more than one platform blob holds, and SHALL NOT follow it, because the roles that decide are those of the entity that the configuration holds under the short name, and which of those blobs that entity is, is not established.

#### Scenario: Short name held by two blobs
- **WHEN** a user's Application names, by URL, the Model `restricted/m` whose `user_roles` the user does not hold, and the blob `open/m` of the same short name is the one that the configuration holds
- **THEN** neither blob is listed for the user and neither is followed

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
- **THEN** the response is `400` in both cases, the message names the index of the root, says `must be in public/, platform/ or a bucket you may read`, and holds no submitted value, and nothing is read

#### Scenario: Review bucket for an admin
- **WHEN** an explicit admin names a root, or an Application references a resource, in a review bucket
- **THEN** a root is refused with `400`, the message names the index of the root and holds no submitted value, and a reference produces no element

#### Scenario: Bucket of a user whose id contains publications
- **WHEN** an explicit admin names a root in the bucket of another user whose id contains `publications`
- **THEN** the response is `400`, because `PublicationService.isReviewBucket`, the rule that grants an admin the right to read a review copy, takes that bucket for one

#### Scenario: Folder in a user bucket for an admin
- **WHEN** a body that an explicit admin may list names a folder in another user's bucket
- **THEN** the folder is a node, as for any caller, whatever the admin's right on it

#### Scenario: Roots of every type for an admin
- **WHEN** an explicit admin names `applications/platform/a`, `models/platform/m`, `interceptors/platform/i`, `routers/platform/r` and `toolsets/public/t`
- **THEN** the response is `200`, `roots` holds five ids in the order of the request, and each root node has the `type` of its resource

#### Scenario: ToolSet in a user bucket for an admin
- **WHEN** an explicit admin names a ToolSet in another user's bucket that is not shared with them
- **THEN** the response is `400` and the message says that it must be in `public/`, `platform/` or a bucket you may read

### Requirement: A root is authorized before it is looked up
For a caller who is not an explicit admin, Core SHALL answer `403` for a root the caller may not read, whether or not the resource exists, and SHALL answer `404` only for a root the caller may read and that does not exist. A root in `platform/` SHALL be refused with `403`, whatever its type. A root that passed that check and no longer exists when the walk reads it (deleted meanwhile) SHALL be answered with `404` too. An explicit admin SHALL be answered with `404` for a root that does not exist.

#### Scenario: Another user's Application
- **WHEN** a user names an Application in a bucket that is not theirs and not shared with them
- **THEN** the response is `403`, the same whether the Application exists or not

#### Scenario: Missing root the caller may read
- **WHEN** a user names `applications/public/gone` that the folder rules let them read, and it does not exist
- **THEN** the response is `404`

#### Scenario: Missing root for an administrator
- **WHEN** an explicit admin names `applications/platform/gone` and it does not exist
- **THEN** the response is `404`

#### Scenario: Platform root
- **WHEN** a user names `applications/platform/x`
- **THEN** the response is `403`

#### Scenario: Root deleted after the access check
- **WHEN** a root passes the access check and is gone when the walk reads it
- **THEN** the response is `404`, with the same message as for a root that never existed

#### Scenario: Platform Model or Interceptor for a user
- **WHEN** a user names `models/platform/m` or `interceptors/platform/i`
- **THEN** the response is `403`, the same whether the resource exists or not

#### Scenario: Model in a user bucket
- **WHEN** a user names a Model in a user bucket, which no Model can be in
- **THEN** the response is `403`

#### Scenario: Missing ToolSet the caller may read
- **WHEN** a user names `toolsets/public/gone` that the folder rules let them read, and it does not exist
- **THEN** the response is `404` and the message is `A selected resource does not exist`

#### Scenario: Platform Router for a user
- **WHEN** a user names `routers/platform/r`
- **THEN** the response is `403`, the same whether the resource exists or not

### Requirement: A root in a location that does not hold its type is refused
Core SHALL refuse a root whose type is not kept in the location of its URL, such as a Model, an Interceptor or a Router in `public/`. An explicit admin SHALL be answered with `400` and a message that names the index of the root and says that the location does not hold its type, with no submitted value. Any other caller SHALL be answered with `403`, the same whether or not the resource exists.

#### Scenario: Model in public for an admin
- **WHEN** an explicit admin names `models/public/m`
- **THEN** the response is `400` and the message is `resources[0] is in a location that does not hold its type`, not the message about `public/` or `platform/`

#### Scenario: Interceptor in public for an admin
- **WHEN** an explicit admin names `applications/platform/a` and then `interceptors/public/i`
- **THEN** the response is `400` and the message is `resources[1] is in a location that does not hold its type`

#### Scenario: Model in public for another caller
- **WHEN** a user names `models/public/m`
- **THEN** the response is `403`, the same whether or not the resource exists

#### Scenario: Router in public for an admin
- **WHEN** an explicit admin names `routers/public/r`
- **THEN** the response is `400` and the message is `resources[0] is in a location that does not hold its type`

### Requirement: A node holds its id, type, url, name and origin
A node SHALL hold `id`, `type`, `url`, `name` and `origin`, and no other field. `type` SHALL be one of `application`, `model`, `router`, `toolset`, `interceptor`, `application-type-schema`, `catalog-schema`, `file`, `skill` or `prompt`. `name` SHALL be the name of the resource: the last segment of its path, the name of a deployment of the file configuration, and the digest of its `$id` for a schema of the file configuration, which has no path.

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

#### Scenario: Router
- **WHEN** `routers/platform/r` is listed
- **THEN** its node is `{"id": <n>, "type": "router", "url": "routers/platform/r", "name": "r", "origin": "platform"}`

### Requirement: A pointer addresses the entity in its normalized form
A pointer SHALL use the names `application_type_schema_id`, `icon_url`, `catalog_schema_id`, `application_properties`, `catalog_properties`, `interceptors`, `dependencies` and `resource_dependencies` (with `target` and `url` below it), whichever spelling the stored body uses. For an entity of the file configuration it SHALL address the entity itself, not the file that holds it.

#### Scenario: Body that spells a field in camel case
- **WHEN** a stored Application has `iconUrl` and names an existing file in it
- **THEN** the pointer of the edge is `/icon_url`

#### Scenario: Entity of the file configuration
- **WHEN** an Interceptor of `aidial.config.json` names a Model in its `dependencies`
- **THEN** the pointer of the edge is `/dependencies/0`, and not a pointer that starts with `/interceptors/` and the name of the Interceptor

#### Scenario: Delegated link of a Router
- **WHEN** a Router names a Model in the `target.url` of its first `resource_dependencies` entry
- **THEN** the pointer of the edge is `/resource_dependencies/0/target/url`

## ADDED Requirements

### Requirement: A delegated link of a Router names a deployment by its type and name
Core SHALL follow each delegated link of `resource_dependencies` of a Router by its `target.url`, of the form `<models|applications|routers>/platform/<name>`. The target is the deployment of that type and name, found as a short name of that type is, so one that only `aidial.config.json` defines is a node with `url` null. A target that no entity holds, one skipped as invalid and one of unknown origin SHALL NOT be followed. A link to an alias, or a URL of another form, SHALL NOT be followed.

#### Scenario: Link to a platform Model
- **WHEN** an explicit admin lists the platform Router `r`, whose `resource_dependencies[0].target.url` is `models/platform/m`, and the platform blob of `m` exists
- **THEN** the Model is listed with the URL `models/platform/m`, and the edge from the Router has the pointer `/resource_dependencies/0/target/url`

#### Scenario: Link to a Model that only the file defines
- **WHEN** a link names `models/platform/fm` and only `aidial.config.json` defines the Model `fm`
- **THEN** the Model is a node with `url` null and `origin` `file`, although no blob lies at that URL

#### Scenario: Link to a Model that was skipped
- **WHEN** a link names `models/platform/bad` and the merged configuration skipped that blob as invalid
- **THEN** no node and no edge is produced, and the answer is `200`

#### Scenario: Link to an alias
- **WHEN** a link names `aliases/platform/a` or `aliases/public/a`
- **THEN** no node and no edge is produced, the answer is `200`, and the log holds one record with the reason `unsupported`

#### Scenario: Link of another form or below a folder
- **WHEN** a link names `models/platform/team/gpt`, a path below a folder, or `toolsets/platform/t`, or `models/public/m`
- **THEN** no node and no edge is produced, the answer is `200`, and the log holds one record with the reason `unsupported` for each

#### Scenario: Link to a deployment that nothing holds
- **WHEN** a link names `models/platform/gone` and no entity of that name exists
- **THEN** no node and no edge is produced, and the log holds one record with the reason `missing`

#### Scenario: Link to a Router
- **WHEN** the Router `r1` links `routers/platform/r2` and `r2` links `routers/platform/r1`
- **THEN** each Router is one node, and `edges` holds the edge from `r1` to `r2` and the edge from `r2` to `r1`

#### Scenario: Two links to one target
- **WHEN** a Router links the same Model in its entries `0` and `1`
- **THEN** one edge ends in the Model, with the pointers `/resource_dependencies/0/target/url` and `/resource_dependencies/1/target/url`

#### Scenario: Targets that a caller may not see
- **WHEN** a user's Application names a Router that the user's roles admit, and the Router links two platform Models, of which the user's roles admit one
- **THEN** the Router and the admitted Model are listed with the edge between them, and the other Model is neither listed nor followed

### Requirement: The links of a Router are counted before they are classified
Core SHALL count the entries of `resource_dependencies` of a Router with the references of the walk before it classifies any of them, as it counts the entries of `interceptors` and `dependencies`.

#### Scenario: Declared links are counted first
- **WHEN** the limit of references is 2 and a Router declares 4 links, of which 3 name a Model that does not exist
- **THEN** the response is `400`, nothing that the links name is checked, and the log holds no record about those links

### Requirement: An entry of a Router that is not a delegated link is not a reference
Core SHALL treat an entry of `resource_dependencies` of a Router as a reference only when its `delegate` is true. Any other entry, a star entry included, SHALL produce no node, no edge and no log record.

#### Scenario: Entry that is not a delegated link
- **WHEN** a stored Router holds an entry that names `models/platform/m` and has no `delegate`, and an entry for `*` with `delegate` false
- **THEN** no node and no edge is produced for them, the answer is `200`, and the log holds no record about them
