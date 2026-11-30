# Design

## Context

The alias pass mints the target pass's per-request key with `READ` on the target's url in `perRequestSharedResources`
and the alias's name in `aliasName`. In the target pass, `DeploymentGrants.isGranted` reads that entry: `READ` on the
deployment's exact url skips the deployment's `userRoles`, its `accessibleByPerRequestKey` and the limits' role match.
The per-request permission API and the bake of an application's resource dependencies write entries of the same
record, so a `READ` they write counts as well. The key the target pass mints for an interceptor in front of the
target, or for a call back for it, gets the entry and `aliasName` again when the incoming key holds the grant of the
deployment the pass acts for; a router's decision stops both. To find that url, `DeploymentGrants.urlOf` decodes a
resource deployment's name and encodes it again. The key is stored in Redis as JSON, nulls included, and decoded with
unknown fields ignored; 0.50 and 0.51 refuse a key with a field they do not know.

## Decisions

### D1. The right to call is the url in `grantedDeployment`, next to the `READ` entry
The alias pass writes the target's url into `grantedDeployment`, a string of its own, and `DeploymentGrants.isGranted`
compares the deployment's url with it and reads nothing else. One string is enough: a key serves the pass of one
deployment. Only Core writes it: the per-request permission API takes resource urls and rights, and the bake of a
resource dependency writes entries only. The `READ` entry stays, for reading a resource target and for the listing.

**Rejected: `READ` on the url alone, as today** - an application could share `READ` on a resource deployment it reads
with another application, or with itself, and so call a deployment closed to per-request keys.
**Rejected: a flag on the entry** - every copy and merge of entries would have to keep it, and the per-request
permission API, which rewrites the entries of a key, would have to refuse it.
**Rejected: `grantedDeployment` without the entry** - a resource target would need its `attachedDeployments` entry
back to be read, and the listing would not show the grant.
**Rejected: an `EXECUTE` access type on the entry, written by Core only** - it is the form this right should take,
and alias-grant-as-shared-resource left it out of scope. The access types are `READ`, `WRITE` and `SHARE`, and the
set of all of them is used wherever Core means every right: what an owner or an admin holds, what a move needs,
what a revoke removes. A new type changes what that set means in each of those places, and the per-request
permission API would have to refuse it. The field stands in for that type until it exists.

### D2. `aliasName` and `grantedDeployment` are stored only when set
Both fields are left out of the stored key when null, as the key's budget fields are, so only the keys of an alias
call carry them.

**Rejected: storing them as other fields are, nulls included** - a 0.50 or 0.51 node refuses every per-request key a
new node writes during a rolling upgrade, with or without an alias, as it does today with `"aliasName": null`.

### D3. A resource deployment is matched by its name as it is; nothing is decoded
A config deployment is matched by its platform url (`DeploymentGrants.urlOf`, now for config names only), a resource
deployment by its name, which is its encoded url. The initial deployment is a deployment's name on chat completions and
Responses, and the decoded id from the path on deployments POST, so an interceptor's hop tries it as it is and encoded.

**Rejected: decoding and encoding again, as today** - a decoded id may hold a `%`: `50% off` fails to decode and
`50%faster` reads as an escape, so the interceptor's key gets no grant and its call back for the target answers `403`.

### D4. A key written with `lentDeployment` gets no fallback
A key a 0.50 or 0.51 node writes still decodes, but its lending is dropped.

**Rejected: reading `lentDeployment` as `grantedDeployment`** - it repairs only the hops from an old node to a new one.
The opposite direction fails as well (D2 cannot help an old node read a key with `grantedDeployment`), so the fallback
would repair half of a window that lasts for the rollout.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Right to call a deployment through a per-request key | `READ` on its url in `perRequestSharedResources`, from any source | its url in `grantedDeployment`, which only the alias pass writes | deployment-aliases "Grant of the target in the per-request key" |
| `READ` share of a deployment closed to per-request keys, from the per-request permission API or a resource dependency | the call is let through | `403` | deployment-aliases "Grant of the target in the per-request key" |
| Stored per-request key of a call without an alias | has `"aliasName": null` | has no `aliasName` | deployment-aliases "Alias name in the per-request key" (unchanged text) |
| Interceptor's hop on deployments POST of a resource target whose decoded name holds a `%` | no grant: the call back answers `403`, or the request fails | the grant goes on | deployment-aliases "Granted access is for the target pass only" (unchanged text) |

## Effect per request

None: the key of an alias call holds one string more, and the grant check compares a string in place of a map lookup.

## Risks / Trade-offs

- `grantedDeployment` holds one url. A later grant of several deployments in one key, such as a router's grant of its
  candidates, needs a set or another field.
- `grantedDeployment` stands in for an `execute` access type (D1). When Core gets that type, `EXECUTE` on the url in
  `perRequestSharedResources` is the record of this right, and this field is removed: one more change of the stored
  key, with the same cost for nodes of mixed versions as this one.
- A node of this version ignores a key field a later version adds, also one that narrows the holder's rights, and the
  per-request permission API, which decodes and rewrites the key on `grant` and `revoke`, drops it. A change that adds
  such a field has to count on nodes of this version.

## Migration Plan

none. A per-request key lives for one request. During a rolling upgrade from 0.50 or 0.51 an alias call fails when one
of its hops crosses versions: an old node refuses a key with `aliasName` or `grantedDeployment`, and a new node reads a
key with `lentDeployment` without the lending, so an interceptor's or a translator's call back for the target answers
`403` to a caller without a role on the target (D4). Calls without an alias are not affected.

## Code map

- Key: `ApiKeyData.java:initFromContext`, new `ApiKeyData.java:isServedDeploymentGranted`; `UrlUtil.java:encodePath`.
- Grant check: `DeploymentGrants.java:isGranted`, `DeploymentGrants.java:urlOf`, `DeploymentService.java:isGranted`.
- Initial deployment: `ChatCompletionsController.java:dispatch`, `DeploymentPostController.java:handleDeployment`.
- Stored key: `ApiKeyStore.java:assignPerRequestApiKey` with `ProxyUtil.java:convertToString`.
