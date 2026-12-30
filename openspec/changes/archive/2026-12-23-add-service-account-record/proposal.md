# Proposal

## Why

Spending-limits M2.5 (epic #2543) makes every credential call a call of a subject, the Virtual User (VU). A service VU
has no token to carry its identity, so Core has to store it: a record that holds its id and its stored claims, and a
space of its own for its resources, and later for its keys. Every later M2.5 issue (hashed secrets, the VU as the authorization
context, the binding pointer, VU slices in counters) reads this record and writes into this space, so it comes first.

## What Changes

- A new managed record type `service_accounts`, stored in the `platform` bucket as `service_accounts/<sa-id>`, with the
  fields `id`, `displayName`, `owner`, `roles`, `disabled` and `description`. It is written through its own admin API
  only; a config file cannot declare it.
- `POST /v1/service_accounts/platform` creates a record and generates its id `sa-<UUID>`. `GET` and `PUT` on
  `/v1/service_accounts/platform/<sa-id>` read and update it. A `PUT` to an id with no stored record is refused;
  `DELETE` is refused: a VU is closed with `disabled: true`, and ids are never reused. A record without `roles` is
  accepted with a logged warning.
- The record is listed through `GET /v1/metadata/service_accounts/platform/`, as the other managed types are.
- A new physical bucket class `ServiceAccounts/<sa-id>/`, next to `Users/<user-id>/`. Its canonical bucket segment is
  the plain `<sa-id>` (not encrypted); Core maps it to the physical bucket the way it maps `public` to `public/`.
  Every resource route (`files`, `prompts`, `applications`, ...) addresses it by that segment.
- DIAL admins get `READ` and `WRITE` on every resource under `ServiceAccounts/**`. Nobody else has access. The `Keys/<deployment>/` application buckets and every other bucket class
  behave as before.

Out of scope, each its own issue under #2543: enforcement of `disabled` and `roles` at call time and a key being
authorized as its VU (#2548); hashed secrets, expiry and the `inference` scope of the key record (#2545, #2546,
#2547); the binding pointer and the credential ladder (#2549); keys in a service account bucket, that is the key API
binding `keys` to `sa-<UUID>` buckets, a key id that is not always `keys/platform/<name>` and the format of the key
record there (#2548, where a key under `keys/<sa-id>/` becomes a credential; until then `keys` binds only the
`platform` bucket); keys and PATs in a user bucket (#2551); admin `apply` and system export
of VU records or of `ServiceAccounts/` buckets; delegation of the VU space to non-admins (a later milestone).

## Capabilities

### New Capabilities

- `service-accounts`: the service Virtual User record, its generated id and lifecycle, and its bucket class
  `ServiceAccounts/<sa-id>/`.

### Modified Capabilities

- `resource-access-control`: a bucket segment `sa-<UUID>` is a plain bucket name, and the admin grant covers
  `ServiceAccounts/**`.
- `request-routing`: `service_accounts` joins the config entity routes, and `POST` on the bare collection URL is
  routed.

## Impact

- Motivation: issue #2544, child of #2543 (design §1). Covers every point of #2544 except what the Out of scope
  paragraph lists. Two departures from its text. Keys in a service account bucket (the `keys` binding, `Key.ID_PREFIX`
  and the key records) move to #2548, because the record format changes in #2545 to #2549 and the key API writes a
  key through a descriptor fixed to the `platform` bucket today. The admin grant is `READ` and `WRITE`, not `SHARE` (a
  share decrypts the owner bucket segment, which a VU's plain segment is not).
- Depends on nothing. #2545-#2553 depend on this change.
- Modules: `config` (the record), `storage` (`ResourceTypes`), `server` (routes, controller, store, access rule,
  descriptor factory, file config check). Tests in the server module; docs in `docs/` and
  `docs/open_api_core.yaml`.
