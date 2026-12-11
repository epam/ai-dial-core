# Proposal

## Why

The analytics row names the API key that started a chain by its id, `keys/platform/<name>`, which is the key's name. A
key deleted and created again under the same name gets the same id, so a consumer cannot tell the two keys apart. The row
needs an id that names one key for its whole life and changes when the key is deleted and created again.

## What Changes

- Every row that carries `api_key.id` for a key managed through the API (a blob under `keys/platform/`) also carries
  `api_key.uid`, a UUID string, in the same `api_key` object, on the same rows: the root's row, the rows below it, the
  router's row and a background Responses job's row.
- Core derives the uid from the key's canonical id and the creation time of its blob. An update of the key (a new `PUT`,
  a secret rotation, a role or budget change, a manifest apply) keeps the blob and its creation time, so it keeps the
  uid; a delete and a new create of the same name give a new one. Keys that exist before the upgrade get their uid at
  once, from their blob's creation time.
- The uid is not stored in the key and not settable: a `uid` in a key body is ignored, and key reads do not return it.
- A key from a config file has no uid: its row carries `api_key.id` only. `POST /v1/admin/config/file/migrate` creates
  the key's blob, so the migrated key gets a uid from then on.
- A system import keeps the uid of a key in the archive: it restores the blob's creation time from the archive.
- The per-request key and the background job record carry the uid down the chain, as they carry the key's id.

Out of scope:
- Budgets: they keep naming a key by its id (subject `key:<name>`), so a key created again under the same name keeps its
  counters and its budget binding, as today. Moving budgets to the uid changes which counters a key spends from and needs
  a counter migration: a separate change, if wanted.
- Returning the uid from key reads (`GET /v1/keys/platform/<name>`) or listings; the row carries the id and the uid
  together, which is what a consumer joins on.
- The consumer that maps row fields to columns, and any other analytics field.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `analytics-log`: adds "Uid of an API-managed key in the analytics row", beside "API key in the analytics row".

## Impact

- No issue. This change covers the point left out of `analytics-cache-ttl-key-router-pick` (Core PR #2492): an id of a
  key that survives a delete and a re-create. That change's D5 made `api_key` an object for this field.
- Dependency: stacked on #2492 (branch `feat/analytics-row-cache-ttl-key-router-pick`), which adds `api_key.id` to the
  row and passes the key's id down the chain. This PR merges after it.
- Code: `config` (`Key.uid`, in memory only) and `server` (where a key blob is loaded or written, the per-request key,
  the background job record, the analytics row).
- Records: a new optional field in the analytics row, in the per-request key and in the background job record. No new
  field in the key blob, and no change to blob metadata.
