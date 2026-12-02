# Design

## Context

`ModelType` has `CHAT`, `COMPLETION` and `EMBEDDING`, read case-insensitively from a model's `type`. The model listing
sets exactly one of `capabilities.chat_completion`, `completion` and `embeddings` from it. Several places check
`type == CHAT` directly: the `chat` interface filter and the interface names of the deployment listing (any other type
is named `embedding` there), the request and response lengths for per-character pricing, and a warning of the upstream
cache. Aliases copy the target model's type. Moderation and transcription models are called through chat completions
today, so they are configured as `chat`.

## Decisions

### D1. Two new `ModelType` values that Core serves as chat
`MODERATION` and `TRANSCRIPTION` join the enum. One method, `ModelType.isChatCompletions()`, is `true` for `CHAT` and
the two new values, and every `== ModelType.CHAT` check uses it. A moderation or transcription model therefore routes,
counts and lists exactly as a `chat` model does; only the listing's new flags tell them apart.

**Rejected: a separate `task` field** - the type already says what a model is for, and a second field could disagree
with it.
**Rejected: `catalog_properties.task`** - free-form catalog data that each client would have to agree on; Core would
not validate it.

### D2. The listing keeps `chat_completion` and adds one flag per new type
Clients that read `capabilities.chat_completion`, such as DIAL Chat, keep treating these models as chat models. A
client that wants the purpose reads `capabilities.moderation` or `capabilities.transcription`.

**Rejected: list the new types with `chat_completion` `false`** - DIAL Chat would stop offering them.
**Rejected: add `type` to the listing** - the listing describes models through `capabilities`, and clients already
read it.

## Differences from today

- `type` accepts `moderation` and `transcription`.
- `capabilities` has `moderation` and `transcription`, `false` for every existing model.
- The deployment listing names a moderation or transcription model `chat`, where any non-`chat` type is named
  `embedding` today.

## Effect per request

None: the checks that used `== CHAT` call one enum method instead, with no extra lookup.

## Risks / Trade-offs

- A pod of an older version fails to read a config that uses a new value (an unknown enum constant). During a rolling
  upgrade the new values must wait until every pod runs this version. The release note says so.
- A `completion` model is still named `embedding` in the deployment listing, as today. Fixing that is out of scope.

## Migration Plan

Deploy, then change the `type` of the moderation and transcription models. Rolling back means changing them back to
`chat` first.

## Code map

- `config/.../ModelType.java`: the two values and `isChatCompletions()`.
- `server/.../controller/ModelController.java`: the listing flags.
- `server/.../data/CapabilitiesData.java`: `moderation` and `transcription`.
- `server/.../controller/DeploymentController.java`: the `chat` interface filter and the interface names.
- `server/.../util/ModelCostCalculator.java`, `server/.../upstream/UpstreamRoute.java`: the `== CHAT` checks.
- `docs/dynamic-settings/models.md`, `docs/open_api_core.yaml`: the new values and flags.
