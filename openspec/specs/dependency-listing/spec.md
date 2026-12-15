# dependency-listing Specification

## Purpose
The list of resources that selected Applications reach through their references: what the request and the answer look like, how one resource is identified, how the dependencies of each root are listed, what the walk follows, and what each kind of caller may see in the answer.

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
- **THEN** the response is `404` and its body is the message `A selected Application does not exist`, as plain text

### Requirement: The request names the root Applications
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, not a folder. The same Application named twice SHALL be listed once.

#### Scenario: Root named twice
- **WHEN** the same Application is named twice in `resources`
- **THEN** the answer holds one root entry for it

#### Scenario: Several roots
- **WHEN** `resources` names two Applications
- **THEN** the answer holds two root entries, in the order of the request

### Requirement: An invalid request is refused with 400
Core SHALL answer `400` for an empty or whitespace-only body, a body that is not valid JSON (text after the JSON included), a field other than `resources`, a missing or empty `resources`, more than 100 items in `resources`, a field other than `url` in an item (a `type` included), a URL that does not parse, a URL of another resource type, and a folder. The message SHALL name at most `resources` or the index of an item and say what is wrong with it, and SHALL hold no submitted value.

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
- **WHEN** an item's URL names a Model or a folder
- **THEN** the response is `400` and the message does not contain the URL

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

### Requirement: The answer holds one entry per root, each with its dependencies
A successful answer SHALL be `{"resources": [...]}`: one entry per root, in the order of the request. A root entry SHALL hold `url` and `dependencies`. An item of `dependencies` that has a `url` SHALL hold `url` and no other field, because the URL holds the rest; an item without a `url` has its own requirement. The answer SHALL hold no flag, no list of references, no count and no warning. An element is a root entry or an item.

#### Scenario: Shape of the answer
- **WHEN** an Application with one Model dependency in `platform/` is the root
- **THEN** `resources` holds one entry with `url` and `dependencies`, and `dependencies` holds one item with `url` and no other field

#### Scenario: Application without dependencies
- **WHEN** the root references nothing
- **THEN** its entry has `dependencies` as an empty list

#### Scenario: Two roots with shared dependencies
- **WHEN** `support-bot` (which depends on `summarizer`, a prompt, a file, `pii-filter`, `gpt-4o` and `gpt-4o-mini`) and `summarizer` (which depends on `pii-filter`, `gpt-4o` and `gpt-4o-mini`) are the two roots
- **THEN** `resources` holds the `support-bot` entry and then the `summarizer` entry, the first with six items and the second with three

### Requirement: The dependencies of a root are every resource it reaches, each once
The `dependencies` of a root SHALL list every resource reachable from that root through references, once, however many paths, reference forms or cycles reach it, breadth first in the order reached. The root itself SHALL NOT be in its own list. Each root's list SHALL be computed on its own, so a resource that two roots reach is in both lists, and Core SHALL read that resource once.

#### Scenario: Cycle between two Applications
- **WHEN** Application `a` depends on `b`, `b` on `a`, and `a` is the root
- **THEN** the `dependencies` of `a` hold `b` once and do not hold `a`

#### Scenario: Cycle between a Model and an Interceptor
- **WHEN** a Model names an Interceptor in `interceptors` and that Interceptor names the Model in `dependencies`, and an Application names the Model
- **THEN** the `dependencies` of the Application hold the Model once and the Interceptor once

#### Scenario: Diamond
- **WHEN** a root depends on two Applications, and both name the same Model
- **THEN** the Model is in the `dependencies` of the root once

#### Scenario: Reference to itself
- **WHEN** an Application names itself in `dependencies`
- **THEN** its `dependencies` are empty

#### Scenario: Root that another root needs
- **WHEN** Application `a` depends on Application `b` and both are roots
- **THEN** `b` is an item in the `dependencies` of `a` and is also a root entry with its own `dependencies`

#### Scenario: Resource that two roots reach
- **WHEN** two roots reach the same Model, one directly and the other through an Application
- **THEN** the Model is in the `dependencies` of each

#### Scenario: A shared dependency is read once
- **WHEN** two roots both depend on the same Model
- **THEN** the body of the Model is read once, and the Model is in the `dependencies` of each

#### Scenario: Order
- **WHEN** a root depends on `x` and `y`, and `x` depends on `z`
- **THEN** its `dependencies` list `x`, `y`, `z` in that order

### Requirement: url is the resource URL the caller can send back
`url` SHALL be the URL of the resource, in the form that the endpoint accepts as a root: for a resource in a user bucket the bucket is in its encrypted form, never the decrypted location. A deployment in `platform/` SHALL have its URL for every caller, and so SHALL an Interceptor and a schema. `url` SHALL be `null` only for an entity of the file configuration, which has no path in the storage.

#### Scenario: Root URL round trip
- **WHEN** the `url` of a listed Application is sent in `resources` of a second request
- **THEN** the second request is accepted and lists that Application

#### Scenario: Entity of the file configuration
- **WHEN** a dependency is a Model that only `aidial.config.json` defines
- **THEN** its item has `url` null, `type` `model`, `name` the name of the deployment and `origin` `file`

#### Scenario: Platform Model for a caller who is not an admin
- **WHEN** a user's Application names a platform Model whose `user_roles` admit the user
- **THEN** its item has the `url` `models/platform/<name>` and no other field

#### Scenario: No decrypted bucket
- **WHEN** a resource in a user bucket is listed
- **THEN** no field of the answer holds the decrypted bucket location or the user id

### Requirement: An item without a URL is identified by type, name and origin
An item whose `url` is `null` SHALL hold `type`, `name` and `origin`, so that a reader can tell what it is. `type` SHALL be the name of the type: `application`, `model`, `toolset`, `interceptor`, `application-type-schema` or `catalog-schema`. `name` SHALL be the name of the deployment, and for a schema of the file configuration the digest of its `$id`, because it has no path. `origin` SHALL be `file`. For any other element these values are the segments of the URL and SHALL NOT be written.

#### Scenario: Interceptor of the file configuration
- **WHEN** a dependency is an Interceptor that only `aidial.config.json` defines
- **THEN** its item is `{"url": null, "type": "interceptor", "name": "<name>", "origin": "file"}`

#### Scenario: Versioned Application
- **WHEN** `applications/public/team/bot__1.0.0` is listed
- **THEN** its item is `{"url": "applications/public/team/bot__1.0.0"}` and holds no `name`

### Requirement: The walk follows Deployments and stops at the other types
Core SHALL examine the references of an Application, a Model, a ToolSet and an Interceptor it lists. It SHALL list an application type schema, a catalog schema, a File, a Skill and a Prompt and SHALL NOT examine their content. A reference to any other type, to a folder or to an alias SHALL NOT produce an element.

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

### Requirement: A leaf is checked for existence only
For an application type schema, a catalog schema, a File, a Skill and a Prompt, Core SHALL check that the resource exists and SHALL NOT read its body. A resource that does not exist SHALL NOT be listed.

#### Scenario: Missing File
- **WHEN** an Application's `icon_url` names `files/public/a/gone.png` and no such file exists
- **THEN** the answer is `200` and holds no element for it

### Requirement: A stored body that cannot be bound to its type
A stored Application, Model, Interceptor or ToolSet whose body is not a JSON object, or does not bind to the entity of its type, SHALL end the walk with `500` when it is a root, and SHALL be listed with no references followed when it is a dependency. A log record SHALL name the resource and nothing of the body, and the answer to a root SHALL hold neither the resource nor any part of the body. Core SHALL keep no exception cause, because the message of the parser can quote a value of the body.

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

### Requirement: Any other failure is answered with 500 and logged by its class
A failure of the request that is not an HTTP error SHALL be answered with `500` and SHALL be logged at ERROR with the class of the error only, because the message of an error can quote a value.

#### Scenario: Failure of another kind
- **WHEN** the walk fails with an error that is not an HTTP error, whose message holds a value
- **THEN** the response is `500` and the log holds one ERROR record with the class of the error, no message and no stack trace

### Requirement: References come from fixed fields and schema markers
For every Deployment it examines, Core SHALL find references in `interceptors`, `dependencies`, `catalog_schema_id`, `icon_url` and the values under `dial:resource` and `dial:file` markers of `catalog_properties`. For an Application it SHALL also examine `application_type_schema_id` and the markers of `application_properties`. It SHALL NOT examine `function.source_folder`, `user_roles`, `interfaces.*.translator` or inline `routes`.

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
A reference in URL form, such as `applications/platform/x`, SHALL be taken as the stored resource that its type, bucket and name identify, whatever the merged configuration holds under the same short name. A target that does not exist SHALL NOT be listed, and neither SHALL a platform blob that the merged configuration skipped as invalid, as it is not when reached by its short name. A selected Application is examined in either case.

#### Scenario: URL form beside a Model of the same name
- **WHEN** an Application's `dependencies` names `applications/platform/x` and a Model holds the short name `x`
- **THEN** the Application `x` is listed and the Model is not

#### Scenario: URL form of a skipped platform blob
- **WHEN** an Application's `dependencies` names `applications/platform/x` by URL and the merged configuration skipped that blob as invalid
- **THEN** nothing is listed for it and its references are not followed

### Requirement: A short name is resolved against one configuration pair
Core SHALL resolve a short name of `dependencies`, `interceptors` or a marker against the merged configuration, the file-sourced configuration that it was merged from and the skipped-entity records of one publication, read together. It SHALL look up an `interceptors` entry among interceptors only and any other short name among the Deployment types.

#### Scenario: Platform-only entity
- **WHEN** a short name is held only by a platform blob that the merged configuration holds
- **THEN** the resource is listed with its `platform/` URL

#### Scenario: File-only entity
- **WHEN** a short name is held only by the file configuration
- **THEN** the resource is listed as an item without a URL, with `origin` `file`

#### Scenario: Type hint of an interceptors entry
- **WHEN** an Application's `interceptors` names `x`, and a Model named `x` is also held
- **THEN** only interceptors are searched

#### Scenario: Platform entity in a folder
- **WHEN** a Model lies in a folder of the platform, as `platform/models/team/m`, and an Application names `m`
- **THEN** the Model is listed with the URL of that blob, `models/platform/team/m`, what it refers to is followed, and a skipped record of that blob makes the name skipped

#### Scenario: Blobs of one name in two folders
- **WHEN** Models lie in `platform/models/a/m` and `platform/models/b/m`, and an Application names `m`
- **THEN** the name is not followed, because the merged configuration does not say which of the two it holds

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
When a valid platform blob and an entity of the file configuration share a type and a name (for a schema, the `$id`), Core SHALL list the platform blob by its `platform/` URL and SHALL NOT list the file entity. A file entity that no valid blob replaces SHALL be listed as an item without a URL, with `origin` `file`.

#### Scenario: Blob and file entity share a name
- **WHEN** a valid platform Model blob and a file Model share a short name
- **THEN** one element is listed, with the `platform/` URL

#### Scenario: File entity that no blob replaces
- **WHEN** a file entity has no platform blob of its type and name
- **THEN** it is listed as an item without a URL, with `origin` `file`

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
A reference that is missing, unsupported, external, an unresolved short name, of unknown origin, or hidden by an unavailable schema SHALL NOT change the status and SHALL NOT end the walk. Each SHALL be one log record with the key of the referring resource, the JSON pointer and a reason, at WARN, and INFO for an external URL, and SHALL hold no reference value, credential, schema body or exception message.

#### Scenario: Findings do not fail the request
- **WHEN** an Application has a missing dependency, an unsupported one, an external URL, an unresolved short name and a schema that cannot be loaded
- **THEN** the response is `200` and the log holds one record for each with the key, the pointer and the reason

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
For a caller with explicit admin access (`access.admin.rules`), Core SHALL accept roots in `public/` and `platform/` and SHALL list dependencies in `public/`, in `platform/` and in the file configuration. It SHALL NOT check the `user_roles` of a deployment. Any other location, such as a user bucket, a review bucket or an app bucket, SHALL be unsupported. A root there SHALL be refused with `400`, and the message SHALL name its index and say that it must be in `public/` or `platform/`.

#### Scenario: Platform dependency
- **WHEN** an explicit admin lists an Application that depends on the platform Model `m`
- **THEN** the Model is listed with the URL `models/platform/m`

#### Scenario: Restricted deployment
- **WHEN** a short name resolves to a deployment whose `user_roles` the admin does not hold
- **THEN** it is listed

#### Scenario: User bucket for an admin
- **WHEN** an explicit admin names a root, or an Application references a resource, in a user bucket
- **THEN** a root is refused with `400`, the message names the index of the root and says that it must be in `public/` or `platform/` and holds no submitted value, and a reference produces no element

### Requirement: Any other caller walks what they may read
For a caller who is not an explicit admin, Core SHALL accept a root in the caller's own bucket, in a bucket shared with the caller, or in `public/`, when the caller may read it, and SHALL list a resource by URL only when the caller may read it. A resource that the caller may not read SHALL be left out without a trace: not read, not checked for existence, and with no change to the status.

#### Scenario: Own bucket
- **WHEN** a user lists an Application in their own bucket that depends on a file in that bucket
- **THEN** both are listed, each with its URL

#### Scenario: Shared resource
- **WHEN** a user lists an Application shared with them that depends on a public Application
- **THEN** the shared Application and the public Application are listed, each with its URL

#### Scenario: Dependency the caller may not read
- **WHEN** a user's Application names a file in another user's bucket that is not shared with them
- **THEN** the answer is `200` and holds no element for the file

#### Scenario: Public folder rules
- **WHEN** a dependency is in a public folder whose rules do not allow the caller
- **THEN** it is left out

### Requirement: A caller sees the deployments their roles allow and the interceptors
For a caller who is not an explicit admin, Core SHALL list a Model, an Application or a ToolSet of the configuration that a short name or a platform URL resolves to only when the deployment's `user_roles` admit the caller, and SHALL follow the references of a listed deployment. It SHALL list an Interceptor and follow it. A deployment in `platform/` SHALL have its URL, as it has for an admin; an entity that only the file configuration defines SHALL be an item without a URL.

#### Scenario: Role allows
- **WHEN** a user's Application names a Model whose `user_roles` the user holds
- **THEN** the Model is listed with its `platform/` URL

#### Scenario: Role does not allow
- **WHEN** the named Model's `user_roles` do not include any role of the user
- **THEN** the Model is not listed and its references are not followed

#### Scenario: ToolSet and its roles
- **WHEN** a user's Application names a platform ToolSet, once whose `user_roles` the user holds and once whose `user_roles` the user does not hold
- **THEN** the first ToolSet is listed with its `platform/` URL, and the second is neither listed nor followed

#### Scenario: Through a platform Model
- **WHEN** a user's Application names a platform Model that the user's roles admit, and the Model names a public File in `icon_url` that the user may read
- **THEN** the Model and the File are listed

#### Scenario: Interceptor
- **WHEN** an Application names an Interceptor
- **THEN** the Interceptor is listed

### Requirement: A short name that several platform blobs hold admits no caller by roles
For a caller who is not an explicit admin, Core SHALL NOT list a `platform/` Model, Application or ToolSet whose short name more than one platform blob holds, and SHALL NOT follow it, because the roles that decide are those of the entity that the configuration holds under the short name, and which of those blobs that entity is, is not established.

#### Scenario: Short name held by two blobs
- **WHEN** a user's Application names, by URL, the Model `restricted/m` whose `user_roles` the user does not hold, and the blob `open/m` of the same short name is the one that the configuration holds
- **THEN** neither blob is listed for the user and neither is followed

### Requirement: A root is authorized before it is looked up
For a caller who is not an explicit admin, Core SHALL answer `403` for a root the caller may not read, whether or not the resource exists, and SHALL answer `404` only for a root the caller may read and that does not exist. A root in `platform/` SHALL be refused with `403`. A root that passed that check and no longer exists when the walk reads it, because it was deleted meanwhile, SHALL be answered with `404` too. An explicit admin SHALL be answered with `404` for a root that does not exist.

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

### Requirement: Only the caller's own standing widens the list
For a caller who is not an explicit admin, Core SHALL decide the right to read a resource from the caller's own bucket, the resources shared with the caller and the public folder rules only. The standing of a global reader and the grants of a calling key SHALL NOT widen the list.

#### Scenario: Global reader
- **WHEN** a caller who holds only global-reader access lists an Application that depends on a platform Model their roles do not admit
- **THEN** the Model is not listed

### Requirement: The answer holds no body, secret, endpoint or role
An element SHALL NOT carry the body of a resource, a secret, an endpoint, an upstream, a key, a role, or an absolute storage path. Nothing of the answer or of a log record SHALL depend on a value of a resource that the caller may not read.

#### Scenario: Application with an endpoint and upstream keys
- **WHEN** a listed Application has an `endpoint`, routes with upstream keys and `user_roles`
- **THEN** no field of the answer holds them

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
Core SHALL count the distinct resources that the roots reach, the roots included and whether or not a resource exists or may be read, and SHALL answer `400` as soon as a resource it has read names one more than the limit, before any target of that resource is read, checked or authorized. The limit is `dependencyList.maxResources`, 1000 by default, and Core SHALL not start when it is below 1. The message SHALL name the limit and hold no submitted value, and no partial list SHALL be answered.

#### Scenario: Walk of exactly the limit
- **WHEN** the limit is 3 and the roots and what they reach are 3 resources
- **THEN** the response is `200` and lists the 2 dependencies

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
