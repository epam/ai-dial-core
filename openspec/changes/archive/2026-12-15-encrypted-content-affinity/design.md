# Design

## Context

For a model with `upstreams`, Core stamps the `id` and `encrypted_content` of each Responses `reasoning` output item
with the id of the upstream that produced it, in JSON answers, streamed `item` and `response.output` events, and the
answer of `GET /openai/v1/responses/{id}`. On a later request it reads the stamps in `input`, restores the items, sends
the request to the first configured stamped upstream and removes the `reasoning` items that upstream cannot decrypt.
Items of other types are not looked at, so the `encrypted_content` of a `compaction` item or of an `agent_message`
part goes back unstamped and the request goes to any upstream.

## Decisions

### D1. Every `encrypted_content` string at any depth of an item is stamped, not a list of item types
The beta API already has two shapes (top level of `compaction`, inside `content` parts of `agent_message`) and new
item types keep appearing. A walk over the item's objects and arrays covers both and the next ones. A streamed event is walked whole, so an
event type that carries `encrypted_content` outside `item` or `part` is covered too; a `response.*` event is walked
only in `response.output`, not in the request fields it echoes. `logprobs` subtrees are skipped: they can hold
thousands of entries and never carry encrypted content.
**Rejected: a list of item types and paths** - every new type would need a code change before its affinity works.

### D2. The `id` stamp stays on `reasoning` items
Streamed events refer to an item by `item_id`; stamping the `id` of an `agent_message` would break that link for its
delta events unless every event type were stamped too. The `encrypted_content` stamp is enough to route the item.
**Rejected: stamping the `id` of every item with encrypted content** - wider change to streamed events for no routing gain.

### D3. An item of any type the chosen upstream cannot decrypt is removed whole
This is the rule `reasoning` items follow today; the origin would reject the request otherwise.
**Rejected: removing only the foreign `encrypted_content` parts** - an `agent_message` could be left with empty or
partial content, and a `compaction` item has nothing left without its content.

## Differences from today

| What | Today | After | Requirement |
|---|---|---|---|
| `encrypted_content` of non-`reasoning` items in answers | returned as is | stamped | Encrypted content affinity |
| Stamped non-`reasoning` items in `input` | forwarded as is, not routed | restored, routed, removed when foreign | Encrypted items from an unavailable or another upstream dropped |
| Streamed `part` with `encrypted_content` | returned as is | stamped | Encrypted content affinity |

## Effect per request

Only for models with `upstreams`; no Redis or blob call is added and nothing is parsed again.

| Pass | Today | After |
|---|---|---|
| `input` items | top-level fields of `reasoning` items | every node of every item, except `logprobs` |
| JSON answer, `response.*` events | top-level fields of each `output` item | every node of each `output` item, except `logprobs` |
| Other streamed events | top-level fields of `item` | every node of the event (a few fields for a delta) |

The walk visits nodes already in memory, so its cost grows with the answer like the parse before it, at a fraction of
the parse's cost; `response.completed` repeats it once over the whole output, as it repeated the top-level read
before. Not measured.

## Risks / Trade-offs

- A client field named `encrypted_content` inside an item that is not provider ciphertext gets stamped and restored on
  the way back; the round trip leaves it unchanged.

## Migration Plan

none: unstamped items pass through unchanged, so conversations started before the change keep working.

## Code map

- `EncryptedContentAffinityUtil.java:wrapOutputItem`, `wrapEncryptedContent` - the stamps on answer items and parts.
- `EncryptedContentAffinityUtil.java:resolveAndUnwrap`, `unwrapEncryptedContent` - restore, route, remove.
- `EncryptedContentWrapFn.java:apply` - streamed events: `response.output` of `response.*` events, the whole event
  otherwise; `EncryptedContentAffinityUtil.java:wrapReasoningId` for the reasoning `id` of an `item`.
- `ResponsesController.java`, `ResponseItemController.java:rewriteId` - JSON answers via `wrapOutputArray`, unchanged.
