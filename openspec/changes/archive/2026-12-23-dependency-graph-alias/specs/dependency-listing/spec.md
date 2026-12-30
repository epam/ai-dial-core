## MODIFIED Requirements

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
- **THEN** the response is `400`, the message says that the item must be an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet, and it does not contain the URL

### Requirement: The walk follows Deployments and stops at the other types
Core SHALL examine the references of an Application, a Model, a Router, a ToolSet, an Alias and an Interceptor it lists. It SHALL list an application type schema, a catalog schema, a File, a Skill and a Prompt and SHALL NOT examine their content. A reference to any other type SHALL NOT produce an element. A reference to a folder has its own requirement.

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
- **WHEN** an Application names a Project, a Conversation or a Plugin
- **THEN** no element is produced for it

#### Scenario: Router named by a Deployment
- **WHEN** a root Application names the platform Router `r` in `dependencies` by its short name, and the `icon_url` of `r` is `files/public/a/t.png`
- **THEN** the Router, with `type` `router`, and the File are listed, and the Router is not a root

#### Scenario: Alias named by a Deployment
- **WHEN** a root Application names the platform Alias `fast` in `dependencies` by its short name, and `fast` targets `models/m`, a Model that exists
- **THEN** the Alias, with `type` `alias`, and the Model are listed, the Alias is not a root, and `edges` holds the edge from the Alias to the Model with the pointer `/target/path`

### Requirement: References come from fixed fields and schema markers
For every Deployment it examines but an Alias, Core SHALL find references in `interceptors`, `dependencies`, `catalog_schema_id`, `icon_url` and the values under `dial:resource` and `dial:file` markers of `catalog_properties`. For an Application or a Router it SHALL also examine `application_type_schema_id` and the markers of `application_properties`. It SHALL NOT examine `function.source_folder`, `user_roles`, `interfaces.*.translator` or inline `routes`.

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

#### Scenario: Platform Alias
- **WHEN** a short name is held only by a platform Alias blob that the merged configuration holds
- **THEN** the Alias is listed with its `aliases/platform/` URL

### Requirement: A caller sees the deployments their roles allow and the interceptors
For a caller who is not an explicit admin, Core SHALL list a Model, an Application, a Router, an Alias or a ToolSet of the configuration that a short name or a platform URL resolves to only when the deployment's `user_roles` admit the caller, and SHALL follow the references of a listed deployment. It SHALL list an Interceptor and follow it. A deployment in `platform/` SHALL have its URL, as it has for an admin; an entity that only the file configuration defines SHALL be a node with `url` null.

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
For a caller who is not an explicit admin, Core SHALL NOT list a `platform/` Model, Application, Router, Alias or ToolSet whose short name more than one platform blob holds, and SHALL NOT follow it, because the roles that decide are those of the entity that the configuration holds under the short name, and which of those blobs that entity is, is not established.

#### Scenario: Short name held by two blobs
- **WHEN** a user's Application names, by URL, the Model `restricted/m` whose `user_roles` the user does not hold, and the blob `open/m` of the same short name is the one that the configuration holds
- **THEN** neither blob is listed for the user and neither is followed

### Requirement: A node holds its id, type, url, name and origin
A node SHALL hold `id`, `type`, `url`, `name` and `origin`, and no other field. `type` SHALL be one of `application`, `model`, `router`, `alias`, `toolset`, `interceptor`, `application-type-schema`, `catalog-schema`, `file`, `skill` or `prompt`. `name` SHALL be the name of the resource: the last segment of its path, the name of a deployment of the file configuration, and the digest of its `$id` for a schema of the file configuration, which has no path.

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

#### Scenario: Alias
- **WHEN** `aliases/platform/fast` is listed
- **THEN** its node is `{"id": <n>, "type": "alias", "url": "aliases/platform/fast", "name": "fast", "origin": "platform"}`

### Requirement: A pointer addresses the entity in its normalized form
A pointer SHALL use the names `application_type_schema_id`, `icon_url`, `catalog_schema_id`, `application_properties`, `catalog_properties`, `interceptors`, `dependencies`, `resource_dependencies` (with `target` and `url` below it) and, for an Alias, `target` (with `path` below it), whichever spelling the stored body uses. For an entity of the file configuration it SHALL address the entity itself, not the file that holds it.

#### Scenario: Body that spells a field in camel case
- **WHEN** a stored Application has `iconUrl` and names an existing file in it
- **THEN** the pointer of the edge is `/icon_url`

#### Scenario: Entity of the file configuration
- **WHEN** an Interceptor of `aidial.config.json` names a Model in its `dependencies`
- **THEN** the pointer of the edge is `/dependencies/0`, and not a pointer that starts with `/interceptors/` and the name of the Interceptor

#### Scenario: Delegated link of a Router
- **WHEN** a Router names a Model in the `target.url` of its first `resource_dependencies` entry
- **THEN** the pointer of the edge is `/resource_dependencies/0/target/url`

#### Scenario: Target of an Alias
- **WHEN** an Alias names a Model in its `target.path`
- **THEN** the pointer of the edge is `/target/path`

### Requirement: A delegated link of a Router names a deployment by its type and name
Core SHALL follow each delegated link of `resource_dependencies` of a Router by its `target.url`: `<models|applications|routers|aliases>/platform/<name>`, found by its type and name as a short name of that type is, so a target that only `aidial.config.json` defines is a node with `url` null; or `aliases/public/<name>`, a stored resource as a URL names one. A target that no entity holds, one skipped as invalid or of unknown origin, and a URL of another form SHALL NOT be followed.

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
- **WHEN** a Router links `aliases/platform/a` and `aliases/public/b`, and both aliases exist
- **THEN** both are listed, `a` found by name and `b` by its URL, with the pointers `/resource_dependencies/0/target/url` and `/resource_dependencies/1/target/url`, and no record `unsupported` is logged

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

### Requirement: The request names the roots
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet, not a folder. An entity that only `aidial.config.json` defines has no URL and cannot be named. The same resource named twice SHALL be listed once.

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

#### Scenario: Alias as a root
- **WHEN** an explicit admin names `aliases/platform/fast`, whose `target.path` is `models/m`, a Model that exists
- **THEN** `roots` is `[0]`, node `0` has `type` `alias`, and `edges` holds the edge from the Alias to the Model with the pointer `/target/path`

## ADDED Requirements

### Requirement: An Alias is followed to its target
Core SHALL follow the `target.path` of an Alias and its `icon_url`, and no other reference of it. A path `<models|applications|toolsets|routers>/<name>` names a deployment of the configuration and is found by its type and name, so one that only `aidial.config.json` defines is a node with `url` null; a path `<applications|toolsets>/<bucket>/<path>` names a stored resource, as a URL does. A path of another form, or that names nothing, SHALL NOT be followed.

#### Scenario: Target found by name
- **WHEN** a platform Alias `fast` has the target path `models/m` and the platform blob of `m` exists
- **THEN** the Model is listed with the URL `models/platform/m`, and the edge from the Alias has the pointer `/target/path`

#### Scenario: Target that only the file defines
- **WHEN** an Alias has the target path `models/fm` and only `aidial.config.json` defines the Model `fm`
- **THEN** the Model is a node with `url` null and `origin` `file`

#### Scenario: Target that is a stored resource
- **WHEN** an Alias has the target path `applications/public/team/a` and that Application exists
- **THEN** the Application is listed with that URL, and the edge has the pointer `/target/path`

#### Scenario: Target that does not exist
- **WHEN** an Alias has the target path `models/gone` and no entity of that name exists
- **THEN** no node and no edge is produced, the answer is `200`, and the log holds one record with the reason `missing`

#### Scenario: Target that is a Router
- **WHEN** an Alias has the target path `routers/r` and the platform Router `r` exists
- **THEN** the Router is listed, and the edge from the Alias has the pointer `/target/path`

#### Scenario: Fields of a Deployment that do not apply to an Alias
- **WHEN** the body of an Alias also holds `interceptors` and `dependencies` that name resources
- **THEN** no element is produced from them, and only `/target/path` and `/icon_url` give edges

### Requirement: A platform Alias and a public Alias are reached and seen differently
A platform Alias SHALL be found by its short name or its URL `aliases/platform/<name>`, and a caller who is not an admin SHALL see it when its own `user_roles` admit them, the roles of its target being decided on the target. A public Alias lies directly in `aliases/public/` and SHALL be reached by its URL only, as the merged configuration does not hold it; a caller who is not an admin SHALL see it when they may read it, whatever its `userRoles`.

#### Scenario: Alias without roles
- **WHEN** a user's Application names a platform Alias that has no `user_roles` and targets a Model whose `user_roles` the user does not hold
- **THEN** the Alias is listed and the Model is neither listed nor followed

#### Scenario: Platform Alias the roles do not admit
- **WHEN** a user's Application names a platform Alias whose `user_roles` the user does not hold
- **THEN** the Alias is neither listed nor followed

#### Scenario: Platform Alias that targets a resource of a user bucket
- **WHEN** a platform Alias targets `applications/<user bucket>/app`, which the configuration accepts for a platform alias and a stored alias does not
- **THEN** the Alias is listed, because a platform alias is read as the configuration reads it

#### Scenario: Public Alias by URL
- **WHEN** a user's Application names `aliases/public/fast` and the rules of its public folder allow the user to read it
- **THEN** the Alias is listed whatever its `userRoles`, with `origin` `public`, and its target is followed

#### Scenario: Public Alias in a folder
- **WHEN** an Application names `aliases/public/team/x` by URL, a body stored in a folder of `aliases/public/`
- **THEN** no element is produced, because an alias lies directly in `aliases/public/`

#### Scenario: Public Alias that Core ignores
- **WHEN** an Application names `aliases/public/x` by URL, and its body breaks the rules of a stored alias, for example a target that is a router
- **THEN** no element is produced and the log holds one record with the reason `missing`, because Core ignores such an alias at run time

#### Scenario: Public Alias by short name
- **WHEN** an Application names `fast` and only `aliases/public/fast` exists
- **THEN** no element is produced, because the name is held by no entity of the configuration

### Requirement: An Alias is a root by its home
Core SHALL accept a URL of an Alias as a root. A platform Alias (`aliases/platform/<name>`) is a root for an explicit admin only, as every root in `platform/`; any other caller is refused with `403`, whether or not it exists. A public Alias (directly in `aliases/public/`) is a root for a caller who may read it, whatever its `userRoles`. An Alias in a folder of `aliases/public/` or in a user bucket is not a root.

#### Scenario: Public Alias as a root
- **WHEN** a user names `aliases/public/fast`, whose `target.path` is `models/m`, and the user may read it
- **THEN** node `0` has `type` `alias` and `origin` `public`, whatever the `userRoles` of the Alias, and its target is followed

#### Scenario: Platform Alias for a user
- **WHEN** a user names `aliases/platform/fast`
- **THEN** the response is `403`, the same whether or not the resource exists

#### Scenario: Public Alias that does not exist
- **WHEN** a user names `aliases/public/gone`, which does not exist
- **THEN** the response is `404`

#### Scenario: Public Alias that Core ignores
- **WHEN** a caller names `aliases/public/x`, whose body breaks the rules of a stored alias, for example a target that is a router
- **THEN** the response is `404`, because Core ignores such an alias at run time

#### Scenario: Alias that only the file defines
- **WHEN** an explicit admin names `aliases/platform/fa` and only `aidial.config.json` defines the Alias `fa`
- **THEN** the response is `404`, because there is no stored resource at that URL

#### Scenario: Alias in a folder
- **WHEN** a caller names `aliases/public/team/x`
- **THEN** the request is refused: `400` for an explicit admin and `403` for any other caller

#### Scenario: Alias in a user bucket
- **WHEN** a caller names an Alias in a user bucket, which no Alias can be in
- **THEN** the request is refused: `400` for an explicit admin, whose message says that the location does not hold its type, and `403` for any other caller
