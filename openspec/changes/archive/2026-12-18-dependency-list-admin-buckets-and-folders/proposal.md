## Why

Two gaps stopped `list-dependencies` from replacing the schema traversal that the chat flow does by hand. An explicit admin gets `400`
for an Application in their own bucket, so the admin's chat flow cannot use the call at all. A folder that an Application references
gives no item, so the copy of an Application to an org unit and the sharing of folders still need their own traversal: a non-admin
gets `403` when they ask Core for those folders directly, so the list is the only place that can name them.

## What Changes

- An explicit admin may name as a root, and is told the dependencies in, a user bucket that they may read: their own bucket or one shared
  with them. The right to read is decided as for any other caller, so admin standing does not widen it. `public/`, `platform/` and the
  file configuration keep the admin treatment (no right-to-read check, no `user_roles` check). A root in another user's bucket that is
  not shared with the admin, in a review bucket or in an app bucket is still `400`, and the message now says what is accepted.
- A reference to a folder (a URL that ends with `/`, in `dependencies` or under a `dial:resource` / `dial:file` marker) becomes a node of
  the graph, for every caller, with an edge from the resource that names it and the pointers of the references. The node is a leaf: Core
  does not check that the folder exists, does not check the caller's right on it and does not list what is under it. A folder of an
  unsupported type or in an unsupported location, in `platform/`, or the root folder of a bucket still gives no node. `icon_url` still
  lists a file only.
- Everything else in the answer is as before: no new field, the same order, the same limit (a folder counts toward
  `dependencyList.maxResources`).

## Out of Scope

- Expanding a folder, or checking that it exists or that the caller may read it.
- A folder as a root of the request, which stays `400`.
- Roots other than Applications, a `folders` field, `function.source_folder` (still not examined).
- Changing how the consumers (application copy, folder sharing) use the list.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `dependency-listing`: the admin requirement (it now leaves user buckets to a requirement of their own), the rule that a reader's right to
  read decides what is listed (a folder is the exception), the walk's list of what it stops at (a folder is no longer one), and the
  `url` requirement (a folder URL is not accepted as a root). Two new requirements: the user buckets an admin may read, and how a folder is a node.

## Impact

- Motivated by a review comment on the integration of `list-dependencies` into the chat flow. It has two points, and this change covers
  both: admin-owned Applications return `400`; folder references are missing.
- Supersedes: 2026-11-26-dependency-list D3 (the admin policy no longer ends at `public/`, `platform/` and the file configuration).
- Supersedes: 2026-11-26-dependency-list D6 for a folder (a folder the caller may not read is listed, not left out).
- Code: `AdminAccessPolicy`, `UserAccessPolicy`, `DependencyTypePolicy`, `DependencyWalker`, `DeploymentEdgeDiscovery`,
  `DependencyListController` (the message and the `@ApiResponse` text), `docs/dependency-list.md`.
- Existing callers that read every `url` of the graph as a non-folder resource now meet folder nodes; a trailing `/` tells them apart.
- Built on the graph answer of `2026-12-14-dependency-graph-response` (nodes, edges, pointers); the first version of this change was
  written against the list answer that it replaced.
