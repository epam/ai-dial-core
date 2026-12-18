## Why
Responses interceptors must share one encoded response ID and one caller metadata record. The previous mapping
format mixed origin routing with authorization and did not preserve this boundary across interceptor hops.

## What Changes
- Encode serving deployment, original response ID and optional configured upstream in `dialenc_` IDs.
- Replace mappings with metadata captured before interceptors and persisted once for stored responses.
- Authorize item operations before interceptors, without adding request-body forwarding.
- Keep buffered background completion local and wait for existing streamed event processing before checking terminal-row ownership.

## Capabilities
- Modified: `responses-api`.

## Impact
Covers issue https://github.com/epam/ai-dial-core/issues/2174 and the relevant incomplete behavior in PR #2064.
Does not copy that PR's request-body forwarding or support legacy IDs. No full project test run is in scope.
