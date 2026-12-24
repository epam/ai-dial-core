## RENAMED Requirements

- FROM: `### Requirement: Reasoning item affinity`
- TO: `### Requirement: Encrypted content affinity`

- FROM: `### Requirement: Reasoning from an unavailable or another upstream dropped`
- TO: `### Requirement: Encrypted items from an unavailable or another upstream dropped`

- FROM: `### Requirement: Reasoning items that cannot be decrypted`
- TO: `### Requirement: Encrypted items that cannot be decrypted`

## MODIFIED Requirements

### Requirement: Encrypted content affinity
For a model with at least one entry in `upstreams`, Core SHALL stamp every `encrypted_content` string at any depth of
each Responses answer item, and the `id` of each `reasoning` item, with the `id` of the upstream that produced it, in
JSON and streamed answers. When a later `POST /openai/v1/responses` to such a model has stamped items in `input`, Core
SHALL restore them and send the request to the stamped upstream.

#### Scenario: Echoed reasoning goes back to its upstream
- **WHEN** model `m` has upstreams `up-a` and `up-b`, a first request gets a `reasoning` item with `id` `rs_1` and
  `encrypted_content` `cipher-xyz`, and the client sends that item back in the `input` of a second request
- **THEN** the second request reaches the same upstream as the first, and its origin body carries the item with `id`
  `rs_1` and `encrypted_content` `cipher-xyz`

#### Scenario: Echoed agent message and compaction go back to their upstream
- **WHEN** model `m` has upstreams `up-a` and `up-b`, a first request gets a `compaction` item with `id` `cmp_1` and
  `encrypted_content` `cipher-cmp` and an `agent_message` item whose `content` holds an `output_text` part and an
  `encrypted_content` part with `encrypted_content` `cipher-am`, and the client sends both items back in the `input`
  of a second request
- **THEN** the first answer carries `id` `cmp_1`, the `agent_message` `id` and its `output_text` part unchanged and
  both `encrypted_content` values stamped; the second request reaches the same upstream as the first, and its origin
  body carries `cipher-cmp` and `cipher-am`

#### Scenario: Streamed encrypted content is stamped
- **WHEN** a streamed answer of model `m` has a `response.output_item.done` event whose `compaction` item has
  `encrypted_content`, a `response.content_part.done` event whose `part` has `encrypted_content`, an event of a type
  Core does not know with `encrypted_content` at its top level, and a `response.completed` event whose
  `response.output` holds the `compaction` item
- **THEN** the client receives every one of these `encrypted_content` values stamped, and the `id` and `item_id`
  values unchanged

### Requirement: Encrypted items from an unavailable or another upstream dropped
When the `input` of `POST /openai/v1/responses` to a model with `upstreams` holds stamped items, Core SHALL send the
request to the upstream of the first item stamped by an upstream that is in the model's `upstreams`, and SHALL remove
from `input` every item, of any type, that this upstream could not decrypt. Other items keep their order.

#### Scenario: Reasoning from two upstreams
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `reasoning` item stamped by `up-a`, a
  `reasoning` item stamped by `up-b`, and a user message
- **THEN** Core answers with the origin's `200`, the request reaches `up-a`, and the origin `input` is the `up-a` item,
  restored, followed by the user message

#### Scenario: Stamped upstream no longer configured
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `reasoning` item stamped by `up-old`, a
  `reasoning` item stamped by `up-a`, and a user message
- **THEN** Core answers with the origin's `200`, the request reaches `up-a`, and the origin `input` is the `up-a` item,
  restored, followed by the user message

#### Scenario: Only a removed upstream is stamped
- **WHEN** the `input` holds a `reasoning` item stamped by `up-old`, which `m` does not have, and a user message
- **THEN** Core answers with the origin's `200` without pinning an upstream, and the origin `input` is the user message

#### Scenario: Items of other types from two upstreams
- **WHEN** model `m` has upstreams `up-a` and `up-b`, and `input` is a `compaction` item stamped by `up-b`, an
  `agent_message` item whose `encrypted_content` part is stamped by `up-a`, a `reasoning` item stamped by `up-b`, and a
  user message
- **THEN** the request reaches `up-b`, and the origin `input` is the `compaction` item and the `reasoning` item,
  restored, followed by the user message

### Requirement: Encrypted items that cannot be decrypted
Core SHALL treat an item as one the chosen upstream cannot decrypt when it is stamped by an upstream that is not in the
model's `upstreams`, by another upstream than the chosen one, or by two different upstreams in its stamps (the `id` of
a `reasoning` item and any of its `encrypted_content` values). Core SHALL log one warning per request that removed
items, with their count. The removed items are not sent again on later turns.

#### Scenario: Reasoning with inconsistent stamps
- **WHEN** `input` holds a `reasoning` item whose `id` is stamped by `up-a` and whose `encrypted_content` is stamped by
  `up-b`, followed by a `reasoning` item stamped by `up-b`
- **THEN** the first item is removed, the request reaches `up-b`, and the origin `input` holds the second item

#### Scenario: Agent message with parts from two upstreams
- **WHEN** `input` holds an `agent_message` item with one `encrypted_content` part stamped by `up-a` and one stamped by
  `up-b`, followed by a `reasoning` item stamped by `up-b`
- **THEN** the first item is removed, the request reaches `up-b`, and the origin `input` holds the second item
