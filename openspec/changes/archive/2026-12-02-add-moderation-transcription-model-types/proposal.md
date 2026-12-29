# Proposal

## Why

A model's `type` is `chat`, `completion` or `embedding`. Moderation models (such as `omni-moderation`) and
transcription models (such as Whisper) are configured as `chat`, because Core calls them through chat completions. A
client that lists models cannot tell them apart from other chat models, so a catalog such as Models Garden cannot offer
a Moderation or Transcription task filter.

## What Changes

- `type` accepts two more values: `moderation` and `transcription`.
- Core serves both as it serves `chat`: the chat completions interface, the chat completions request shape for limits
  and cost, the `chat` interface of the deployment listing, and the upstream cache.
- The model listing sets `capabilities.chat_completion` to `true` for both, as for `chat`, and adds
  `capabilities.moderation` or `capabilities.transcription`. Every listed model has both new flags, `false` unless its
  type is that one.
- `chat`, `completion` and `embedding` behave as today.

Out of scope:
- New routes or request shapes. There is no moderation or transcription endpoint; the models stay behind chat
  completions.
- Clients. Models Garden reads the new flags in its own change; DIAL Chat and the admin UI are unchanged.
- Deriving a type from a model's name, interfaces or attachment types.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-listing`: adds the requirements "Model capabilities follow the model type" and "Moderation and
  transcription models are served as chat models".

## Impact

- No issue. The Models Garden prototype has a Task filter with Generation, Moderation, Embedding and Transcription.
  This change covers the two types Core cannot report today; the filter itself is Models Garden's change.
- Code: `config` (`ModelType`) and `server` (the model listing, the deployment listing, cost and limits, the upstream
  cache, aliases).
- Config: two new values of an existing field. A pod of an older version cannot read a config that uses them, so the
  values can be used only after every pod runs this version.
- HTTP API: two new boolean fields in `capabilities` of the model listing and of a single model.
- Dependency: the Models Garden Task filter shows Moderation and Transcription only after this change is released.
