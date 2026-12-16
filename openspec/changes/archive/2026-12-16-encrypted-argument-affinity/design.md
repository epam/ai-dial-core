# Design

## Context

For a model with `upstreams`, Core stamps each `encrypted_content` string of an answer item with the serving upstream
by prefixing `dialenc:<payload>;`, and on later requests restores the stamps and routes to their upstream. A
`function_call` keeps its arguments as one JSON string, so ciphertext inside it is not stamped. Codex marks such
parameters in its tool schemas (`"encrypted": true`) and copies the value into a child agent's `agent_message`.
Streamed answers pass through `EncryptedContentWrapFn` one event at a time; a function that returns `null` lets the
original event through, and no event can wait for a later one.

## Decisions

### D1. Parameters are found by the tool schema mark, not by name or by the look of the value
The request's `tools` say which parameters hold ciphertext. A name such as `message` or a value that looks random
would stamp text the model wrote in the clear.
**Rejected: stamping every string argument named `message`** - wrong for any other tool with that parameter.

### D2. The stamp is inserted into the arguments text, not written by parsing and serializing the arguments
Insertion keeps every other byte, so a stamped full text equals the stamped deltas joined, and the client's own copy
of the arguments differs from the origin's only by the prefix.
**Rejected: parse, stamp the value, serialize** - key order, spacing and escapes may change, and deltas could not
match.

### D3. Deltas are stamped as they pass by a small scanner per call
`JsonTopLevelStringScanner` tracks depth, string and escape state and the current top-level key between chunks; when
the opening quote of an encrypted parameter's value passes, the prefix goes right after it, in that delta. No event
is held back, so the serial event chain cannot stall, and the state per call is a few fields and a key of at most 256
characters, kept from `output_item.added` to `output_item.done`.
**Rejected: buffering the deltas until `function_call_arguments.done`** - needs suppressing and re-emitting events,
which `BufferingReadStream` does not support, and delays the stream.

### D4. Restoring does not need the tools
On a request, any top-level string value of a `function_call`'s arguments that starts with a valid stamp is restored:
the stamp identifies itself, and a client may change its tools between turns.
**Rejected: restoring only marked parameters** - a renamed or dropped tool would leave the stamp in the origin body.

### D5. A removed `function_call` takes its `function_call_output` with it
The origin rejects an output whose call is missing.
**Rejected: removing the call alone** - the request would fail anyway.

### D6. The response mapping keeps the request's encrypted parameters
`GET /openai/v1/responses/{id}` has no request body, so the mapping written at creation holds
`encryptedToolParameters` (tool namespace, name, parameter names; absent when none). The answer's own `tools` are read
too, for mappings written before this field existed.
**Rejected: only the `tools` the stored response echoes** - whether the origin echoes the `encrypted` mark is not
documented, and an origin that drops it would leave stored responses unstamped.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Encrypted arguments of a `function_call` in answers and deltas | passed as is | stamped | Encrypted function call arguments stamped |
| Stamped arguments of an echoed `function_call` | forwarded as is | restored, routed by | Echoed encrypted function call arguments restored |
| Removed foreign `function_call` | its output stayed | its output removed too | Echoed encrypted function call arguments restored |
| Response mapping record | four fields and `router` | also `encryptedToolParameters` when the tools mark any | Encrypted tool parameters in the response mapping |

## Effect per request

Only for models with `upstreams`. Requests: one read of `tools`; for each `function_call` in `input` whose arguments
contain `dialenc:`, one scan of the arguments text. Answers: one scan of the arguments of each call to a marked tool,
and of each of its deltas. No extra Redis or blob call and no extra parse; the mapping blob grows by the marked
parameter names. Not measured.

## Risks / Trade-offs

- The stamp reaches the client inside the arguments. That Codex copies it unchanged into the child's
  `encrypted_content` is read from Codex's source (`agent_message_from_tool`), not yet tried against two upstreams
  that do not share an encryption context.

## Migration Plan

none: unstamped arguments pass through unchanged, and a mapping without `encryptedToolParameters` reads as none.

## Code map

- `EncryptedToolParameters.java:from`, `resolveFor`, `merge` - the marked parameters per tool.
- `JsonTopLevelStringScanner.java:feed` - where a top-level string value starts, across chunks.
- `EncryptedArgumentsStamper.java:stamp`, `restart` - inserts the stamp.
- `EncryptedContentAffinityUtil.java:wrapArguments`, `wrapOutputItem`, `wrapOutputArray`, `buildContentStamp` - answers.
- `EncryptedContentAffinityUtil.java:resolveAndUnwrap`, `unwrapArguments`, `parseContentStamp` - requests.
- `EncryptedContentWrapFn.java:apply` - streamed events and the stamper per call.
- `ResponsesController.java:handleRequestBody`, `rewriteResponseId`, `ReplaceResponseIdFn.java:saveIdMapping` - the
  request's tools, into the answer and the mapping.
- `ResponseMapping.java` - `encryptedToolParameters`, JSON through `EncryptedToolParameters.java:toTools`, `fromTools`.
- `ResponseItemController.java:rewriteId`, `collectAndForwardStreaming` - the mapping's and the answer's tools.
