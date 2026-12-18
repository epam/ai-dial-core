# Design

## Context

The request of the dependency list names its roots by URL, and the type in the URL decides what the walk does with a root. Today the type policy marks one type, the Application, as a root; every other type is refused with a `400` before any access check. The walk itself does not care what the root is: it reads the stored body of the root, binds it to its type and follows its references, exactly as it does for a dependency. It already does that for a Model, an Interceptor and a ToolSet, which an Application can name. The access rules differ by caller. An explicit admin names roots in `public/` and `platform/`. Any other caller names what they may read, and a root in `platform/` is refused with `403` before the resource is looked up, so the answer does not say whether it exists. A Model and an Interceptor lie only in `platform/`, and a ToolSet in `public/`, `platform/` or a user bucket.

## Decisions

### D1. Each type has its own root flag, and the three types turn it on
`DependencyTypePolicy` keeps an explicit `isRoot` for every type, and Model, Interceptor and ToolSet get `true`. The type table is where a reviewer reads what the endpoint accepts, and the access rules and the messages are written for the types in it.

**Rejected: roots are every type that the walk examines** - a type that is examined later (a Router, an Alias) would become a root without anyone deciding its access rules, its message and its place in the spec.

### D2. A ToolSet root may lie in a user bucket for a caller who is not an admin
The policy of such a caller already lists a ToolSet of a user bucket as a dependency, decided by the right to read. A root follows the same rule: the caller's own bucket, a bucket shared with them, or `public/`, when they may read it. An explicit admin keeps the rule that a root lies in `public/` or `platform/`, so a ToolSet in a user bucket is a `400` for them, as an Application is.

**Rejected: a ToolSet root only in `public/` and `platform/` for everyone** - a user could list their own ToolSet as a dependency of their Application and not as a root, which the same code would explain by nothing.

### D3. A ToolSet in `public/` is a root by the right to read, not by `user_roles`
In `public/` a ToolSet is a stored resource, and the walk lists it as a dependency by the right to read. The roles of a deployment decide only for an entity of the configuration (`platform/` and the file), where the name resolves to the entity the merged configuration holds. A root follows the dependency rule.

**Rejected: check `user_roles` of a public ToolSet for a root** - a ToolSet would be listed as a dependency and refused as a root for the same caller.

### D4. A Model and an Interceptor are roots for an explicit admin only
They lie only in `platform/`, and a root in `platform/` is refused with `403` for anyone else, whether or not it exists. The answer must not depend on existence, and the roles of a platform deployment can be read only by its name in the merged configuration, which differs for a name that exists and one that does not, and for a name that several platform blobs hold.

**Rejected: admit a caller to a platform root when the roles of the deployment admit them** - a second rule for roots next to the dependency rule, and a `403` that depends on the existence of the resource.

### D5. The `400` message names the four types and the `404` message says "resource"
The message of the parser says that the item must be an Application, a Model, an Interceptor or a ToolSet, and holds no submitted value. A root that does not exist is `A selected resource does not exist`, for every type, because the text must be true for a Model and cannot depend on the caller. The two messages of the list itself, for an empty `resources` and for more than 100 items, say "item" and no longer "Application", for the same reason.

**Rejected: keep "Application" in both messages** - it says Application about a missing Model.

**Rejected: a `404` text for each type** - the walk would carry the type into the message, and the texts would differ for the same request shape.

### D6. An entity that only `aidial.config.json` defines stays unnameable
The request holds a `url`, and such an entity has none. The URL `models/platform/<name>` names a stored blob and answers `404` when only the file defines the Model. The access policy of an admin already refuses a root of the file configuration.

**Rejected: a form `{type, name}` in the item** - it changes the request, adds a second way to name a root and a root without a path, and needs its own access rules.

### D7. A root in a location that does not hold its type is a `400` with its own message for an admin and a `403` for anyone else
A Model and an Interceptor lie only in `platform/`, so `models/public/m` names a place where none can be. The policy of an admin refuses it, and the old text, `must be in public/ or platform/`, would say the opposite of what is true for a root that is in `public/`. The admin is told what is wrong, as for every other root they cannot use, with a message that has no part taken from the request: `resources[<i>] is in a location that does not hold its type`. Any other caller gets the `403` of every root that their policy does not admit, so the answer does not say whether the resource exists. An Application and a ToolSet lie in both `public/` and `platform/`, so for them the case does not arise.

**Rejected: keep the text `must be in public/ or platform/`** - it contradicts the URL it answers.

**Rejected: a `403` for an admin as well** - an admin is told what is wrong with a root, and nothing about existence is disclosed, because the refusal comes before any lookup.

**Rejected: let the walk answer `404`** - the location is wrong for the type whatever lies there, and a `404` would suggest that the resource may exist in that place.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Types that can be a root | Application | Application, Model, Interceptor, ToolSet | The request names the roots |
| A Model or an Interceptor as a root, explicit admin | `400` | `200` | The request names the roots |
| A Model or an Interceptor as a root, any other caller | `400` | `403`, whether or not it exists | A root is authorized before it is looked up |
| A ToolSet as a root, any other caller | `400` | `200` in the caller's own, a shared or the public bucket when they may read it; else `403` | Any other caller walks what they may read |
| A ToolSet in a user bucket as a root, explicit admin | `400` | `400` (it must be in `public/` or `platform/`) | An explicit admin walks public, platform and the file configuration |
| A Prompt, a File, a Skill, a schema or a folder as a root | `400` | `400` | An invalid request is refused with 400 |
| A Model or an Interceptor in `public/` as a root | `400` (`must be an Application`) | explicit admin: `400` with the message of the location; another caller: `403` | A root in a location that does not hold its type is refused |
| The text of the `400` for a type that cannot be a root | `must be an Application` | `must be an Application, a Model, an Interceptor or a ToolSet` | An invalid request is refused with 400 |
| The text of the `404` for a root that does not exist | `A selected Application does not exist` | `A selected resource does not exist` | The dependency list is the list-dependencies operation of POST /v1/ops/resource |
| The text of the `400` for an empty `resources` | `resources must hold at least one Application` | `resources must hold at least one item` | An invalid request is refused with 400 |
| The text of the `400` for more than 100 items | `resources must hold at most 100 Applications` | `resources must hold at most 100 items` | An invalid request is refused with 400 |
| A Model, an Interceptor or a ToolSet as a root, when the merged configuration skipped its platform blob as invalid | not a root | examined, as a selected Application already is, while the same blob reached as a dependency is missing | A URL-form reference names the stored resource |

## Effect per request

None: a root is read once and bound to its type, as an Application root is, and a dependency of the same type is today. The extra work is a lookup of the type in the policy table. There is no new read, lock, setting or limit, and the limits on resources and references apply to the new roots as they do to Applications.

## Risks / Trade-offs

- **A client that relied on the `400` for a Model root gets a `200` or a `403`, and a client that matches the `404` text or the `400` text of an empty or an over-long `resources` gets a new text (D5)** → the endpoint is `x-preview`, and the table above lists each text.
- **A ToolSet in a user bucket is a root for the owner and for those it is shared with (D2)** → the same right to read that lists it as a dependency; the spec has a scenario for the own bucket and one for `public/`.
- **A Model that only the file defines cannot be a root (D6)** → the docs say so; a form without a URL is a separate change.
- **An admin sees the whole graph of a Model or an Interceptor** → nothing new: an admin already sees every dependency in `public/`, `platform/` and the file configuration.
- **The change modifies requirements that `dependency-graph-response` introduced** → they are in `development` since #2505 was merged, and the delta is validated against them.

## Migration Plan

None: no stored data, setting or stored shape changes. It is a release of an `x-preview` endpoint with more accepted roots and two new texts.

## Code map

Class names are in `server/src/main/java/com/epam/aidial/core/server`.

**Changed**
- `service/dependency/DependencyTypePolicy.java:TRAITS` and the comment of `Traits.isRoot`: `isRoot` is `true` for `MODEL`, `INTERCEPTOR` and `TOOL_SET`.
- `service/dependency/DependencyRequestParser.java:toRoot`: the message that names the four types.
- `service/dependency/DependencyWalker.java:Exploration.examine`: the text of the `404`.
- `service/dependency/AdminAccessPolicy.java:describeRefusedRoot`: what is wrong with a root that an admin may not name. A root outside `public/` and `platform/` keeps the message `must be in public/ or platform/`, and a root in them whose type is not kept there (D7) gets the message of the location.
- `controller/DependencyListController.java:buildList` (it calls that method) and its OpenAPI texts: the texts of the `400`, `403` and `404` answers. `docs/dependency-list.md` and the same texts in `docs/open_api_core.yaml`, which the merger keeps over the annotation.
- Tests: `DependencyRequestParserTest`, `DependencyTypePolicyTest` (the disposition of the three types), `DependencyAccessPolicyTest` (the roots of an admin and of another caller), `DependencyWalkerTest` (a root of each type, the `404` text), `DependencyListApiTest` and `DependencyListAccessApiTest` (the scenarios of the spec).

**Relied on unchanged**
- `service/dependency/AdminAccessPolicy.java:selectAllowedRoots`: a root of a type that can be a root, stored, in `public/` or `platform/`.
- `service/dependency/UserAccessPolicy.java:selectAllowedRoots`, `isRootCandidate`, `isUserBucketResource` and `USER_BUCKET_TYPES`: a stored resource of a supported type in `public/` or a user bucket, by the right to read.
- `service/dependency/DependencyWalker.java:Exploration.readTargets`, `loadDeployment`, `bindStored`: the root is read and bound like a dependency of its type.
- `controller/DependencyListController.java:buildList`: the refusal of a root that the policy does not admit, `400` for an admin and `403` for another caller (only the message of the `400` changes, see above).
