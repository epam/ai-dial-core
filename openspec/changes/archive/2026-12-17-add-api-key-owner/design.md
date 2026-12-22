# Design

## Context

Core stores API-managed keys as typed configuration blobs and reads file keys from the dynamic configuration. The
file-key API denies reads because file-key names are secrets.
The key API replaces a key on `PUT`, keeping omitted secrets but not ordinary fields. Manifest apply and file-key
migration write the same key type. A request from a project key copies that key into a per-request Redis record, and
child calls copy the record onward. Older Core versions reject unknown fields on the key type.

## Decisions

### D1. Store `owner` as an optional, unvalidated contact string

Add `owner` to `Key`, serialize it only when non-null, and expose it like other non-secret key fields. Do not derive it
from the authenticated user or use it for access or costs. It can be an email address, a name, or another contact value;
Core does not verify it. The empty string is a value, while null and absence mean no contact.
**Rejected: require an email address** - the client asks for a contact point, not necessarily an email.
**Rejected: generic metadata** - a named field meets this request without introducing a general-purpose schema.

### D2. Replace the contact on writes, like other non-secret fields

`PUT` and manifest apply replace `owner`; omission or null clears it. A client updating another property must send the
current owner to retain it. File migration copies it with the rest of the key. Key secrets keep their existing rules.
**Rejected: preserve an omitted owner on update** - it would make this non-secret field unlike ordinary replacement
fields and require a special merge rule.

### D3. Keep the existing per-request key copy

The original key already travels in per-request Redis records. Retain that behavior, including a non-null `owner`, and
omit a null owner in every serialization path. This avoids another per-request copy or field-specific transformation.
The contact is stored as ordinary configuration and Redis data, not as a secret.
**Rejected: remove owner from per-request records** - it adds a special copy path solely to omit one field.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Key contact in blob, API and file key | No `owner` field | Optional client-supplied owner; file-key reads stay denied | config-store: API key owner contact |
| Key replacement | No `owner` to replace | Sent string replaces; omitted or null clears | config-store: PUT upsert and conditional headers |
| Per-request key Redis record | No `originalKey.owner` | Owner present only when set; child copies it | app-to-model-accounting: Key contents for a root request; Key contents for a child request |

## Effect per request

| Call | Today | After | Measured by |
|---|---|---|---|
| Project key call minting a per-request key | One key record with `originalKey` | Same passes and Redis round trips; a set owner adds a serialized field | Existing key serialization |
| Key without owner | No owner bytes | No owner bytes; same passes and Redis round trips | Null-omitting field annotation |

No request-flow or storage code changes: no forwarded request body is copied or parsed and no additional Redis or blob
round trip is added.

## Risks / Trade-offs

- [Older pods reject a key blob or a per-request `originalKey` carrying `owner`] - do not set it until every pod is
  upgraded; follow the rollback steps before running an older version.
- [The contact can be personal data and is copied into Redis] - treat it as ordinary configuration data, not a secret.
- [An old client replacing a key without owner clears it] - clients that keep it must send it back on replacement.

## Migration Plan

1. Upgrade all Core instances before adding `owner` to file configuration, API keys or manifests. Existing keys need no
   migration. Once all instances are upgraded, populate contacts from the client's source as needed.
2. To roll back, stop issuing owner-bearing keys, remove `owner` from every key blob and file configuration and ensure
   the changes have reached all instances. Drain or stop chains that can mint owner-bearing child keys, including
   background jobs; wait until all existing owner-bearing per-request records have expired. Their TTL depends on the
   configured per-request and background-job TTLs and can be reset on record updates. Only then downgrade.
3. Restore or import an archive containing `owner` only on a version that understands it; before a rollback, remove the
   field from any configuration or archive that will be loaded by an older version.

## Code map

- `config/Key.java` - add the field with null omission; retain secret and id serialization rules.
- `server/controller/ConfigResourceController.java:handlePut`, `handleGet`, `handleSingleGet` - key replacement and
  read; `server/service/config/ConfigEntityCodec.java:treeToEntity`, `serializeForBlob` - typed blob conversion.
- `server/service/config/ConfigManifestSupport.java:parseManifest`, `ConfigApplyService.java:applyKey` - manifest
  binding and write.
- `server/controller/ConfigFileMigrateController.java:collectKeys`, `FileConfigController.java:handle` - file key
  migration and read denial.
- `server/data/ApiKeyData.java:initFromContext`, `server/security/ApiKeyStore.java:assignPerRequestApiKey` - root and
  child record construction and storage. `ProxyUtil.java:convertToObject` reads the Redis record.
- `docs/dynamic-settings/keys.md` - document the contact. CI generates `docs/open_api_core.yaml` from the Key schema.
