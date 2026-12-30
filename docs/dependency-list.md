# Dependency list

`POST /v1/ops/resource/list-dependencies` answers one question: what do these resources need. For the Applications, Models, Interceptors, Routers, Aliases and ToolSets
you name, it returns a graph of the resources they reach through their references: other Applications, Models, Routers, Aliases, ToolSets, Interceptors, application
type and catalog schemas, Files, Skills and Prompts, and, for every reference, the places where it is written. The call only reads. It copies,
moves and changes nothing.

The endpoint is a preview (`x-preview`) and is described in the [OpenAPI specification](open_api_core.yaml). Every authenticated caller can
use it, and what the answer holds depends on who asks (see [Who sees what](#who-sees-what)). It is an operation of the same route as
`move`, `copy` and `subscribe`.

## Request

```json
{
  "resources": [
    { "url": "applications/public/team/support-bot__1.0" },
    { "url": "applications/platform/summarizer" }
  ]
}
```

`resources` is the only field and must hold from 1 to 100 items. Each item is `{"url": "<resource URL>"}`, and the URL names an Application, a Model, an
Interceptor, a Router, an Alias or a ToolSet, not a folder. An entity that only `aidial.config.json` defines has no URL and cannot be named: the URL `models/platform/<name>`
names a stored resource and is a `404` when only the file defines the Model, the Router or the Alias.
The same resource named twice is listed once. Any other field, including a `type` (the URL already holds it), a URL that does not parse or
a URL of a type that cannot be a root is a `400`. A body larger than 409600 bytes is a `413`, whatever it holds: it is refused before it is parsed, and
before it is read when the request declares its length. A body without a declared length is counted as it arrives: Core keeps no more than the limit of it, answers `413` as soon as it is passed and closes the connection. The limit of the body is not configurable. A request whose roots reach more distinct resources than `dependencyList.maxResources` allows (1000 by default), the roots included and whether or not a resource
exists or the caller may read it, is a `400`: it is refused as soon as a resource that was read names the one that passes the limit, before any target of that
resource is read, checked or authorized, and no partial graph is answered. A request whose resources hold more references than `dependencyList.maxReferences`
allows (50000 by default), counting the ones that are followed and the ones that are not, and a resource named many times once for each time, is also a
`400`: the references that a resource declares in `interceptors` and `dependencies` are counted before any of them is classified, and the marked values
once they are found. This keeps one stored body with a very long list from making one request allocate without bound.

## Answer

The answer is a graph. `roots` names the selected resources, `nodes` holds every resource the walk lists, once, and `edges` holds the places where
one of them names another:

```json
{
  "roots": [0, 1],
  "nodes": [
    { "id": 0, "type": "application", "url": "applications/public/team/support-bot__1.0", "name": "support-bot__1.0", "origin": "public" },
    { "id": 1, "type": "application", "url": "applications/platform/summarizer", "name": "summarizer", "origin": "platform" },
    { "id": 2, "type": "application-type-schema", "url": "schemas/platform/quick-app", "name": "quick-app", "origin": "platform" },
    { "id": 3, "type": "interceptor", "url": null, "name": "pii-filter", "origin": "file" },
    { "id": 4, "type": "file", "url": "files/public/team/support-bot/icon.png", "name": "icon.png", "origin": "public" },
    { "id": 5, "type": "model", "url": "models/platform/gpt-4o", "name": "gpt-4o", "origin": "platform" },
    { "id": 6, "type": "model", "url": null, "name": "gpt-4o-mini", "origin": "file" }
  ],
  "edges": [
    { "from": 0, "to": 1, "pointers": ["/dependencies/0"] },
    { "from": 0, "to": 2, "pointers": ["/application_type_schema_id"] },
    { "from": 0, "to": 3, "pointers": ["/interceptors/0"] },
    { "from": 0, "to": 4, "pointers": ["/icon_url"] },
    { "from": 1, "to": 2, "pointers": ["/application_type_schema_id"] },
    { "from": 1, "to": 3, "pointers": ["/interceptors/0"] },
    { "from": 1, "to": 5, "pointers": ["/application_properties/model", "/dependencies/0"] },
    { "from": 3, "to": 6, "pointers": ["/dependencies/0"] }
  ]
}
```

| Field | Where | Value |
|---|---|---|
| `roots` | answer | The `id` of each selected resource, in the order of the request, each once |
| `id` | node | The position of the node in `nodes`, from 0. It means something in this answer only |
| `type` | node | `application`, `model`, `router`, `alias`, `toolset`, `interceptor`, `application-type-schema`, `catalog-schema`, `file`, `skill` or `prompt` |
| `url` | node | The URL of the resource, which is also valid as a `url` of a later request; for a resource in a user bucket the bucket is in its encrypted form; a folder URL ends with `/` and is not valid as a root. `null` for an entity that only `aidial.config.json` defines |
| `name` | node | The last segment of the path (the last folder, for a folder); for an entity of the file configuration its name, and for a schema of it the digest of its `$id`, because it has no path |
| `origin` | node | `public`, `platform`, `file`, or `private` for a resource in a user bucket, whose location is never disclosed |
| `from`, `to` | edge | The `id` of the resource that holds the references and of the one they name |
| `pointers` | edge | The [RFC 6901](https://www.rfc-editor.org/rfc/rfc6901) JSON Pointer of every reference of `from` that names `to`, into the normalized entity of `from` (see the rules below) |

To find what a root needs, follow the edges from its node. The graph holds each resource once for all roots, so there is no list per root.

The graph follows these rules:

- A resource is one node, however many paths, reference forms, cycles or roots lead to it. The roots come first, in the order of the request, and the
  other nodes follow breadth first in the order reached. A folder is the exception: it is not read, so its node comes right after the first resource that names
  it, even ahead of that resource's later siblings, and between two roots: with several roots `roots` can be `[0, 2]`, so take the roots from `roots`, not as the first nodes. An Application that another one needs is one node, and the edge to it is an edge like any other.
- There is one edge for each ordered pair of nodes, with all the pointers. When one resource names another in two places, as in `dependencies[0]` and
  in a marked property, the edge holds both. An Application that names itself has an edge from its node to itself.
- `edges` are ordered by `from` and then `to`, and `pointers` are ordered as text, so `/dependencies/10` comes before `/dependencies/2`. The order does not
  depend on the order in which Core finds the references.
- A pointer is a pointer into the entity as Core reads it, in its normalized form: the fields are written `application_type_schema_id`, `icon_url`,
  `catalog_schema_id`, `application_properties`, `catalog_properties`, `interceptors` and `dependencies`, whichever spelling the stored body uses (a body
  with `iconUrl` gives `/icon_url`). For an entity that only `aidial.config.json` defines it is a pointer into the entity itself, such as
  `/dependencies/0`, not into the file. Array indices are zero-based. `~` is written `~0` and `/` is written `~1`, and no other character is
  changed: a property name with a line break holds the line break, as JSON writes it.
- A reference that points at a resource that does not exist (a platform blob that the platform skipped as invalid counts as missing), at an
  absolute URL or at a type the list does not support gives no node and no edge. It does not fail the request.
- A folder that a resource names in `dependencies` or under a `dial:resource` or `dial:file` marker is a node whose `url` ends with `/`, for every
  caller, when it lies in `public/` or in a user bucket and its type is one that a resource is listed as there. Core does not check that the folder
  exists or that the caller may read it, and lists nothing under it, so a folder that nothing holds or that the caller may not read is a node too.
  The edge to it holds the pointers of the references that name it. Only a body that the caller may read names a folder: the body of a resource of
  `platform/` or of the file configuration is not read by a caller who is not an explicit admin, whatever roles list it, so a folder that it names is not
  a node for them, and the explicit admin gets it. A folder in `platform/` or in a review bucket (a bucket whose location contains `publications`), a folder of an unsupported type, the root folder of a
  bucket and a folder in `icon_url` give no node and no edge. A folder is never a valid root.
- A dependency whose stored body cannot be read as its type (a body with a field that the type does not have included) is a node, but what it
  refers to is not followed through it. It does not fail the request either; a selected resource in that state does (see the statuses below).

The answer has no flag, no count and no warning, and it never holds the body of a resource, a secret, an endpoint, a key, a role or an
absolute storage path. A pointer holds the names of fields and properties and no value of the resource. A property name under a marker that the body
chooses freely (a schema with `additionalProperties`) is written as it is, and is shown to every caller who may see the resource.

## Who sees what

An administrator (a caller that matches `access.admin.rules`) and any other caller get the same walk and the same answer, but not the same
resources.

**An administrator** may name an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet in `public/` and `platform/`, where the type is kept, and gets the
dependencies in `public/`, in `platform/` and in the file configuration. The `user_roles` of a deployment are not checked. In a user bucket an
administrator is a caller like any other: they may name an Application or a ToolSet in their own bucket or in a bucket shared with them, and a resource
there is listed when they may read it. Administrator standing does not widen that, so another user's bucket that is not shared with them is not read.
A root anywhere else (another user's bucket that is not shared with the administrator, a review bucket) is a `400`, whether or not it exists. So is a
Model, an Interceptor or a Router named in `public/`, where none can be kept: the message says that the location does not hold its type. An Alias lies in `public/` only directly in `aliases/public/` and in no user bucket, so one in a folder below it or in a user bucket is a `400` with the same message, as is a Model, an Interceptor or a Router in a user bucket.

**Any other caller** may name an Application or a ToolSet in their own bucket, in a bucket shared with them or in `public/`, and only when they may
read it; a public ToolSet is decided by the right to read, not by its `user_roles`. A public Alias, directly in `aliases/public/`, is named the same way, whatever its `userRoles`. A Model, an Interceptor and a Router lie only in `platform/`, so for this
caller they are a `403`, as a platform Application and a platform Alias are, whether or not they exist.
Each dependency is checked on its own, so naming a root never opens its dependencies (a folder is the exception, see above):

- A resource in `public/`, in the caller's own bucket or in a shared bucket is listed when the caller may read it. The right to read comes
  from the caller's own bucket, what is shared with them and the rules of the public folders. A global-reader or administrator standing and the
  grants of a calling key do not widen the list.
- A Model, an Application, a Router, an Alias or a ToolSet of the configuration (a short name or a `platform/` URL) is listed only when its `user_roles` admit one of the
  roles of the caller, and its references are then followed, so the list shows what the Application uses at run time. One in `platform/` has its
  `url`, as it has for an administrator; one that only `aidial.config.json` defines has none. The roles are those of the entity that the
  configuration holds under the short name, so a `platform/` deployment whose short name more than one platform blob holds is not listed for
  the caller: which of those blobs the entity is, is not established.
- An Interceptor and a schema of the configuration are listed.
- A public Alias is a stored resource at `aliases/public/<name>`, so it is listed when the caller may read it, whatever its `userRoles`, and only when Core serves it: a body that breaks the rules of a stored alias
  (a target that is a router, for example) is ignored at run time and is not listed. An alias without `user_roles` is listed whatever the roles of its target, which are decided on the target.
- An edge joins two nodes, so it never starts or ends at a resource that the caller may not see. It does show which listed resource names which
  other one, for example which Model carries which Interceptor.
- A resource that the caller may not read, or a deployment that their roles do not admit, is left out without a trace: it is not read, not
  checked for existence, and the status does not change. A selected root is checked for the right to read before it is looked up, so one
  the caller may not read is a `403` whether or not it exists, and a `404` only follows one that the caller may read.

## What the list follows

For an Application, a Model, a Router, a ToolSet and an Interceptor Core reads these references (the configuration allows a Router no `interceptors`, but one in a stored Router is read):

| Field | Reference |
|---|---|
| `interceptors` | short names of Interceptors |
| `dependencies` | a URL or a short name |
| `icon_url` | a URL of a file in `files/` |
| `catalog_schema_id` | the `$id` of a catalog schema |
| values under `dial:resource` and `dial:file` markers of `catalog_properties` | a URL or a short name |

For an Application or a Router Core also reads `application_type_schema_id` and the marked values of `application_properties`.

An Alias has two references and no other: its `target.path` (pointer `/target/path`) and its `icon_url`; the other fields of a Deployment do not apply to an alias and
are not read or counted toward `dependencyList.maxReferences`, including `interceptors` and `dependencies`. A path of a deployment of the configuration (`models/<name>`, `applications/<name>`, `toolsets/<name>` or `routers/<name>`) is found by its type and name,
as the target of a link is, so a Model that only `aidial.config.json` defines is a node with `url` null; a path of a stored Application or ToolSet
(`applications/<bucket>/<path>`) is a URL. A path of another form is not followed. An alias never targets an alias, so aliases do not chain (a cycle through an alias, such as an Application that names an alias that targets it, is cut like any
other), and it is a root by the rule of its home (see Who sees what). A platform alias is found by its short name or by `aliases/platform/<name>`; a public alias lies directly in `aliases/public/` and is reached by its URL
only, because the merged configuration does not hold it.

For a Router Core also reads `resource_dependencies`, whose entries are all delegated links in a valid configuration, and Core reads an entry only when its `delegate` is true: the `target.url` of a link names a Model, an Application, a Router or an Alias
of the configuration as `<type>/platform/<name>`, and the pointer is `/resource_dependencies/<i>/target/url`. The target is found by its type and name, as a
short name of that type is, so a Model that only `aidial.config.json` defines is a node with `url` null although no blob lies at the URL. Each target is
checked on its own, like any dependency, so a caller sees the Router and only the targets that their roles admit. A link to an alias is found by its home, `aliases/platform/<name>` by name and `aliases/public/<name>` as a URL; a URL of another
form is not followed (the log says `unsupported` for a resource URL of another form, a short name or a malformed URL, and `missing` for an absent or blank target URL). An edge shows a link that the Router declares, whatever its `mode`: in `decision` mode the links grant the candidates that the Router
answers with, and they are listed all the same.

A short name is looked up among the deployments of the configuration, wherever the blob lies in the platform folder of its type, and it is listed at the URL of that blob. A name that two blobs of one type hold in different folders is not followed, because the configuration does not say which of them it holds. A name that nothing holds, that more than one type holds, or whose origin
Core cannot establish is not followed. Schemas, Files, Skills and Prompts are listed when they exist and are never read for references.
`function.source_folder`, `user_roles`, `interfaces.*.translator`, `Model.tokenizerModel`, the `editor_url` of a Router, inline `routes`, the `resource_dependencies` of an Application, Projects and Conversations are not examined.

A reference that is not followed is one record in the server log with the key of the referring resource, the JSON pointer of the reference
and a reason (`missing`, `unsupported`, `external`, `unresolved-short-name` or `origin-unknown`). A resource that does not exist and that several
references name is logged once, under the first of them. A schema that cannot be used (`schema-unavailable`) and a value that does not match its
schema (`instance-invalid`) are logged as a record that the references of the resource may be incomplete, with the reason and the pointer. The log
never holds the value, and a control character in a property name is written in the pointer of a record as `{U+000A}` and the like, so a record is one line (the answer holds the exact pointer). A record is at WARN, and at INFO for an absolute URL. When the resource that holds the reference is in a user bucket, the
record is at DEBUG instead, as is the record about a body that cannot be read, because the user wrote it and the operator is not the one to fix it.

## Statuses

| Status | When |
|---|---|
| `200` | The answer above. Findings about references do not change it |
| `400` | The body is missing, empty or not JSON (text after the JSON counts), holds a field other than `resources`, holds more than 100 items, or an item is not an Application, a Model, an Interceptor, a Router, an Alias or a ToolSet (a Prompt, a File, a Skill, a schema or a folder, for example). A walk that reaches more resources than the limit (1000 by default), or whose resources hold more references than `dependencyList.maxReferences` allows (50000 by default), is also a `400`. For an administrator, a root outside `public/`, `platform/` and the buckets they may read is also a `400`, and the message says that the item must be in `public/`, `platform/` or a bucket you may read; a root in them whose type is not kept there (a Model, an Interceptor or a Router in `public/`, an Alias in a folder of `aliases/public/`) is a `400` whose message says that the location does not hold its type. The message names `resources` or the index of the item, never the submitted value |
| `403` | The caller authenticates with a per-request key (an application, not a person), or is not an administrator and names a root that they may not read, a root in `platform/` (a platform Alias, for example), a Model, an Interceptor or a Router (which lie only in `platform/`), or an Alias in a folder of `aliases/public/` or in a user bucket |
| `404` | A selected resource does not exist (for a caller who is not an administrator, only one that they may read), also when it is deleted after the access check and before the walk reads it. A public Alias that Core ignores at run time is a `404` too, including one whose body is not JSON, is not a JSON object or cannot be bound to an Alias. As a dependency such an Alias is not listed and is logged as `missing`. This rule takes precedence over the general `500` rule for an unreadable selected resource. The message is `A selected resource does not exist` |
| `413` | The body is larger than 409600 bytes. The message names the limit, never the body |
| `500` | The walk failed, for example because the stored body of a selected resource cannot be read as its type. The log holds a record that names the resource (at DEBUG for a resource in a user bucket) or, for any other failure, one ERROR record with the class of the error and nothing of its message |

Every refusal and failure is answered with its message as plain text. Every status is decided before the body of the answer. The walk takes no bucket lock, so it does not wait for an administrative write that
holds the bucket locks, and such a write does not wait for it. It takes no lock on the configuration either: the merged configuration, the file configuration it was merged from, the
skipped-entity records and the platform blob paths come from one publication in one read, so a configuration rebuild, an apply, or the write or
delete of one configuration entity that is in progress does not delay it. The list is not a snapshot: a write that lands while it runs may or may
not be in it.

## Remote application type schemas

An application type schema that declares `dial:applicationTypeSchemaEndpoint` is requested from that endpoint, so that the references under its
markers can be found. The document is kept for 30 seconds, so a call within that time makes no request, and a failed request is not kept. The
endpoint comes from the stored schema and never from the request, and a schema is requested at most once per call. If the request fails, answers with an error status or returns a document that cannot be used, the references that depend
on the schema are not followed, one record with the reason `schema-unavailable` is logged, and the answer is still `200`. The schema itself is
still listed, because it does not depend on itself.
