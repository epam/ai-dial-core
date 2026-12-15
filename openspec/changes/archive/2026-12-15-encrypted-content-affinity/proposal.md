# Proposal

## Why

Core routes an echoed `reasoning` item back to the upstream that produced it, but other Responses items carry
`encrypted_content` too: the `encrypted_content` parts of a beta `agent_message` and the `compaction` item. Echoed on a
later turn, they go to any upstream, and an upstream other than the one that produced them rejects the request.

## What Changes

- For a model with `upstreams`, Core stamps every `encrypted_content` string of a Responses answer item, at any depth
  of the item, in JSON and streamed answers (`item`, `part` and `response.output` of the events); the `id` stamp stays
  on `reasoning` items only. A new item type that carries `encrypted_content` is covered without a code change.
- On a later request, Core restores every stamped value in `input`, routes to the upstream of the first stamped item,
  and removes any item, of any type, that this upstream cannot decrypt, as it does for `reasoning` items today.

Out of scope: the stamp format, stamping the `id` of items other than `reasoning`.

## Capabilities

Modified: `responses-api` (the three reasoning affinity requirements, renamed to cover every item).

## Impact

Issue https://github.com/epam/ai-dial-core/issues/2508, covered in full. Code: `EncryptedContentAffinityUtil`,
`EncryptedContentWrapFn`; tests in `ResponsesApiTest` and `EncryptedContentAffinityUtilTest`.
