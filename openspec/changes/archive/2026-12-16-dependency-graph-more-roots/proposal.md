# Proposal

## Why

`POST /v1/ops/resource/list-dependencies` accepts only an Application as a root, although the walk already reads a Model,
an Interceptor and a ToolSet when an Application names them. A caller cannot ask what a ToolSet or a Model needs unless
some Application names it. Naming one of them as a root costs only the root rule, not a new walk or a new answer.

## What Changes

- A root may be an Application, a Model, an Interceptor or a ToolSet, named by its URL. The answer is the same graph
  (`roots`, `nodes`, `edges`); the root node has the `type` of its resource.
- An explicit admin names roots in `public/` and `platform/`. Any other caller names what they may read: an Application or
  a ToolSet in their own bucket, in a shared bucket or in `public/`. A Model and an Interceptor lie only in `platform/`,
  so they are a `403` for a caller who is not an admin, as a platform Application is today.
- A Prompt, a File, a Skill, a schema or a folder is still a `400`. The `400` message names the four types, and the `404`
  message says "resource" and no longer "Application".
- The two `400` messages of the list itself say "item" and no longer "Application": `resources must hold at least one item`
  for an empty `resources` and `resources must hold at most 100 items` for a longer one.
- A Model or an Interceptor named in `public/`, where none can be kept, is refused: a `400` with a message of its own for
  an admin, and a `403` for anyone else.
- A Model, an Interceptor or a ToolSet that only `aidial.config.json` defines has no URL and cannot be named.
- What a caller sees: a Model root was a `400` for every caller; it is now a `200` for an admin and a `403` for anyone
  else. The format of the request and of the answer, the limits and the access rules of the walk do not change.

## Capabilities

### New Capabilities
None.

### Modified Capabilities
- `dependency-listing`: the resources the request may name as roots, the access to a root by its type, and the texts of
  the `400` and `404` answers.

## Out of scope

- A Router, an Alias, and a Conversation, Prompt, File, Skill, Translator or Plugin as a root; the entities of access
  control (Role, Policy, Key, Route and the like) as roots.
- New references to follow: `resource_dependencies`, `Model.tokenizerModel`, `interfaces.*.translator`,
  `function.source_folder`.
- A request form `{type, name}` for an entity that only `aidial.config.json` defines. Roots stay stored resources with a URL.
- The answer, the limits (`maxResources`, `maxReferences`) and the access rules of the walk.

## Impact

- Code: `DependencyTypePolicy`, `DependencyRequestParser`, `DependencyWalker` (the `404` text), `DependencyListController`
  (the OpenAPI texts), `docs/dependency-list.md` and the texts of `docs/open_api_core.yaml`. No new setting and no new read.
- Tests: the parser, the type policy, the access policies and the API tests of the endpoint.
- Builds on: PR #2505 (change `dependency-graph-response`), which is merged into `development`. This change modifies
  requirements that it introduced, so it starts from `development` after that merge.
- Motivation: the question, on #2505, for which other entities the graph can be returned (no issue number). This change
  covers the first step, the three types that the walk already reads, and leaves out the rest, listed above.
- Supersedes: none. "Roots of a type other than Application" was a line of Out of scope in `dependency-graph-response`,
  not a decision `D<n>`.
