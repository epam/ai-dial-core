# Dependency list

`POST /v1/ops/resource/list-dependencies` answers one question: what does an Application need. For each Application you name, it returns the flat list of
the resources the Application reaches through its references: other Applications, Models, ToolSets, Interceptors, application type and catalog schemas,
Files, Skills and Prompts. The call only reads. It copies, moves and changes nothing.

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

`resources` is the only field and must hold from 1 to 100 items. Each item is `{"url": "<resource URL>"}`, and the URL names an Application, not a folder.
The same Application named twice is listed once. Any other field, including a `type` (the URL already holds it), a URL that does not parse or
a URL of another resource type is a `400`. A body larger than 409600 bytes is a `413`, whatever it holds: it is refused before it is parsed, and
before it is read when the request declares its length. A body without a declared length is counted as it arrives: Core keeps no more than the limit of it, answers `413` as soon as it is passed and closes the connection. The limit of the body is not configurable. A request whose roots reach more distinct resources than `dependencyList.maxResources` allows (1000 by default), the roots included and whether or not a resource
exists or the caller may read it, is a `400`: it is refused as soon as a resource that was read names the one that passes the limit, before any target of that
resource is read, checked or authorized, and no partial list is answered.

## Answer

The answer has one entry per selected resource, in the order of the request. Each entry holds the `url` of the resource and its `dependencies`:

```json
{
  "resources": [
    {
      "url": "applications/public/team/support-bot__1.0",
      "dependencies": [
        { "url": "applications/platform/summarizer" },
        { "url": null, "type": "interceptor", "name": "pii-filter", "origin": "file" },
        { "url": "files/public/team/support-bot/icon.png" },
        { "url": "models/platform/gpt-4o" }
      ]
    },
    {
      "url": "applications/platform/summarizer",
      "dependencies": [
        { "url": null, "type": "interceptor", "name": "pii-filter", "origin": "file" },
        { "url": "models/platform/gpt-4o" }
      ]
    }
  ]
}
```

| Field | Where | Value |
|---|---|---|
| `url` | entry and item | The URL of the resource, which is also valid as a `url` of a later request; for a resource in a user bucket the bucket is in its encrypted form; a folder URL (it ends with `/`) is the exception, because a folder is not a valid root. `null` for an entity that only `aidial.config.json` defines. The type, the name and the origin of a resource with a URL are the segments of it |
| `type` | item without a URL | `application`, `model`, `toolset`, `interceptor`, `application-type-schema` or `catalog-schema` |
| `name` | item without a URL | The name of the deployment; for a schema of the file configuration the digest of its `$id`, because it has no path |
| `origin` | item without a URL | `file` |
| `dependencies` | entry only | The flat list of everything the entry reaches. Empty when it references nothing |

An item that has a `url` holds that field and nothing else. An item that has none holds all four fields, so that a reader can tell what it is.

The list of an entry follows these rules:

- A resource is listed once, however many paths, reference forms or cycles lead to it. The order is breadth first, in the order reached.
- The selected resource itself is never in its own list, also when the Application names itself or is part of a cycle.
- A resource that two entries reach is in the list of each. An Application that another one needs is an item in that list and also an entry
  of its own.
- A reference that points at a resource that does not exist (a platform blob that the platform skipped as invalid counts as missing), at an absolute URL or at a type the list does not support gives no
  item. It does not fail the request.
- A folder that a resource names in `dependencies` or under a `dial:resource` or `dial:file` marker is an item whose `url` ends with `/`, for every caller, when it lies in
  `public/` or in a user bucket and its type is one that a resource is listed as there. Core does not check that the folder exists or that the caller may
  read it, and lists nothing under it, so a folder that nothing holds or that the caller may not read is listed too. A folder in `platform/`, a folder of an
  unsupported type and a folder in `icon_url` give no item. A folder is never a valid root.
- A dependency whose stored body cannot be read as its type (a body with a field that the type does not have included) is listed, but what it
  refers to is not followed through it. It does not fail the request either; a selected Application in that state does (see the statuses below).

The answer has no flag, no count and no warning, and it never holds the body of a resource, a secret, an endpoint, a key, a role or an
absolute storage path.

## Who sees what

An administrator (a caller that matches `access.admin.rules`) and any other caller get the same walk and the same answer, but not the same
resources.

**An administrator** may name Applications in `public/` and `platform/` and gets the dependencies in `public/`, in `platform/` and in the file
configuration. The `user_roles` of a deployment are not checked. In a user bucket an administrator is a caller like any other: they may name an
Application in their own bucket or in a bucket shared with them, and a resource there is listed when they may read it. Administrator standing does not
widen that, so another user's bucket that is not shared with them is not read. An Application anywhere else (another user's bucket that is not shared
with the administrator, a review bucket) is a `400`, whether or not it exists.

**Any other caller** may name an Application in their own bucket, in a bucket shared with them or in `public/`, and only when they may read it.
Each dependency is checked on its own, so naming an Application never opens its dependencies (a folder is the exception, see above):

- A resource in `public/`, in the caller's own bucket or in a shared bucket is listed when the caller may read it. The right to read comes
  from the caller's own bucket, what is shared with them and the rules of the public folders. A global-reader or administrator standing and the
  grants of a calling key do not widen the list.
- A Model, an Application or a ToolSet of the configuration (a short name or a `platform/` URL) is listed only when its `user_roles` admit one of the
  roles of the caller, and its references are then followed, so the list shows what the Application uses at run time. One in `platform/` has its
  `url`, as it has for an administrator; one that only `aidial.config.json` defines has none. The roles are those of the entity that the
  configuration holds under the short name, so a `platform/` deployment whose short name more than one platform blob holds is not listed for
  the caller: which of those blobs the entity is, is not established.
- An Interceptor and a schema of the configuration are listed.
- A resource that the caller may not read, or a deployment that their roles do not admit, is left out without a trace: it is not read, not
  checked for existence, and the status does not change. A selected Application is checked for the right to read before it is looked up, so one
  the caller may not read is a `403` whether or not it exists, and a `404` only follows one that the caller may read.

## What the list follows

For an Application, a Model, a ToolSet and an Interceptor Core reads these references:

| Field | Reference |
|---|---|
| `interceptors` | short names of Interceptors |
| `dependencies` | a URL or a short name |
| `icon_url` | a URL of a file in `files/` |
| `catalog_schema_id` | the `$id` of a catalog schema |
| values under `dial:resource` and `dial:file` markers of `catalog_properties` | a URL or a short name |

For an Application Core also reads `application_type_schema_id` and the marked values of `application_properties`.

A short name is looked up among the deployments of the configuration, wherever the blob lies in the platform folder of its type, and it is listed at the URL of that blob. A name that two blobs of one type hold in different folders is not followed, because the configuration does not say which of them it holds. A name that nothing holds, that more than one type holds, or whose origin
Core cannot establish is not followed. Schemas, Files, Skills and Prompts are listed when they exist and are never read for references.
`function.source_folder`, `user_roles`, `interfaces.*.translator`, inline `routes`, Routers, Projects and Conversations are not examined.

A reference that is not followed is one record in the server log with the key of the referring resource, the JSON pointer of the reference
and a reason (`missing`, `unsupported`, `external`, `unresolved-short-name` or `origin-unknown`). A resource that does not exist and that several
references name is logged once, under the first of them. A schema that cannot be used (`schema-unavailable`) and a value that does not match its
schema (`instance-invalid`) are logged as a record that the references of the resource may be incomplete, with the reason and the pointer. The log
never holds the value, and a control character in a property name is written in the pointer as `{U+000A}` and the like, so a record is one line. A record is at WARN, and at INFO for an absolute URL. When the resource that holds the reference is in a user bucket, the
record is at DEBUG instead, as is the record about a body that cannot be read, because the user wrote it and the operator is not the one to fix it.

## Statuses

| Status | When |
|---|---|
| `200` | The answer above. Findings about references do not change it |
| `400` | The body is missing, empty or not JSON (text after the JSON counts), holds a field other than `resources`, holds more than 100 items, or an item is not a valid Application. A walk that reaches more resources than the limit (1000 by default) is also a `400`. For an administrator, an Application outside `public/`, `platform/` and the buckets they may read is also a `400`, and the message says that the item must be in `public/`, `platform/` or a bucket you may read. The message names `resources` or the index of the item, never the submitted value |
| `403` | The caller authenticates with a per-request key (an application, not a person), or is not an administrator and may not read a selected Application or names one in `platform/` |
| `404` | A selected Application does not exist (for a caller who is not an administrator, only one that they may read), also when it is deleted after the access check and before the walk reads it |
| `413` | The body is larger than 409600 bytes. The message names the limit, never the body |
| `500` | The walk failed, for example because the stored body of a selected Application cannot be read as an Application. The log holds a record that names the resource (at DEBUG for a resource in a user bucket) or, for any other failure, one ERROR record with the class of the error and nothing of its message |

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
