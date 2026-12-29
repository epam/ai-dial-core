## Context

On this PR branch, entity GETs read the merged configuration and fetch blob metadata on the blocking executor.
Schema GETs use a separate read handler with the same metadata helper. The fix returns the already-fetched ETag
and lets conditional failures reach the existing error handler. Bucket bindings and response projections stay unchanged.

## Effect per request

None: the same asynchronous metadata fetch is retained. No additional Core passes, body copies or parses, Redis
round trips, or blob round trips are introduced; successful responses gain the already-fetched ETag.

## Code map

- `ConfigResourceController.java:handleSingleGet`, `handleSchemaGet`, `evaluateConditionalGet`, `handleWriteError`:
  return the ETag and dispatch conditional failures on the existing read paths.
- `EtagHeader.java:validate`, `ProxyUtil.java:etag`: conditional-header parsing and If-Match-first evaluation.
- `ProxyContext.java:putHeader`, `exposeHeaders`, `respond`: emit the ETag and dispatch 304 or 412.
- `ConfigResourceConditionalHeaderTest`: parameterized HTTP coverage using each type's existing bucket binding;
  `createEntity` creates a fixture with PUT and returns its ETag.
- `docs/error_codes.md`: remove the incorrect GET/HEAD exemption from the 412 description.
- `openspec/specs/config-store/spec.md`: retain the development baseline and archive only this requirement delta.
