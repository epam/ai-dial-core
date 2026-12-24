# Spec Delta

## RENAMED Requirements

- FROM: `### Requirement: The request names the root Applications`
- TO: `### Requirement: The request names the roots`

## ADDED Requirements

### Requirement: A root in a location that does not hold its type is refused
Core SHALL refuse a root whose type is not kept in the location of its URL, such as a Model or an Interceptor in `public/`. An explicit admin SHALL be answered with `400` and a message that names the index of the root and says that the location does not hold its type, with no submitted value. Any other caller SHALL be answered with `403`, the same whether or not the resource exists.

#### Scenario: Model in public for an admin
- **WHEN** an explicit admin names `models/public/m`
- **THEN** the response is `400` and the message is `resources[0] is in a location that does not hold its type`, not the message about `public/` or `platform/`

#### Scenario: Interceptor in public for an admin
- **WHEN** an explicit admin names `applications/platform/a` and then `interceptors/public/i`
- **THEN** the response is `400` and the message is `resources[1] is in a location that does not hold its type`

#### Scenario: Model in public for another caller
- **WHEN** a user names `models/public/m`
- **THEN** the response is `403`, the same whether or not the resource exists

## MODIFIED Requirements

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
The body SHALL be a JSON object that holds `resources` only: a non-empty list of at most 100 items `{"url": "<resource URL>"}`, and nothing else in an item, because the URL holds the type. Each URL SHALL name an Application, a Model, an Interceptor or a ToolSet, not a folder. An entity that only `aidial.config.json` defines has no URL and cannot be named. The same resource named twice SHALL be listed once.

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
- **THEN** the response is `400`, the message says that the item must be an Application, a Model, an Interceptor or a ToolSet, and it does not contain the URL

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

#### Scenario: Roots of every type for an admin
- **WHEN** an explicit admin names `applications/platform/a`, `models/platform/m`, `interceptors/platform/i` and `toolsets/public/t`
- **THEN** the response is `200`, `roots` holds four ids in the order of the request, and each root node has the `type` of its resource

#### Scenario: ToolSet in a user bucket for an admin
- **WHEN** an explicit admin names a ToolSet in a user bucket
- **THEN** the response is `400` and the message says that it must be in `public/` or `platform/`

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

#### Scenario: Own ToolSet as a root
- **WHEN** a user names a ToolSet in their own bucket that depends on a file in that bucket
- **THEN** both are listed, each with its URL, and an edge joins them

#### Scenario: Public ToolSet as a root
- **WHEN** a user names `toolsets/public/t` and the rules of its public folder allow them to read it
- **THEN** the response is `200` and node `0` is the ToolSet, whatever its `user_roles`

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

### Requirement: A URL-form reference names the stored resource
A reference in URL form, such as `applications/platform/x`, SHALL be taken as the stored resource that its type, bucket and name identify, whatever the merged configuration holds under the same short name. A target that does not exist SHALL NOT be listed, and neither SHALL a platform blob that the merged configuration skipped as invalid, as it is not when reached by its short name. A selected root is examined in either case.

#### Scenario: URL form beside a Model of the same name
- **WHEN** an Application's `dependencies` names `applications/platform/x` and a Model holds the short name `x`
- **THEN** the Application `x` is listed and the Model is not

#### Scenario: URL form of a skipped platform blob
- **WHEN** an Application's `dependencies` names `applications/platform/x` by URL and the merged configuration skipped that blob as invalid
- **THEN** nothing is listed for it and its references are not followed

#### Scenario: Skipped platform Model as a root
- **WHEN** an explicit admin names `models/platform/x` as a root, the merged configuration skipped that blob as invalid, and its `dependencies` names the platform Interceptor `i`
- **THEN** the Model is the root and is listed with the edge to `i`, while the same Model reached as a dependency by an Application is not listed
