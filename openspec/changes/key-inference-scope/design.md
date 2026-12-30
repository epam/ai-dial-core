# Design

## Context

A request that carries an API key is authenticated in `Proxy` before any route is picked. `ApiKeyStore` returns the
key's data: for a key from the config, the key itself as `originalKey` and no per-request key. Then `dispatch` asks
`ControllerSelector` for the first route entry whose method and pattern match. With no match it falls back to the
config routes. The controller checks roles, budgets and limits on its own. Keys are written only by DIAL admins:
`AdminRoleAuthorizationService` answers `403` to anyone else on `/v1/keys/platform/...`, and the apply, validate and
migrate endpoints are admin-only too. A key `PUT` replaces every non-secret field and keeps an omitted secret. Apply
and validate get the key already bound to the `Key` type, and the file migration turns each file key into a `Key`
manifest and sends it through apply. When a key calls an application, Core copies the key into the per-request
record in Redis, and Core versions before this change refuse that record if the copy has a field they do not know.

## Decisions

### D1. The gate sits in `Proxy`, between authentication and the handler, for HTTP requests only
`processAuthorizationResult` builds the `ProxyContext` and checks the gate before calling `dispatch`. A request is
gated when no JWT authenticated it, its key data has no per-request key, its `originalKey` has `scopes`, and the
selected route entry is not admitted by those scopes. `ControllerSelector.select` keeps its choice in the request's
local context, so `dispatch` reuses it and the route table is searched only once. Child passes of origin plugins and
alias target passes start in `dispatch` with a per-request key, so they never reach the gate. The refusal is an
`HttpException`, which `Proxy.handleError` writes.
**Rejected: the gate in `dispatch`** - `dispatch` also serves in-process child passes, so it would need a second
condition just to skip them.
**Rejected: a check in each controller** - there are dozens of controllers, and a controller added later without the
check would be open.

### D2. A create without `scopes` gets `["inference"]`, an update without it keeps the stored value, and `null` clears it
The key `PUT` and apply use the same rule. "Create" means nothing is stored at the canonical id (the stored blob for
`PUT`, the scratch config for apply). On an update, a missing field keeps the stored `scopes`, the same way a
missing secret is kept, so rotating the secret of a legacy key does not restrict it without anyone noticing. An
admin who wants an unrestricted key sends `"scopes": null`. Since only admins can write keys, no extra role check is
needed. #2548 adds one when VU owners can write keys.
**Rejected: default on every write** - re-saving a legacy key without the field, for example to rotate its secret,
would restrict it to inference and break an integration such as the Kafka consumer that writes assignments.
**Rejected: a separate signal for "unrestricted", such as a scope value `*` or a query parameter** - the vocabulary
is closed with one value, and `null` already means "no scopes" in the stored record.

### D3. `Key` records whether the body named `scopes`, so `PUT`, apply, validate and migration share one rule
Jackson calls a setter when a property is present, even with `null`, and does not call it when the property is
missing. `Key.setScopes` sets a `@JsonIgnore` marker that is excluded from `equals` and `hashCode` and is never
serialized. Each write path asks the marker whether to keep or default the value. The migration adds an explicit
`"scopes": null` to the spec node of a file key without scopes, so apply does not default it.
**Rejected: read the JSON node in each path** - apply and validate get an already bound `Key` from `AdminKeyManifest`,
so the request node would have to be passed through the manifest parsing as well.

### D4. Each route table entry carries an `inference` flag, and a new route is outside the scope until someone lists it
`ControllerRoute` gets a boolean, and `ControllerTemplate` exposes it. The admitted entries are listed in one place
in `ControllerSelector`, as method and `RouteTemplate` pairs. The `InterfaceDefinition` routes, the application
routes and the config-route fallback are also admitted. The admitted set is the one the proposal lists (the issue's
list plus the routes the reviewer of this proposal chose), and `ControllerSelectorTest` pins it route by route. The
gate decides on the entry Core actually selects, so a method a built-in path does not serve still falls through to
the config routes and gets the `404` it gets today.
**Rejected: a separate path allowlist** - two tables to keep in sync. It would also refuse with `403` the
wrong-method requests that get `404` today.
**Rejected: only the routes the issue names** - Claude Code with a key reads `/anthropic/api/oauth/usage`, and chat
clients call tokenize and truncate_prompt next to every completion. A key limited to inference would break exactly
those clients.

### D5. `scopes` never goes into a per-request key record
`ApiKeyData.originalKey` gets `@JsonIgnoreProperties("scopes")`, so the copy of the root key in Redis has no `scopes`
field, and key reads, which serialize `Key` directly, still show it. Nested hops are not gated (spec), so nothing
reads the field from a per-request record.
**Rejected: serialize it with the rest of the key** - every new key is scoped, so during a rolling upgrade old pods
would refuse the per-request record of every call such a key makes to an application.
**Rejected: a field only the blob mapper writes, with the read adding it back** - every read path (entity `GET`,
listing, file config inspection) would need to add it.

### D6. A key whose `scopes` lacks `inference` is admitted nowhere, instead of being invalid at load
The gate allows a route only when `scopes` holds `inference` and the route is in the set. No write path stores an
empty or unknown value, so such a stored value can only come from a later Core (after a rollback) or from a blob
edited by hand. Treating it as "nothing admitted" closes the key without touching the rebuild and replica paths.
**Rejected: mark it an invalid entity at load** - `ApiKeyStore` throws on an invalid key during a full rebuild, and
the replica path has no invalid-key handling to reuse.
**Rejected: ignore unknown values** - a later Core may give a scope a meaning that narrows the others, which this
Core cannot honour. The key would then get more than its writer meant, so refusing everything is the only safe reading.

### D7. Both new codes come in the DIAL error body
`invalid_scopes` (on the key `PUT`) and `credential_inference_only` come as `{"error": {"message", "type", "code"}}`
with `Content-Type: application/json`. `error.type` is `invalid_request_error` for the first and `permission_error`
for the second, built the way `ResourceConsentRequiredException.buildBody` builds its body. A failed manifest entry
carries the message only, as every manifest failure does.
**Rejected: plain text like the other key `PUT` 400s** - a client could not match a code, and `error_codes.md`
documents codes.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Key `PUT` or `Key` manifest creating a key without `scopes` | unrestricted key | key with `["inference"]` | New keys default to the inference scope |
| Such a key calling files, resources, shares, publications, config or ops routes | allowed by its roles | `403` `credential_inference_only` | Scope gate on root calls |
| A key write with `scopes` empty or unknown | field unknown: `400` (not bound to `Key`) | `400` `invalid_scopes` | Scope values |
| Key read | no `scopes` | `scopes` when set | Scopes field on a key |
| Stored keys, file keys, migrated file keys | unrestricted | unchanged | Scopes kept on update; Scopes of file keys |
| Per-request record of a key's call | copy of the key | the same copy, never with `scopes` | Per-request key record without scopes |

## Effect per request

None: the gate tests a few fields already in memory and reads the flag of the route entry that `dispatch` selects
anyway (the choice is kept in the request's local context). There are no extra Redis or blob round trips and no body
reads. Key writes do the same reads they do today: the prior `scopes` comes from the blob or the scratch config they
already read.

## Risks / Trade-offs

- [A client that creates keys through the API for file or resource work, such as an S2S integration, gets keys that
  only reach inference] -> it sends `"scopes": null`, or an admin re-`PUT`s the key with `null`. `keys.md` and the
  release notes say so.
- [A route added later is outside the scope until someone lists it] -> this is deliberate (fail closed).
  `ControllerSelectorTest` lists every entry, so adding a route forces a decision.
- [The config-route fallback is admitted, so a config route to a non-inference service is reachable by a scoped key]
  -> that route still has its own `userRoles` check, and its admin decides who may call it. This was the reviewer's
  choice (D4).
- [Application MCP is admitted and toolset MCP is not] -> invoking an application counts as inference (issue). A
  toolset is called by applications through per-request keys, which are not gated.
- [The marker of D3 is lost if code copies a `Key` before validation] -> only the write paths read it, and they read
  it on the object Jackson bound.

## Migration Plan

1. Deploy to every pod before creating or updating keys. A key written on a new pod has `scopes` and is an invalid
   entity on an old pod.
2. Tell API clients that create keys for anything but inference to send `"scopes": null`.
3. Rollback: before running an older Core, re-`PUT` every key created or updated after the upgrade with
   `"scopes": null` (or delete it), and remove `scopes` from file configs. An older Core cannot read a key blob or
   file config that has the field. Per-request records never carry it, so no record has to expire first.

## Code map

- `config/src/main/java/com/epam/aidial/core/config/Key.java`: the new `scopes` field (`@JsonInclude(NON_NULL)`, as
  `budget`) and the presence marker of D3. `Key.getMergedRoles` shows the `@JsonIgnore` style.
- `server/src/main/java/com/epam/aidial/core/server/config/KeyValidator.java:validateBudgetShape`: the model for a new
  `validateScopes`. `KeyValidator.validateFileKeyIds` runs it for file keys.
- `server/src/main/java/com/epam/aidial/core/server/config/FileConfigStore.java:loadConfig`: already turns the
  `validateFileKeyIds` error into a rejected config.
- `server/src/main/java/com/epam/aidial/core/server/controller/ConfigResourceController.java:handlePut`: in the key
  branch, beside `validateKeyForApiWrite` and `rejectInvalidBinding`, validate `scopes`, then default it (no
  `existingBody`) or keep the prior value (`existingBlobNode`). `ConfigResourceController.projectItem` serializes
  `Key` with `ProxyUtil.MAPPER`, so reads show `scopes` with no change.
- `server/src/main/java/com/epam/aidial/core/server/service/config/ConfigApplyService.java:applyKey`: the same, with
  the prior key from `scratch.getKeys()`.
- `server/src/main/java/com/epam/aidial/core/server/service/config/ConfigValidationService.java:validateOnly`: the
  `AdminKeyManifest` case runs `validateScopes`.
- `server/src/main/java/com/epam/aidial/core/server/controller/ConfigFileMigrateController.java:collectKeys`: adds
  `"scopes": null` to `specNode` when the file key has none.
- `server/src/main/java/com/epam/aidial/core/server/security/AdminRoleAuthorizationService.java:isAuthorized`:
  admin-only key writes, which D2 relies on.
- `server/src/main/java/com/epam/aidial/core/server/Proxy.java:processAuthorizationResult`: the gate. `Proxy.dispatch`
  and `Proxy.handleError` are unchanged.
- `server/src/main/java/com/epam/aidial/core/server/controller/ControllerSelector.java:select`,
  `ControllerSelector.api` and the `ControllerRoute` record, plus `ControllerTemplate.java`: the `inference` flag.
  `server/src/main/java/com/epam/aidial/core/server/data/RouteTemplate.java` names the routes.
- `server/src/main/java/com/epam/aidial/core/server/data/ApiKeyData.java`: the `originalKey` field (D5).
  `ApiKeyData.initFromContext` copies the root key into per-request records.
- `server/src/main/java/com/epam/aidial/core/server/ProxyContext.java`: the constructor takes the key from
  `apiKeyData.getOriginalKey()`.
- `server/src/main/java/com/epam/aidial/core/server/service/ResourceConsentRequiredException.java:buildBody`: the
  JSON error body to copy (D7).
- Tests to extend: `ConfigKeyTest`, `AdminApplyApiTest`, `AdminValidateApiTest`, `ConfigFileMigrateApiTest`,
  `controller/ControllerSelectorTest`, `config/KeyValidatorTest`, `config/FileConfigStoreTest`,
  `data/ApiKeyDataTest`. New: `CredentialScopesApiTest`.
