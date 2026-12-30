## Context

Most config entity GETs read the blob and its metadata together. Keys and routes still read the merged configuration
and fetch metadata separately on the blocking executor. The fix returns that ETag and lets conditional failures reach
the existing error handler. Development's blob-backed reads, bucket bindings and projections stay unchanged.

## Effect per request

None: key and route GETs retain the same asynchronous metadata fetch; other types keep their existing read paths.
No additional Core passes, body copies or parses, Redis round trips, or blob round trips are introduced.

## Code map

- `ConfigResourceController.java:handleSingleGet`, `evaluateConditionalGet`, `handleWriteError`: return the key/route
  ETag and dispatch conditional failures; `handleSingleGetFromBlob` retains other types' existing behavior.
- `EtagHeader.java:validate`, `ProxyUtil.java:etag`: conditional-header parsing and If-Match-first evaluation.
- `ProxyContext.java:putHeader`, `exposeHeaders`, `respond`: emit the ETag and dispatch 304 or 412.
- `ConfigResourceConditionalHeaderTest`: parameterized HTTP coverage using each type's existing bucket binding;
  `createEntity` creates a fixture with PUT and returns its ETag.
- `docs/error_codes.md`: remove the incorrect GET/HEAD exemption from the 412 description.
- `openspec/specs/config-store/spec.md`: retain the development baseline and archive only this requirement delta.
