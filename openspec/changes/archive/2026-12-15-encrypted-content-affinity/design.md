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
item types keep appearing. A walk over the item's objects and arrays covers both and the next ones.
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

Only for models with `upstreams`. Core walks the whole parsed tree of each `input` item and of each answer item instead
of reading their top-level fields; the body is still parsed once and no Redis or blob call is added. Streamed events
with a `part` get one more walk of that small object.

## Risks / Trade-offs

- A client field named `encrypted_content` inside an item that is not provider ciphertext gets stamped and restored on
  the way back; the round trip leaves it unchanged.

## Migration Plan

none: unstamped items pass through unchanged, so conversations started before the change keep working.

## Code map

- `EncryptedContentAffinityUtil.java:wrapOutputItem`, `wrapEncryptedContent` - the stamps on answer items and parts.
- `EncryptedContentAffinityUtil.java:resolveAndUnwrap`, `unwrapEncryptedContent` - restore, route, remove.
- `EncryptedContentWrapFn.java:apply` - streamed events, now also `part`.
- `ResponsesController.java`, `ResponseItemController.java:rewriteId` - JSON answers via `wrapOutputArray`, unchanged.
