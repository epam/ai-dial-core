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

### D2. Keep buffered completion local and reserve streamed terminal rows
Buffered processing returns the rewritten body and registration outcome together. It never consults the context flag.
One registration helper reserves the streamed job's terminal row with `isBackgroundJobRecorded`, clearing it on failure.
If the stream already broke, the helper writes the error row that was suppressed during registration.
**Rejected: Store a registration future in the context** - buffered completion needs only a local result, not shared asynchronous state.

## Differences from today
| What | Previous behavior | After | Requirement |
| --- | --- | --- | --- |
| IDs | Deployment plus UUID, origin mapping | Encoded deployment and origin IDs | Response id format |
| Metadata | Mapping written by serving pass | Caller metadata captured before interceptors, saved once | Response metadata record |
| Item authorization | Coupled to serving mapping | Metadata checked before interceptors | Only the initiator reads a response |
| Background handoff | Buffered completion consults shared flag | Local buffered outcome, streamed reservation in one helper | Background completion ownership |

## Effect per request
No extra Core passes. Metadata is written once per stored response, not once per interceptor hop. Registration uses
the existing job save and adds no Redis or blob call. Tests verify one metadata record and delayed completion.

## Risks / Trade-offs
IDs reveal deployment and origin identifiers; encoding is not encryption. Metadata remains necessary for authorization.
The streamed reservation must be cleared on any registration failure, including a synchronous exception. A failure
after the stream broke must write the suppressed error row; a successful job keeps ownership of its terminal row.

## Migration Plan
No backward compatibility. Legacy IDs are not accepted; existing mapping records are not migrated.

## Code map
- ResponsesController:onDialResponseIdAvailable, registerBackgroundJob, handleNonStreamingResponse
- EncryptedContentWrapFn:wrapResponseId; SaveResponseMetadataFn:save
- ResponseItemController:loadMetadata, dispatch; ResponseIdUtil:createResponseId, decodeResponseId
- BackgroundJobService:saveJob, deleteJob; BaseDeploymentPostController:saveBrokenStreamRow
