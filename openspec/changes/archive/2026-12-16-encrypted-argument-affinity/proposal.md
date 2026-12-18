# Proposal

## Why

Codex multi-agent tools mark a parameter `"encrypted": true` in the request's `tools`, and the model writes ciphertext
into that argument of its `function_call`. Codex copies it into a child agent's `agent_message` `encrypted_content`.
Core does not stamp values inside the `arguments` string, so the child's request goes to any upstream, and one that
did not issue the ciphertext rejects it.

## What Changes

- For a model with `upstreams`, Core stamps the string value of each top-level parameter marked `"encrypted": true`
  in the `arguments` of a `function_call` for that tool with the existing `dialenc:<payload>;` prefix. This covers JSON answers, streamed `output_item` events,
  `function_call_arguments.delta` and `.done` events and `response.*` events, and `GET /openai/v1/responses/{id}`.
  The response mapping keeps the request's encrypted parameters (`encryptedToolParameters`) so a stored response
  read back is stamped the same way.
- The argument deltas of such a call are held back, and one delta with the whole stamped arguments goes out just
  before its `done`, so the deltas still join to `done`. Stream functions can now hold back or add events.
- On a later request, Core restores stamped values in the `arguments` of echoed `function_call` items and routes by
  them like any stamp; a `function_call` removed for a foreign stamp takes its `function_call_output` with it.

Out of scope: encrypted parameters nested below the top level of `arguments`, tools Core learns only from
`tool_search_output` items, `custom_tool_call` inputs.

## Capabilities

Modified: `responses-api` (three added requirements).

## Impact

Issue https://github.com/epam/ai-dial-core/issues/2528, covered in full except the deployed Codex compatibility probe
(see review.md). Code: `EncryptedContentAffinityUtil`, `EncryptedContentWrapFn`, `ResponsesController`,
`ResponseItemController`, `ReplaceResponseIdFn`, `ResponseMapping`, `BaseResponseFunction`, `BufferingReadStream`;
new `EncryptedToolParameters`; the affinity classes move to package `encryption`.
