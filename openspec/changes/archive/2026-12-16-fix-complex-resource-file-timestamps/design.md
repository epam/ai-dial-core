## Context

A complex resource is a marker (`.dial-resource`) plus the files under `v/{versionId}/`. The marker holds `size` and
`etag` per file. A single-file write copies every blob into a new version, so each blob gets a new `lastModified`.
The v2 files listing reads blobs with a plain jclouds listing, which returns no user metadata, and reports
`lastModified`. The v1 file metadata reads each blob's metadata (Redis or a blob HEAD), which carries `updated_at`.
Whole-resource copy passes only the etag as user metadata, so copied blobs lose `created_at`, `updated_at` and `author`.
The marker is already read on both paths, so it is the cheapest place for the values.

## Decisions

### D1. The marker holds the per-file timestamps and author
`ResourceFileMetadata` gains nullable `createdAt`, `updatedAt` and `author`. Both APIs overlay them on the blob values
(`firstNonNull(marker, blob)`), as `nodeMetadata` does for the resource item. `schemaVersion` stays: the fields are
additive and null when absent. `author` goes in too: the v2 listing loses it for the same reason, and a copied blob
loses it.
**Rejected: a detailed blob listing in v2** - one HEAD per file per request, and it does not fix copy and move.
**Rejected: carry the values in the copied blobs' user metadata** - fixes copy and move but not the v2 listing, and
repeats the values in two places.

### D2. Writers carry or stamp the values at the point they build the file map
- `copyOnWriteLocked` already clones the file map; untouched entries keep their values.
- `writeFile`, `copyPhysicalFile` callers (`putCopiedFile`): the written file gets `createdAt` of the entry it replaces
  (else its own), `updatedAt` of the stored blob and the `author` of the entry it replaces (else the caller), as for a
  plain file. The PUT response is aligned with the entry, so it and the marker agree. A file copied
  or moved to a new path is a new write there; its blob stores no `createdAt`, so it is created at its `updatedAt`.
- `copyResourceLocked`: copies the source entries as they are.
- Whole-resource `put`: an entry whose etag equals the old entry's etag is kept, with any empty field taken from the new blob so both APIs
  agree; a changed file keeps `createdAt`.
**Rejected: stamp every file on a whole-resource PUT** - what happens today; it hides which file changed.

### D3. Legacy markers fall back, they are not rewritten
A marker entry with no values reads as today. When `currentFileMetadata` rebuilds a map for a marker that has no
`fileMetadata` at all, it fills the values from the blob metadata it already reads. An entry with a map but no values
stays null until its file is written. No migration job.
**Rejected: backfill at startup** - needs a blob HEAD per file of every resource.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| v2 file `updatedAt` after a write to another file | time of that write | time of its own write | Timestamps and author of complex files |
| v2 file `author` | empty | the writer | same |
| File timestamps after resource copy/move/publish | the copy time, v1 `author` empty | the source values | same |
| Unchanged file after whole `PUT` | `now` | kept | same |

## Effect per request

None: v2 listing and v1 metadata read the marker they already read; no extra Redis or blob calls. A marker grows by about
60 bytes per file.

## Risks / Trade-offs

- Rolling deploy or rollback: an older Core reads the marker with Jackson's default of failing on unknown properties, so
  it cannot read a marker written by the new one. Roll back only before any complex resource is written, or accept a
  `@JsonIgnoreProperties(ignoreUnknown = true)` on the marker in a release ahead of this one.
- A legacy marker with a file map keeps the wrong v2 values until each file is written.

## Migration Plan

None: legacy markers read through the fallback in D3.

## Code map

- `FolderResourceMarker.java:ResourceFileMetadata` - add the fields.
- `ComplexResourceService.java:put` (whole PUT), `copyResourceLocked`, `copyOnWriteLocked`, `writeFile`, `putCopiedFile`,
  `copyPhysicalFile`, `currentFileMetadata` - stamp or carry the values.
- `ComplexResourceService.java:listFiles`, `readFileMetadata`, `nodeMetadata` (the overlay to reuse) - report them.
- `PublicationService.java` - calls `copyResourceLocked`; no change expected.
- Tests: `ProjectResourceApiTest`, `SkillResourceApiTest`, `SkillPublicationApiTest`, `ComplexResourceServiceTest`.
