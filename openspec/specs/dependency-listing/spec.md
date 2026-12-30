# dependency-listing Specification

## Purpose
The graph of the resources that the selected roots (an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet) reach through their references: what the request and the answer look like, how a resource is identified as a node, how the references between resources are recorded as edges with their pointers, what the walk follows, the limits on resources and references, and what each kind of caller may see in the answer.

## Requirements

### Requirement: The dependency list is the list-dependencies operation of POST /v1/ops/resource
Core SHALL serve the list on `POST /v1/ops/resource/list-dependencies`, the operation of the route that serves `move`, `copy` and `subscribe`, and on no other path. The request body is required. A refusal or a failure SHALL be answered with its message as plain text.

#### Scenario: The route answers
- **WHEN** an authenticated user sends `POST /v1/ops/resource/list-dependencies` with a valid body
- **THEN** the response is `200` with `Content-Type: application/json`

#### Scenario: The former path is gone
- **WHEN** a caller sends `POST /v1/ops/dependency/list`
- **THEN** the route does not exist

#### Scenario: A message is plain text
- **WHEN** a caller names a root that does not exist
- **THEN** the response is `404` and its body is the message `A selected resource does not exist`, as plain text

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

### Requirement: A body larger than the limit is refused with 413
Core SHALL answer `413` to a request whose body is larger than 409600 bytes (100 items of 4 KiB), before it parses the body, and before it reads the body when the request declares its length. The message SHALL name the limit and SHALL hold no submitted value. A body of exactly the limit SHALL be served. A caller that holds a per-request key SHALL still be refused with `403` first.

#### Scenario: Declared length over the limit
- **WHEN** a request declares a `Content-Length` over the limit
- **THEN** the response is `413` and the body is not read

#### Scenario: Declared length that does not fit in 32 bits
- **WHEN** a request declares a `Content-Length` of `99999999999`
- **THEN** the response is `413` and the body is not read

#### Scenario: Body over the limit with no declared length
- **WHEN** a body sent in chunks turns out larger than the limit
- **THEN** the response is `413` with `Connection: close` as soon as the limit is passed, no more than the limit of the body is kept in memory, and the body is not parsed, so a body that would be a `400` for another reason is a `413`

#### Scenario: Body of exactly the limit
- **WHEN** the body is exactly 409600 bytes and otherwise valid
- **THEN** the response is `200`

### Requirement: A caller that holds a per-request key is refused
Core SHALL answer `403` to a caller that authenticates with a per-request key (an application, not a person), before it reads the body. Every other authenticated caller SHALL be served, and the caller's standing decides what the answer holds.

#### Scenario: Per-request key
- **WHEN** an application calls the endpoint with its per-request key and a valid body
- **THEN** the response is `403` and nothing about the roots is disclosed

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

### Requirement: A leaf is checked for existence only
For an application type schema, a catalog schema, a File, a Skill and a Prompt, Core SHALL check that the resource exists and SHALL NOT read its body. A resource that does not exist SHALL NOT be listed.

#### Scenario: Missing File
- **WHEN** an Application's `icon_url` names `files/public/a/gone.png` and no such file exists
- **THEN** the answer is `200` and holds no element for it

### Requirement: A stored body that cannot be bound to its type
Except for a public Alias, a stored Deployment whose body is not a JSON object or cannot bind to its type SHALL fail a root with `500`, or be listed without references as a dependency. Core SHALL log only its key, return no body value and keep no exception cause. An invalid public Alias SHALL instead be missing: `404` as a root, or omitted as a dependency with a `missing` record under its referrer and pointer. This rule wins even for a non-JSON or unbound public Alias body.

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

#### Scenario: Public Alias with an unreadable body as a root
- **WHEN** a caller who may read it names `aliases/public/x` as a root, and its stored body is not JSON, is not a JSON object or cannot be bound to an Alias
- **THEN** the response is `404` with `A selected resource does not exist`, and neither the response nor the dependency-list log holds any part of the body

#### Scenario: Public Alias with an unreadable body as a dependency
- **WHEN** an Application names `aliases/public/x` by URL, and its stored body is not JSON, is not a JSON object or cannot be bound to an Alias
- **THEN** the answer is `200`, the Alias is not listed, no edge ends in it, and the log holds one record with the reason `missing` under the Application and its reference pointer, with nothing of the Alias body

### Requirement: Any other failure is answered with 500 and logged by its class
A failure of the request that is not an HTTP error SHALL be answered with `500` and SHALL be logged at ERROR with the class of the error only, because the message of an error can quote a value.

#### Scenario: Failure of another kind
- **WHEN** the walk fails with an error that is not an HTTP error, whose message holds a value
- **THEN** the response is `500` and the log holds one ERROR record with the class of the error, no message and no stack trace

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

### Requirement: A reference value is classified in a fixed order
Core SHALL classify a value of `dependencies`, of a marker or of `icon_url` in this order: a blank value is malformed; an absolute URL is external and is never fetched; a value without `/` is a short name, which is only looked up by name; a value with an empty, `.` or `..` path segment, also percent-encoded, is malformed and never read; a value that parses as a resource URL names its resource; any other value is malformed.

#### Scenario: External URL
- **WHEN** a marked value is `https://example.com/x`
- **THEN** nothing is fetched and no element is produced

#### Scenario: Unsafe path
- **WHEN** a reference is `files/public/a/../b` or `files/public/a/%2e%2e/b`
- **THEN** nothing is read and no element is produced

#### Scenario: icon_url
- **WHEN** `icon_url` is `files/public/a/icon.png` and the file exists
- **THEN** the file is listed; for an absolute URL or for any other value no element is produced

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

### Requirement: A name that cannot be placed is not followed
Core SHALL NOT follow a short name that no entity holds, that more than one Deployment type holds, or whose origin the file configuration, the platform blob and the skipped-entity records do not establish. It SHALL NOT choose a candidate by map order or type priority. A skipped entity SHALL NOT make a name ambiguous and SHALL NOT be listed.

#### Scenario: Name that nothing holds
- **WHEN** a marked value is a short name that no entity holds
- **THEN** no element is produced and the answer is `200`

#### Scenario: Name held by two types
- **WHEN** an Application and a Model of one name are both held
- **THEN** a reference by that name produces no element

#### Scenario: Skipped entity of another type
- **WHEN** an Application holds a short name and a Model of that name was skipped as invalid
- **THEN** the name resolves to the Application

### Requirement: A platform blob wins over a file entity of the same name
When a valid platform blob and an entity of the file configuration share a type and a name (for a schema, the `$id`), Core SHALL list the platform blob by its `platform/` URL and SHALL NOT list the file entity. A file entity that no valid blob replaces SHALL be listed as a node with `url` null and `origin` `file`.

#### Scenario: Blob and file entity share a name
- **WHEN** a valid platform Model blob and a file Model share a short name
- **THEN** one node is listed, with the `platform/` URL

#### Scenario: File entity that no blob replaces
- **WHEN** a file entity has no platform blob of its type and name
- **THEN** it is listed as a node with `url` null and `origin` `file`

### Requirement: A schema is located by its $id
A schema SHALL be identified by its body `$id`; its blob name is arbitrary. For `application_type_schema_id` and `catalog_schema_id` Core SHALL find the platform blobs of the schema type by the `$id` in the platform blob paths that the configuration store publishes, and then apply the origin rules of a short name. A full rebuild SHALL fill the paths as it reads the blobs. A write of one entity SHALL leave the paths of the other types as they are; the next reader SHALL scan the type written.

#### Scenario: Blob name differs from the schema id
- **WHEN** an Application's `application_type_schema_id` names a schema whose platform blob has another name
- **THEN** the schema is located by its `$id` and listed

#### Scenario: Paths of a rebuild
- **WHEN** the store has rebuilt its configuration and a walk names an application type schema and a catalog schema
- **THEN** the walk lists no platform schema blob and reads none

#### Scenario: Write of an entity of another type
- **WHEN** a Model is written and a walk then names a schema
- **THEN** the walk lists no platform schema blob

#### Scenario: Write of a schema
- **WHEN** a schema is written and two walks then name it
- **THEN** the platform blobs of that schema type are listed once, by the first walk

### Requirement: A remote application type schema is kept for 30 seconds and read with local references only
To evaluate a schema that declares `dial:applicationTypeSchemaEndpoint`, Core SHALL request it from that endpoint through the existing schema download, never from the request, and SHALL NOT change what request processing later sees. Core SHALL keep the document for 30 seconds without requesting it again, and SHALL NOT keep a failed request. Core SHALL refuse every `$ref` that is not local to the document.

#### Scenario: Request and kept document
- **WHEN** a walk touches an Application whose type schema declares an endpoint
- **THEN** Core requests the schema during the walk, and a second walk within 30 seconds evaluates the document that was kept, without a request

#### Scenario: Remote reference
- **WHEN** a runner document contains a `$ref` to `http://...`, `file:...` or `classpath:...`
- **THEN** nothing is fetched through it and the schema is unusable

### Requirement: A schema that cannot be evaluated does not fail the walk
A failed request, a non-success status, a document that is not a JSON object, a refused `$ref` or a schema that cannot be built SHALL make the references that depend on it unreliable. Core SHALL log that, go on, and answer `200` with what it could resolve. It SHALL NOT write the endpoint, the response body, a header or an exception message to a log.

#### Scenario: Runner fails
- **WHEN** the runner does not answer within 5 seconds or answers with a non-success status
- **THEN** the answer is `200` and holds the elements that do not depend on the schema

#### Scenario: Log of a failed download
- **WHEN** the download fails with an exception whose message contains the host
- **THEN** neither the message nor the endpoint is in any log line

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

### Requirement: A finding about a user's own resource is not written for the operator
When the resource that holds a reference that is not followed is in a user bucket, its log record SHALL be at DEBUG, because the user wrote the reference and the operator is not the one to fix it. A resource of `public/`, `platform/` or the file configuration SHALL keep the level of the previous requirement, whoever reached it.

#### Scenario: Finding in a user's own Application
- **WHEN** an Application in a user bucket names a dependency that does not exist
- **THEN** the log record is at DEBUG, and no WARN record is written for it

#### Scenario: Finding in a platform resource reached from a user's Application
- **WHEN** a user's Application names a platform Model, and that Model names a dependency that does not exist
- **THEN** the log record about the Model is at WARN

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

#### Scenario: Own ToolSet as a root
- **WHEN** a user names a ToolSet in their own bucket that depends on a file in that bucket
- **THEN** both are listed, each with its URL, and an edge joins them

#### Scenario: Public ToolSet as a root
- **WHEN** a user names `toolsets/public/t` and the rules of its public folder allow them to read it
- **THEN** the response is `200` and node `0` is the ToolSet, whatever its `user_roles`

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

### Requirement: Only the caller's own standing widens the list
For a caller who is not an explicit admin, Core SHALL decide the right to read a resource from the caller's own bucket, the resources shared with the caller and the public folder rules only. The standing of a global reader and the grants of a calling key SHALL NOT widen the list.

#### Scenario: Global reader
- **WHEN** a caller who holds only global-reader access lists an Application that depends on a platform Model their roles do not admit
- **THEN** the Model is not listed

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

### Requirement: The walk takes no bucket lock and holds no lock on the configuration
Core SHALL NOT take a bucket lock for the walk, so a write of an administered resource SHALL NOT wait for it on a bucket lock and SHALL NOT make it fail. Core SHALL read the merged and the file configuration it came from, the skipped-entity records and the platform blob paths of one publication in one piece and SHALL NOT take a lock for that, so a rebuild or an apply in progress does not delay a walk. The list is not a snapshot: a write that lands while it runs may or may not be in it.

#### Scenario: Concurrent admin write
- **WHEN** an admin write that takes the bucket locks runs while a walk is in progress
- **THEN** neither waits for the other, and the walk answers `200`

#### Scenario: Configuration publication in progress
- **WHEN** a walk starts while a configuration publication (a rebuild, an apply, or the write or delete of one entity) is in progress
- **THEN** the walk does not wait for it, answers `200`, and works on the state of the last publication that has finished

#### Scenario: One publication
- **WHEN** a walk reads the configuration while publications go on
- **THEN** the merged configuration, the file-sourced configuration, the skipped-entity records and the platform blob paths that it uses are of one publication

#### Scenario: File reloaded before the rebuild
- **WHEN** the file configuration has been reloaded and the rebuild that follows it has not finished, and a walk starts
- **THEN** the walk pairs the merged configuration with the file configuration that it was merged from, not with the reloaded one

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
`roots` SHALL hold the node id of each distinct requested resource, in the order of the request. A root SHALL be a node. A root that another root references SHALL be one node, and the edge to it SHALL be an edge like any other.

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
Every resource the walk lists SHALL be exactly one node, however many paths, reference forms, cycles or roots reach it. `id` SHALL be the position of the node in `nodes`, counted from 0, and is meaningful in one answer only. The roots come first, in the order of the request, then the other resources breadth first in the order reached. A folder is the exception: it comes right after the first resource that names it, even between two roots. A resource SHALL be read once.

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

#### Scenario: Folder between roots
- **WHEN** a request names Applications `a` and `b`, and `a` depends on folder `d`
- **THEN** `nodes` lists `a`, `d`, `b` in that order and `roots` is `[0, 2]`, so the roots are found by `roots`, not as the first nodes

#### Scenario: Folder ahead of a sibling
- **WHEN** a root depends on Applications `x` and `y`, and `x` depends on folder `d`
- **THEN** `nodes` lists the root, `x`, `d`, `y` in that order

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

#### Scenario: Folder in the bucket of a user whose id contains publications
- **WHEN** an Application names a folder in `Users/team-publications-admin/`
- **THEN** no node and no edge is produced for it, as `PublicationService.isReviewBucket` takes that bucket for a review one, as it does for the admin refusal above

#### Scenario: Folder in icon_url
- **WHEN** `icon_url` is `files/public/a/`
- **THEN** no node and no edge is produced for it

#### Scenario: Folders count toward the limit
- **WHEN** the limit is 3 and a root names 3 folders
- **THEN** the response is `400`, as the root and the folders are 4 resources

### Requirement: A folder is named only by a body the caller may read
Core SHALL make a node of a folder only when the body that names it is one the caller may read. The body of a resource of `platform/` or of the file configuration is not the caller's to read, whatever roles list it, so a folder that it names SHALL give no node, no edge and no log record for a caller who is not an explicit admin. The other references of that body are decided as before.

#### Scenario: Folder of a platform Model for a user
- **WHEN** a user's Application names a platform Model that the user's roles admit, and the Model names `files/public/docs/`
- **THEN** the Model is a node, and the folder is not: no node, no edge from the Model, and no record in the log

#### Scenario: Folder of a platform Model for an explicit admin
- **WHEN** an explicit admin lists the same Application
- **THEN** the folder is a node with an edge from the Model

#### Scenario: Folder named by the caller's own Application
- **WHEN** a user's Application names the same folder
- **THEN** the folder is a node, as the body is one that the user may read

### Requirement: A root in a location that does not hold its type is refused
Core SHALL refuse a root whose type is not kept in the location of its URL, such as a Model, an Interceptor or a Router in `public/` or in a user bucket. An explicit admin SHALL be answered with `400` and a message that names the index of the root and says that the location does not hold its type, with no submitted value. Any other caller SHALL be answered with `403`, the same whether or not the resource exists.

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

#### Scenario: Model, Interceptor or Router in a user bucket for an admin
- **WHEN** an explicit admin names a Model, an Interceptor or a Router in a user bucket, which none of them can be in
- **THEN** the response is `400` and the message is `resources[0] is in a location that does not hold its type`, not the message about `public/`, `platform/` or a bucket the admin may read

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

#### Scenario: Link with a short name or a malformed URL
- **WHEN** a delegated link has `target.url` `gpt` or `models/platform/%ZZ`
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

### Requirement: An Alias is followed to its target
Core SHALL follow only an Alias's `target.path` and `icon_url` and count only those fields toward `dependencyList.maxReferences`, not its `interceptors` or `dependencies`. A path `<models|applications|toolsets|routers>/<name>` SHALL resolve by type and name, including a file-only target with `url` null. A path `<applications|toolsets>/<bucket>/<path>` SHALL name a stored resource by URL. A path of another form, or that names nothing, SHALL NOT be followed.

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

#### Scenario: Alias fields that are not references do not count toward the limit
- **WHEN** the reference limit is 4 and a platform Alias with one target also holds 5 `interceptors` and 5 `dependencies`
- **THEN** the response is `200`, the target is followed, and the ignored lists count as no references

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
