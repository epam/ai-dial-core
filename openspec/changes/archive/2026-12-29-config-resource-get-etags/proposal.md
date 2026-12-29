## Why

Blob-backed config GETs must return the stored ETag and enforce If-Match. The old metadata helper only handled
matching If-None-Match and discarded the ETag on successful reads.

## What Changes

- Return and expose the stored ETag on successful config entity GETs.
- Enforce If-Match before If-None-Match, preserving 304 responses and returning 412 on a stale If-Match.
- Parameterize regression tests for models, roles, keys, routes and schemas; correct the 412 documentation.

## Capabilities

- `config-store`: modify `Per-entity GET is blob-only` to cover GET If-Match and ETag scenarios.

## Impact

- Motivation: [PR #1603](https://github.com/epam/ai-dial-core/pull/1603). This records its ETag and conditional GET fix.
- Use the existing `config-store` capability from `development` as the archive baseline; retain its other requirements.
- Out of scope: settings, invalid-entity projections, bucket bindings, file-config reads, listings and writes.
