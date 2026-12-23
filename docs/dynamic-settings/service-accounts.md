# Service accounts

A service account is a stored record for a non-personal principal: a project, a team, an application or an external
system. It has a generated id, `sa-<UUID>`, and a space of its own for keys and resources
(see [The space of a service account](#the-space-of-a-service-account)). Core does not know what the account stands for;
that is up to the deployment.

Service accounts are API-managed records only. A config file cannot declare them: a file with a top-level
`serviceAccounts` or `service_accounts` field fails to load. All calls need the admin role.

## Record

| Field | Meaning |
|---|---|
| `id` | The generated `sa-<UUID>` (lowercase UUID). Set by Core; a body may repeat it but not change it. |
| `displayName` | Label for people. Not unique; never used in rules or buckets. |
| `owner` | Contact of the person responsible. Display only; it grants nothing. |
| `roles` | The roles of the account (interim): the claims every key of the account takes. An account without `roles` is accepted, and Core logs a warning, because it admits no deployment. |
| `disabled` | `true` closes the account. The record, its id and its bucket are kept. Default `false`. |
| `description` | Optional text. |

A body with any other field, or a field of another type, is refused with `400`.

## Calls

Create. The id is generated, and the body must not set it:

```bash
curl -X POST "$CORE/v1/service_accounts/platform" \
  -H "Authorization: Bearer $ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"displayName": "IMF", "owner": "account.manager@example.com", "roles": ["imf-api"]}'
```

The answer is `201` with the record, including its `id`, and an `ETag` header.

Read and update. A `PUT` replaces the whole record and never creates one: it answers `404` for an id with no record.
`If-Match` makes the update conditional (`412` when the record changed):

```bash
curl "$CORE/v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001" -H "Authorization: Bearer $ADMIN_TOKEN"
curl -X PUT "$CORE/v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001" \
  -H "Authorization: Bearer $ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"displayName": "IMF CI", "roles": ["imf-api", "imf-ci"]}'
```

Close. A record is never deleted (`DELETE` answers `405`), and ids are never reused. Set `disabled` instead:

```bash
curl -X PUT "$CORE/v1/service_accounts/platform/sa-3f2c9e1a-0000-4000-8000-000000000001" \
  -H "Authorization: Bearer $ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"displayName": "IMF CI", "roles": ["imf-api"], "disabled": true}'
```

List the records with `GET /v1/metadata/service_accounts/platform/`.

## The space of a service account

Every service account has a bucket `ServiceAccounts/<sa-id>/` in blob storage, next to `Users/<user-id>/`. It holds the
resource trees (`files/`, `prompts/`, `applications/`, ...), the key records of the account (`project_keys/`) and `limits/`.

* **Address.** In a resource URL the bucket is the plain account id, not an encrypted string:
  `/v1/files/sa-3f2c9e1a-0000-4000-8000-000000000001/report.txt`. Only the exact form `sa-` and a lowercase UUID names
  an account bucket; any other segment is read as an encrypted bucket as before.
* **Access.** Admins may read and write everything in an account bucket and its keys. Nobody else has access; no one
  gets `SHARE` there. Application buckets `Keys/<deployment>/` and every other bucket are unaffected.
* **Closing.** `disabled: true` keeps the bucket and its content. Core never removes the data when an account is
  closed.

The record itself is in the `platform` bucket (`service_accounts/<sa-id>`), outside the space, so nothing delegated
over the space can change `roles` or `disabled`.

## Keys of a service account

An admin stores a key record in the space of an account with `PUT /v1/keys/<sa-id>/<name>`, reads it with `GET` and
removes it with `DELETE`; `GET /v1/metadata/keys/<sa-id>/` lists the keys of the account. The key id is
`keys/<sa-id>/<name>`, and a body that sets another `id` is refused with `400`. The body is a key as for a platform
key, and its secret is encrypted at rest and never returned.

Such a key is only stored for now. It does not authenticate a request, and a config reload does not load it. A key
becomes a credential of its account in a later release.
