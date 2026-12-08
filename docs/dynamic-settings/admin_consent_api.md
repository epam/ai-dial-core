# **Admin Consent API**

This document describes the API through which a DIAL administrator approves an application's [resource dependencies](./applications.md#applicationsapplication_nameresourcedependencies). Until an administrator approves the declared list, the application receives only what each user consented to themselves ([the user's consent](./applications.md#the-users-consent)). Once the list is approved, every user who calls the application gets the entries they can access themselves. The list is approved as a whole; a user's consent, a star included, does not touch the approval.

---

## **🔑 Key Summary**

| **API**                    | **Method** | **Description**                                                          |
|----------------------------|------------|--------------------------------------------------------------------------|
| **Admin Consent Status**   | GET        | Shows whether the application's current list is approved, by whom and when. |
| **Grant Admin Consent**    | POST       | Approves the list the administrator reviewed.                            |
| **Withdraw Admin Consent** | DELETE     | Withdraws the approval.                                                  |

All three are available to DIAL administrators only, as defined by `access.admin.rules` in the static settings. When no admin rules are configured, nobody can manage admin consent. A per request API key never can, even one issued for an administrator's call.

`{deployment_id}` is the application's deployment id, the same as in `/v1/consent/{deployment_id}`: the name of an application from the config file, or `applications/{bucket}/{path}` for an application created through the API. An id that does not name an application is answered with `404`.

Only an application from a config file, in the public or a review bucket, or in the administrator's own bucket can be approved (`403` otherwise). An unpublished application in another user's bucket cannot, even one the administrator can read because it was shared with them or through the global reader role: its owner keeps control of it. A user's application is approved when it is published: the administrator reviews the publication, approves the review copy's list and then the publication, and the approval moves with the application; or approves the published application's list afterwards.

---

## **1. Admin Consent Status**

#### **Endpoint**

`GET /v1/admin-consent/{deployment_id}`

#### **Description**

Returns the approval state of the application's current `resource_dependencies`:

* `consented`: `true` when an approval exists and matches the current list — exactly the condition DIAL Core checks on every call.
* `stale`: `true` when an approval exists but the list has changed since; absent when there is no approval.
* `grantedBy`: Who approved: the administrator's user id, or the project of the API key used.
* `grantedAt`: When the approval was given, in epoch milliseconds.
* `grantedResources`: The approved resources, as declared at approval time: `url` is the declared `target.url`, `access` the approved rights.

An application that was never approved, or whose approval was withdrawn, is answered with `{"consented": false}`, an application without `resource_dependencies` included. An approval left after an application from a config file stopped declaring anything reads as `stale`.

#### **Response Body**

Not approved:

```json
{
    "consented": false
}
```

Approved:

```json
{
    "consented": true,
    "stale": false,
    "grantedBy": "admin",
    "grantedAt": 1793881453144,
    "grantedResources": [
        { "url": "files/{current-user}/reports/", "access": ["READ", "WRITE"] }
    ]
}
```

Approved, but the list has changed since — the application receives nothing until the new list is approved:

```json
{
    "consented": false,
    "stale": true,
    "grantedBy": "admin",
    "grantedAt": 1793881453144,
    "grantedResources": [
        { "url": "files/{current-user}/reports/", "access": ["READ", "WRITE"] }
    ]
}
```

---

## **2. Grant Admin Consent**

#### **Endpoint**

`POST /v1/admin-consent/{deployment_id}`

#### **Description**

Approves the application's `resource_dependencies` for every user. The request body lists the resources the administrator reviewed, one entry per declared dependency, in declaration order: `url` is the entry's `target.url`, `access` its `access`. DIAL Core stores the approval only when this list equals the application's current list; if the list changed after the administrator read it, the call fails with `409` and nothing is stored, so an approval always covers exactly what the administrator saw. Read the application's current list right before approving it — from `GET /v1/applications/{bucket}/{path}` or, for an application from a config file, from `GET /v1/admin/config/file/applications/{name}`.

[Delegated links](./applications.md#delegated-links) (`delegate: true`) are not part of an approval: list only the other entries. An application that declares delegated links only is answered `400`, as one that declares nothing, and its links work without an approval. Adding or removing a link needs no new approval; an administrator's write that leaves only links withdraws the approval.

Approving again replaces the previous approval.

#### **Request Body**

```json
{
    "resources": [
        { "url": "files/{current-user}/reports/", "access": ["READ", "WRITE"] }
    ]
}
```

`access` values are case-insensitive.

#### **Errors**

| **Status** | **When**                                                                                     |
|------------|----------------------------------------------------------------------------------------------|
| 400        | The body is missing or malformed, the application declares no `resource_dependencies`, or its deployment id is too long for an approval record. |
| 403        | The caller is not a DIAL administrator, the administrator cannot read the application, or it is not in a bucket that can be approved. |
| 404        | `{deployment_id}` does not name an application.                                              |
| 409        | The application's list changed since it was reviewed; read it again and approve the new list. |

---

## **3. Withdraw Admin Consent**

#### **Endpoint**

`DELETE /v1/admin-consent/{deployment_id}`

#### **Description**

Withdraws the approval. Calls started after the withdrawal no longer receive the application's resource dependencies, and a `required` entry fails them with `403`. A per request API key already issued for a call in progress keeps its grants until it expires. Withdrawing when there is no approval succeeds and changes nothing.

#### **Errors**

| **Status** | **When**                                                                          |
|------------|-----------------------------------------------------------------------------------|
| 400        | The deployment id is too long for an approval record.                             |
| 403        | The caller is not a DIAL administrator, or the administrator cannot read the application. |
| 404        | `{deployment_id}` does not name an application.                                   |

---

## **4. Lifecycle**

* Any change of the application's `resource_dependencies` — an added, removed or reordered entry, or changed rights — requires a new approval. Until then the status is `stale` (after an administrator's edit; a non-admin's edit deletes the approval, see below) and the application receives nothing.
* Deleting an application deletes its approval. An application created again at the same path starts unapproved. An update that removes the list deletes the approval too: restoring the list needs a new approval.
* A non-admin write keeps the approval only when the only fields that changed are display fields — `display_name`, `display_version`, `icon_url`, `description`, `intro`, `description_keywords` — or `reference`; any other change — including `endpoint`, routing interfaces, `function`, the list itself — deletes the approval. A non-admin write of the application's external services (`PUT` or `DELETE /v1/applications/{deployment_id}/external-services/{id}`) deletes it too. The application is compared as it will be stored: fields `GET` adds or computes (`author`, `created_at`, `updated_at`, an external service's auth statuses), what the write keeps from the stored application (a function application's deployment state, omitted `external_services`, omitted secrets) and an external service's secret are not changes, so a read-modify-write that changes only a display field keeps it. A non-admin write that omits `resource_dependencies` inherits the stored list. An administrator's edit to other fields keeps it.
* Moving an application, publishing it included, takes its approval to the new deployment id. A copy is another application and starts unapproved, also when it overwrites an approved application and when it fails after writing the application. A publication updated to another source application starts its review copy unapproved, even under the same target.
* An application whose deployment id is too long for an approval record (the record path is the id plus about 20 characters, within the storage path limit) cannot be approved, so its dependencies never resolve; it can still be deleted.
* A withdrawn approval reaches a key that carries a star the approval covered from its next request; an administrator's edit of the list reaches it only from the next call.
* An application removed from a config file keeps its approval. While the application is absent, the approval cannot be withdrawn (`404`); an application added back under the same name with the same list is approved again.

---

## **5. Audit**

DIAL Core logs resource dependency events to the dedicated logger `DIAL_RESOURCE_DEPS_AUDIT`, so they can be routed and retained separately. Events never carry credentials or resource content.

| **Event**                          | **When**                                                                                  | **Fields**                                                                                                  |
|------------------------------------|-------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------|
| `resource_dependency_consent`      | An administrator grants or withdraws an approval, successfully or not.                    | `action` (`GRANT`, `WITHDRAW`), `outcome`, `actor`, `admin_user_id`, `application_id`, `targets`, `access_types`, `trace_id`, `reason` on failure |
| `resource_dependency_user_consent` | A user records or revokes a consent to an application's entries, or says No to its star (`POST /v1/consent/{id}` with `resourceDecline`; `targets` and `access_types` empty). | `action` (`DECIDE`, `REVOKE`, `DECLINE`), `outcome`, `actor`, `user_id`, `application_id`, `targets`, `access_types`, `trace_id`, `reason` on failure |
| `resource_dependency_grant`        | A call's resource dependencies were added to its per request API key.                     | `outcome`, `actor`, `user_id`, `application_id`, `source_deployment`, `targets`, `access_types`, `trace_id` |
| `resource_dependency_denial`       | Some entries of a call were not granted: not approved, not accessible to the user, or no per request API key to add them to. | same as `resource_dependency_grant`                                                                         |
| `resource_dependency_star_use`     | A star decided on use (`pendingStar`) gave its key a right the other rules had not: logged once per request in which it did, with the rights it gave. | same as `resource_dependency_grant`, with `targets` `*` and the rights the star gave |
| `resource_dependency_runtime_fail` | A `required` entry could not be granted and the call was rejected.                        | `outcome`, `actor`, `user_id`, `application_id`, `source_deployment`, `targets`, `trace_id`, `reason`        |
| `resource_dependency_consent_required` | A user's own call was refused before the start because the user's consent to the `required` star of the listed applications would fix it. | `outcome` (`CONSENT_REQUIRED`), `actor`, `user_id`, `application_id`, `source_deployment`, `applications`, `trace_id` |
| `resource_dependency_consent_required` (during the call) | An application's access to one resource was refused with `resource_consent_required` because the user's consent to its star would allow it. | as above, plus `resource`: the resource refused |
| `resource_dependency_consent_asked` | Core sent an application's `resource/consent` question to the user's chat (`ASKED`), or answered it `denied` at once because the user said No within the decline period (`DENIED`). | `outcome`, `actor`, `user_id`, `application_id`, `source_deployment`, `trace_id` |

* `outcome`: `SUCCESS`; `DENIED` when the caller is not an administrator; `NOT_FOUND`; `ERROR` for any other refusal (`400`, `403` for an application that cannot be approved, `409`) or failure. `resource_dependency_runtime_fail` is always `RUNTIME_FAIL`, `resource_dependency_consent_required` always `CONSENT_REQUIRED`.
* `actor`: Non-secret evidence of the caller: `project:<API key project>` and/or `azp:<JWT authorized party>`, or `unknown`.
* `admin_user_id`: The administrator's user id, or the project of the API key used — the same value as `grantedBy`.
* `source_deployment`: The deployment that made the call, or `root` for a call made directly by the user.

---

### **Summary of API Endpoints**

| **Method** | **Endpoint**                          | **Description**                         |
|------------|---------------------------------------|-----------------------------------------|
| GET        | `/v1/admin-consent/{deployment_id}`   | Admin consent status of an application. |
| POST       | `/v1/admin-consent/{deployment_id}`   | Approve the reviewed list.              |
| DELETE     | `/v1/admin-consent/{deployment_id}`   | Withdraw the approval.                  |
