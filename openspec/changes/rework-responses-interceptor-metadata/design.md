## Context
Interceptors call back into Core with scoped keys before the serving deployment calls its origin. The returned ID
must identify that origin without making each hop persist metadata. Background registration is asynchronous, and
stream failure can occur before its result is known.

```mermaid
sequenceDiagram
    participant Caller
    participant Core
    participant Interceptor
    participant Origin
    Caller->>Core: Create stored response
    Core->>Interceptor: Invoke after capturing caller metadata
    Interceptor->>Core: Reenter with scoped key
    Core->>Origin: Call serving deployment
    Origin-->>Core: Original response ID
    Core->>Core: Encode ID and save caller metadata once
    Core-->>Interceptor: Encoded response ID
    Interceptor-->>Caller: Encoded response ID
```

## Decisions
### D1. Keep origin routing in the encoded ID
The ID contains serving deployment, original ID and optional configured upstream. Metadata contains the entry
deployment, initiator bucket and optional router; entry and serving deployments can differ.
**Rejected: Keep origin IDs in metadata** - stateless IDs would still require a mapping to route to the origin.

### D2. Represent background handoff with its asynchronous result
Publish a registration future before saving a job. Buffered completion uses its result; broken-stream error-row
handling awaits it. `isBackgroundJobRecorded` is a derived query, not an independently mutable boolean.
**Rejected: Set a boolean before saving and reset it on failure** - pending and successful handoff are different states.

## Differences from today
| What | Previous behavior | After | Requirement |
| --- | --- | --- | --- |
| IDs | Deployment plus UUID, origin mapping | Encoded deployment and origin IDs | Response id format |
| Metadata | Mapping written by serving pass | Caller metadata captured before interceptors, saved once | Response metadata record |
| Item authorization | Coupled to serving mapping | Metadata checked before interceptors | Only the initiator reads a response |
| Background handoff | Mutable recorded flag | Awaitable registration result | Background completion ownership |

## Effect per request
No extra Core passes. Metadata is written once per stored response, not once per interceptor hop. Registration uses
the existing job save; the future adds no Redis or blob call. Tests verify one metadata record and delayed completion.

## Risks / Trade-offs
IDs reveal deployment and origin identifiers; encoding is not encryption. Metadata remains necessary for authorization.
Background error handling waits for registration, so it must settle on both save success and failure.

## Migration Plan
No backward compatibility. Legacy IDs are not accepted; existing mapping records are not migrated.

## Code map
- ResponsesController:onDialResponseIdAvailable, registerBackgroundJob, handleNonStreamingResponse
- EncryptedContentWrapFn:wrapResponseId; SaveResponseMetadataFn:save
- ResponseItemController:loadMetadata, dispatch; ResponseIdUtil:createResponseId, decodeResponseId
- BackgroundJobService:saveJob, deleteJob; BaseDeploymentPostController:saveBrokenStreamRow
