# Proposal

## Why

The consumer team wants to replace its own walk over application type schemas with `POST
/v1/ops/resource/list-dependencies`, in two workflows: copying an Application to an org unit and sharing the folders an
Application uses. Two gaps block this. An explicit admin gets `400` for an Application in their own bucket, because the
admin walk only accepts `public/` and `platform/`. And the answer never holds a folder: a folder reference is logged as
`unsupported` and dropped, but a folder is exactly what the consumer needs to find. Non-admin users get `403` when they
open these folders through Core.

## What Changes

- An explicit admin may name an Application in a user bucket and gets dependencies in user buckets, under the rule a
  non-admin has there: their own bucket and what is shared with them. Admin standing does not widen it. A root in
  another user's unshared bucket is a `403`, the same whether it exists or not, as it is for a non-admin. A root in a
  location the walk never supports, such as a review bucket, stays a `400`, with a message that also names user buckets.
- A folder named under `dependencies` or a `dial:file` / `dial:resource` marker becomes a node of type `folder`, with
  its `url` (ending in `/`), `name` and `origin`, and an edge from each resource that names it, with the pointers. A
  folder is reported whatever the caller's right on it. It is never read, listed, expanded or checked for existence, and
  it does not count against `dependencyList.maxResources`.
- A folder is reported only when it is named in a body the caller may read. For an admin that is every listed
  resource. For any other caller it is a resource in `public/`, in their own bucket or shared with them, and not a
  `platform/` or file-configuration entity, which the caller may see but not read.
- Folder nodes come after every resource node, ordered by `url`, so the ids and order of the resource nodes are the
  same as they would be without folders.
- Answers that hold no folder reference and no user-bucket resource of an admin walk do not change.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the explicit admin's walk (user buckets under the non-admin rule, the `400` / `403` of a root),
  folder references as nodes, the `folder` node type and its fields, the order of nodes, and the resource limit.

## Out of scope

- Any copy, share or move operation in Core. The consumer only reads the graph.
- `function.source_folder`, `resource_dependencies` and `icon_url` stay out of folder discovery: the walk still does not
  examine the first two, and an icon is a file.
- Expanding a folder into its content, checking that a folder exists, or reporting the caller's rights on it.
- Review buckets, app buckets and other non-user locations for an admin. They stay unsupported, as today.
- A folder of a type the walk does not list (Conversations, Projects), a Skills folder (a Skill is itself stored as a
  folder, so the two cannot be told apart by URL), and a folder in `platform/`.
- `resource-dependencies` (the `resource_dependencies` field, consent and per-request keys) does not change.

## Impact

- Code: `service/dependency` (`AdminAccessPolicy`, `DependencyAccessPolicy`, `UserAccessPolicy`, `DependencyTypePolicy`,
  `DeploymentEdgeDiscovery`, `DependencyWalker`, `DependencyNode`), `DependencyListController` and its OpenAPI
  annotations. Docs: `docs/dependency-list.md`, `docs/error_codes.md`. The descriptions the OpenAPI merge keeps go into
  `docs/open_api_core.yaml` in the same commit.
- Tests: `DependencyListApiTest`, `DependencyListAccessApiTest`, `DependencyListLimitApiTest`, `DependencyWalkerTest`,
  `DependencyAccessPolicyTest`, `DeploymentEdgeDiscoveryTest`. Two existing admin tests expect `400` for another user's
  bucket and move to `403` or to a review-bucket root.
- Consumers: the endpoint is `x-preview`. A client that does not know the `folder` type sees new nodes and edges only
  for Applications that name folders, and the ids of the resource nodes do not move.
- Motivation: the consumer team's task "list-dependencies: admin-owned applications return 400; folder references are
  missing" (no issue number given). This change covers both points and their acceptance criteria.
