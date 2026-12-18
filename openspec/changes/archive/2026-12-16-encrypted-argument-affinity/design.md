# Design

## Context

For a model with `upstreams`, Core stamps each `encrypted_content` string of an answer item with the serving upstream
by prefixing `dialenc:<payload>;`, and on later requests restores the stamps and routes to their upstream. A
`function_call` keeps its arguments as one JSON string, so ciphertext inside it is not stamped. Codex marks such
parameters in its tool schemas (`"encrypted": true`) and copies the value into a child agent's `agent_message`.
Streamed answers pass through a chain of functions in `BufferingReadStream`, one event at a time, and each function
turned one event into exactly one.

## Decisions

### D1. Parameters are found by the tool schema mark, not by name or by the look of the value
The request's `tools` say which parameters hold ciphertext. A name such as `message` or a value that looks random
would stamp text the model wrote in the clear.
**Rejected: stamping every string argument named `message`** - wrong for any other tool with that parameter.

### D2. The deltas of a call to a marked tool are held back and sent as one
`EncryptedContentWrapFn` keeps each such call's last delta from `output_item.added` on and sends nothing for them;
just before `function_call_arguments.done` (or `output_item.done` when the origin sends no arguments `done`) it sends
one delta, a copy of the last one, with the whole stamped arguments. The stamp then comes from the full arguments, so
the deltas join to `done` by construction. A call is known by its `output_index`, so an origin without item ids is
covered. The client sees the arguments of these calls at once instead of progressively, which loses little: the
marked value is ciphertext, and Codex does not render it. `sequence_number` skips the numbers of the held deltas.
**Rejected: stamping each delta as it passes, with a scanner of the JSON text** - our own tokenizer, which has to
decode key escapes and keep state across chunks; Jackson's non-blocking parser reports a string only at its closing
quote, after the delta with the opening quote has gone out.

### D3. The arguments are parsed and written again
The marked values are found by a Jackson parse of the arguments, which decodes escaped keys, and the arguments are
written again only when a value was stamped or restored. Spacing and escapes of those arguments may change; the
values do not. Arguments that are not a JSON object, as in a call cut short, are left as they are.
**Rejected: inserting the stamp into the text at the value's offset** - needs exact offsets, which Jackson 2.18 reports
one character off.

### D4. A stream function can hold back an event or add events
`BaseResponseFunction.expand` returns the events to send in place of the one `apply` returned: by default that one,
none to hold it back, or more to add events; the functions after it get each of them. An added event takes its SSE
event name from its `type`.
**Rejected: a separate buffering stage for Responses streams** - a second place that orders events, for one function.

### D5. Restoring does not need the tools
On a request, any top-level string value of a `function_call`'s arguments that starts with a valid stamp is restored:
the stamp identifies itself, and a client may change its tools between turns.
**Rejected: restoring only marked parameters** - a renamed or dropped tool would leave the stamp in the origin body.

### D6. A removed `function_call` takes its `function_call_output` with it
The origin rejects an output whose call is missing.
**Rejected: removing the call alone** - the request would fail anyway.

### D7. The response mapping keeps the request's encrypted parameters
`GET /openai/v1/responses/{id}` has no request body, so the mapping written at creation holds
`encryptedToolParameters` (tool namespace, name, parameter names; absent when none). The answer's own `tools` are read
too, for mappings written before this field existed.
**Rejected: only the `tools` the stored response echoes** - whether the origin echoes the `encrypted` mark is not
documented, and an origin that drops it would leave stored responses unstamped.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| Encrypted arguments of a `function_call` in answers | passed as is | stamped | Encrypted function call arguments stamped |
| Argument deltas of a call to a marked tool | streamed as they come | one delta just before `done` | Encrypted function call arguments stamped |
| Stamped arguments of an echoed `function_call` | forwarded as is | restored, routed by | Echoed encrypted function call arguments restored |
| Removed foreign `function_call` | its output stayed | its output removed too | Echoed encrypted function call arguments restored |
| Response mapping record | four fields and `router` | also `encryptedToolParameters` when the tools mark any | Encrypted tool parameters in the response mapping |

## Effect per request

Only for models with `upstreams`. Requests: one read of `tools`; for each `function_call` in `input` whose arguments
contain `dialenc:`, one parse and one write of its arguments. Answers: one parse of the arguments of each call to a
marked tool, at each of `function_call_arguments.done`, `output_item.done` and `response.completed`, and one write
when a value is stamped; the answer's own `tools` are read once per stream, and `EncryptedToolParameters.from`
allocates a set only for a tool that marks a parameter. Every streamed event of every stream (not only Responses)
gets one more small list from `expand`. No extra Redis or blob call; the mapping blob grows by the marked parameter
names. Not measured.

## Risks / Trade-offs

- The stamp reaches the client inside the arguments. That Codex copies it unchanged into the child's
  `encrypted_content` is read from Codex's source (`agent_message_from_tool`), not yet tried against two upstreams
  that do not share an encryption context.

## Migration Plan

Unstamped arguments pass through unchanged, and a mapping without `encryptedToolParameters` reads as none.
`ResponseMapping` now ignores unknown fields, so later fields do not break older nodes. A node without this change
fails to read a mapping that has `encryptedToolParameters` (written only for tools that mark parameters), so
`GET /openai/v1/responses/{id}` of such a response fails on that node during a rolling deploy or after a rollback.

## Code map

- `encryption/` - the classes below, in their own package.
- `EncryptedToolParameters.java:from`, `resolveFor`, `merge` (per-tool union), `toTools`, `fromTools`.
- `EncryptedContentAffinityUtil.java:wrapArguments`, `wrapOutputItem`, `wrapOutputArray` - answers.
- `EncryptedContentAffinityUtil.java:resolveAndUnwrap`, `unwrapArguments` - requests; the warning counts removed outputs.
- `EncryptedContentWrapFn.java:apply`, `expand` - streamed events, the held calls.
- `BaseResponseFunction.java:expand`, `BufferingReadStream.java:handle` - holding back and adding events.
- `ResponsesController.java:handleRequestBody`, `rewriteResponseId`, `ReplaceResponseIdFn.java:saveIdMapping` - the
  request's tools, into the answer and the mapping.
- `ResponseMapping.java` - `encryptedToolParameters`, unknown fields ignored.
- `ResponseItemController.java:rewriteId`, `collectAndForwardStreaming` - the mapping's and the answer's tools.
