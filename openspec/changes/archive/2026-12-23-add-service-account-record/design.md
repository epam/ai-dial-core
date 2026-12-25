# Design

## Context

Core keeps its managed config entities as blobs in the `platform` bucket and merges them into one in-memory config; a
write goes through a controller that stores the blob and tells this pod's merged config, and the other pods follow
through a replica event. Policies and policy assignments have a controller of their own for this, with admin-only
access and a folder inside the type. Private resources live in `Users/<user-id>/` or `Keys/<project>/` buckets, and a
resource URL names its bucket as the encrypted bucket location; the one place that turns that segment back into a
location is the resource descriptor factory, which also knows `public` and `platform` by name. Access to a private
resource comes from a list of permission rules; the admin rule gives rights on `public` and on review buckets only.
The key API binds `keys` to the `platform` bucket, and a key's id is always `keys/platform/<name>`. Nothing stores a
principal that has no token, and nothing gives a bucket to one.

## Decisions

### D1. The record has a controller of its own, not a case in the generic config controller
The generic controller is built for types written by `PUT` at a name the client chooses and removed by `DELETE`.
A service account is created by `POST` with a generated id, updated only, and never deleted. A
`ServiceAccountController`, shaped like the policy controller (admin gate, one stored record, `ETag` and `If-Match`,
write under the admin bucket locks, then apply to this pod's merged config), serves these rules without a flag in a
2,500-line class. A small `ServiceAccountService` over `ResourceService` holds the read and write of the blob.
**Rejected: a case in `ConfigResourceController`** - its `PUT`, `DELETE` and `POST` handling would each need an
exception for this one type.

### D2. `POST` creates and generates the id; `PUT` only updates
The id is `sa-` and `UUID.randomUUID()` in lowercase. `PUT` answers `404` when no blob exists under the id, so every
stored id is one `POST` generated, and the record needs no registry of issued ids. The `POST` URL is the bare
collection `/v1/service_accounts/platform`, which no existing route template matches (they need a `/` after the
bucket), so one new template carries it; the form with a trailing slash reaches the same controller through the config
entity template with an empty path.
**Rejected: `PUT` creates when it finds nothing, if the id matches `sa-<UUID>`** - a client could pick an id, and the
claim "Core generated it" would rest on a pattern only.
**Rejected: a stored list of issued ids** - one more record to keep in step with the blobs, for no check the `404`
does not already make.

### D3. A bucket segment `sa-<UUID>` is recognized by its shape, in the one function that decodes segments
`ResourceDescriptorFactory.fromUrl` maps `public` and `platform` to their locations before it tries to decrypt. It
gets a third case: a segment that matches `sa-` and a lowercase UUID maps to `ServiceAccounts/<segment>/`, with the
bucket name left as the plain segment. The pattern lives in the `config` module on the record class, so the factory,
the key API binding and the authorization read one definition. The access decision is not made here: the factory only
says where the bucket is, and the permission rules say who may use it.
A segment is not looked up in the stored records: that would put the merged config into a pure function and refuse a
URL for a reason that is not about the URL.
**Rejected: encrypt the segment like a user bucket** - the id is public by design (rules name it) and the encrypted
form would have to be decrypted to compare with it; the epic fixes the plain id.
**Rejected: a prefix such as `sa:`** - the epic fixes `sa-<UUID>`, and `:` is not in the bucket segment pattern of the
config routes.

### D4. Admin access to the bucket class is a permission rule of its own, with `READ` and `WRITE`
`AccessService` gets one more rule next to the admin rule: for an admin that is not a per-request key, a resource whose
bucket location starts with `ServiceAccounts/` gets `READ` and `WRITE`. The old admin rule stays as it is, so no
other bucket class changes. The config authorization service gets one branch for the same buckets, so the key API
agrees with the resource API. The rule does not look at stored records, so a bucket of an id with no record is open
to admins too; the epic states the grant as "full control over `ServiceAccounts/**`".
`SHARE` is left out: a share looks up the owner bucket segment with the decryption, which a plain segment fails, and
sharing from the space of a principal with no owner has no defined meaning yet.
**Rejected: extend the old admin rule to `ALL` on the new class** - it would hand out `SHARE`, which breaks on the
first use.
**Rejected: grant only for ids with a stored record** - puts a config lookup into every access check, and the window
between a create and the replica event on another pod would answer `403` for a record that exists.

### D5. Records are blob-only entries of the merged config, keyed by id
`SERVICE_ACCOUNT` is a managed type: a full rebuild reads the blobs of `service_accounts/` in the `platform` bucket,
checks each (parses, `id` equals the path) and records a failure as an invalid entity; a write and a replica event
apply one record. The map is `@JsonIgnore` on `Config`, so no file can fill it, and `FileConfigStore` fails the load
of a file with a top-level `serviceAccounts` or `service_accounts`, because `Config` ignores unknown fields and a
silent ignore would hide a mistake. Nothing reads the map in this change except the health and invalid-entity
reports; #2548 reads it at call time, which is why it is built now with the rest of the type's plumbing.
**Rejected: storage only, no merged config until #2548** - the type would then have a second plumbing path to move
later, and the invalid-record report would not exist.

### D6. Keys of a service account bucket are stored by a controller that registers nothing
`ServiceAccountKeyController` serves `GET`, `PUT` and `DELETE` on `/v1/keys/<sa-id>/<name>`, for admins. It binds the
body to `Key` (unknown fields refused), checks the body `id` against the canonical id `keys/<sa-id>/<name>`, encrypts
the secret field like a platform key, and stores the blob at `ServiceAccounts/<sa-id>/project_keys/<name>`, the folder a key has in the
`platform` bucket too. It does not touch
the key store, the merged config or any rebuild: the key is a stored record, not a credential. A `PUT` replaces the
record. The key record of a service account changes shape in #2545, #2546, #2547 and #2549 (expiry, hashed secret,
scopes, pointer), and #2548 makes it a credential, so the less this controller shares with the platform key path the
less those issues have to unpick.
**Rejected: make the platform key path bucket-aware** - it registers the secret in the key store and the merged
config, which would make a VU key a live credential with the platform key's rules before the VU is its authorization
context.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Bucket segment `sa-<UUID>` in a resource URL | `400 Url has invalid bucket` (does not decrypt) | names `ServiceAccounts/<id>/` | resource-access-control, Encrypted bucket names in resource URLs |
| Admin rights | `public`, review buckets, `public/deployments/` | and `READ`, `WRITE` on `ServiceAccounts/**` | resource-access-control, Admin access to service account buckets |
| Resource route (`files`, `prompts`, ...) with a `sa-<UUID>` bucket | `404 Route is not found` (the bucket segment has no dash) | routed to the resource API | resource-access-control, Encrypted bucket names in resource URLs |
| `keys` bucket binding | `platform` | `platform` and `sa-<UUID>` | config-store, Config resource URLs |
| Key id | `keys/platform/<name>` | also `keys/<sa-id>/<name>` for stored keys of a service account | config-store, Service account key id |
| Config file with `serviceAccounts` | ignored (unknown field) | load fails | service-accounts, Not declarable in a config file |
| `POST /v1/service_accounts/platform` | `404` | creates a record | service-accounts, Creation generates the id |

## Effect per request

None: a request that names no service account bucket takes the same passes. The one extra step is on a private
bucket segment in a resource URL, which is compared with the `sa-` shape before the decryption (a prefix test, then a
UUID match only for segments that start with it), and the new permission rule, which tests the bucket location prefix
of each resource of a lookup and returns at once for a caller that is not admin. A full rebuild of the merged config
reads one more folder: one blob listing of `service_accounts/` and one read per stored record. No measurement task:
no cost effect is claimed beyond these.

## Risks / Trade-offs

- A segment that looks like an account id but is not (uppercase, short) is read as an encrypted segment and answers
  `400`; accepted, the generated id is always lowercase.
- Admins can write into `ServiceAccounts/<id>/` for an id with no record (D4). The bucket is then reachable by no
  credential, and the record can never be created for that id, since ids are generated. Accepted as the epic's rule.
- A key stored in a VU bucket today holds a secret in the platform key shape that #2546 replaces. It is encrypted at
  rest and nothing reads it as a credential, so the exposure is the stored blob only; #2553 owns any rewrite.
- `SERVICE_ACCOUNT` joins `ResourceTypes.EVENT_TYPES` in the release that first writes it. The usual rule is to list
  a type one release before a pod consumes it, so that every pod publishes it; here only this release writes the type,
  so every writer already publishes it, and a pod of an older release ignores the event.
- `disabled` can be set back to `false` (the epic calls it a flag and a tombstone): the record cannot tell a mistaken
  close from a final one, and Core keeps the id and the bucket either way.

## Migration Plan

None. The type, the bucket class and the routes are new, and no stored record or bucket changes. On a rollback to a
release without them, the `service_accounts/` blobs and `ServiceAccounts/` buckets are left where they are and
ignored (a rebuild scans only the types it knows), the routes answer `404` again, and an `sa-` bucket segment answers
`400` again.

## Code map

- Record: new `config/.../config/ServiceAccount.java` (fields, the `sa-<UUID>` pattern and `isId`), a
  `serviceAccounts` map with `@JsonIgnore` in `config/.../config/Config.java`, and a prefix helper next to
  `Key.java:ID_PREFIX` for `keys/<bucket>/`.
- Type: `storage/.../resource/ResourceTypes.java` (`SERVICE_ACCOUNT("service_accounts", ...)`, `of`, `EVENT_TYPES`),
  like `POLICY_ASSIGNMENT`.
- Routes: `data/RouteTemplate.java:CONFIG_RESOURCE` and `CONFIG_RESOURCE_METADATA` (type list), a new template for the
  bare collection, and the bucket group of every resource route (resources, files, the skill and project routes, the
  toolset repair route), which takes the shared fragment `data/RouteSegments.java` so that it accepts the plain account
  id next to an encrypted name; `controller/ControllerSelector.java:configResourceController` and its `post(...)` wiring, where
  `PolicyController.serves` is the pattern to follow; `configResourceMetadataController`.
- Record API: new `controller/ServiceAccountController.java` (model: `PolicyController.java:handle`, `handlePut`,
  `applyStoredWrite`) and `service/ServiceAccountService.java` (model: `PolicyService.java` on `ResourceService`); the
  locks are `MergedConfigStore.ADMIN_BUCKET_LOCATIONS`.
- Keys of a VU bucket: new `controller/ServiceAccountKeyController.java`; reuse `config/KeyValidator.java:validateBodyId`,
  `service/config/ConfigEntityCodec.java:treeToEntity`, `config/SecretFieldProcessor.java:encryptFields`.
- Binding and authorization: `security/EntityBucketBinding.java:isAllowed` (the `keys` entry and a new
  `service_accounts` entry), `security/AdminRoleAuthorizationService.java:isAuthorized` (one branch before the
  owner check), `controller/ConfigResourceMetadataController.java` (the bucket location for a listing, today
  `bucket + "/"`).
- Bucket class: `util/BucketBuilder.java` (a `ServiceAccounts/%s/` pattern beside `USER_BUCKET_PATTERN`),
  `util/ResourceDescriptorFactory.java:fromUrl` (the decode site), `security/AccessService.java:getAdminAccess` and
  `permissionRulesBesidesUnitRoles` (the new rule), `config/ResourceAccessType.java` (a `READ_WRITE` set).
- Merged config: `config/MergedConfigStore.java` (`MANAGED_TYPES`, `deserializeReplicaEntity`, `decryptManagedEntity`,
  the `applyEntityWrite` / `applyEntityDelete` switches, the replica path's bucket check, `isShortNameKeyed`),
  `config/PlatformEntityLocationStrategy.java:resolveBucket`, `config/MergedConfigStore.java:addBlobEntity` (the id
  check, so that a mismatch is a skipped entity in every mode), `config/FileConfigStore.java` (the refusal, beside
  `rejectCanonicalShapedKeys`); `openapi-generator/.../AnnotationEndpointCollector.java` lists the record controller.
- Left alone and checked by tests: `service/config/ConfigValidationService.java` and the manifest kinds (no manifest
  kind for this type), `ConfigResourceController.java` (platform keys), `util/BucketBuilder.java:buildInitiatorBucket`
  and every `Keys/` pattern site.
