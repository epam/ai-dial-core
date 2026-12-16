# Proposal

## Why

A project or skill file reports a different `updatedAt` in the v2 listing and in the v1 file metadata, and Core resets
the timestamps and `author` of every file when a resource is copied, moved or published. DIAL Chat orders a project's
chats by the file `updatedAt`, so after any message in any chat the list falls into file-name order.

## What Changes

- Each file entry in the resource marker also holds `createdAt`, `updatedAt` and `author`, next to `size` and `etag`.
- A single-file write stamps only the written file; the other files keep their values.
- Whole-resource copy, move and publication carry the values over from the source marker.
- A whole-resource `PUT` keeps the values of a file whose etag did not change.
- The v2 files listing and the v1 file metadata report the marker values. A marker written before this change falls
  back to the blob values, as the resource item timestamps do.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `resource-listing`: adds a requirement for the timestamps and author of complex files in both metadata APIs.

## Impact

- Issue [epam/ai-dial-core#2462](https://github.com/epam/ai-dial-core/issues/2462): this change covers all of it.
- Out of scope: backfilling markers that exist today, the timestamps of the resource itself, plain files.
- Code: `FolderResourceMarker`, `ComplexResourceService`. One new stored field set (the marker grows by about 60 bytes per file).
