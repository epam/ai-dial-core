# Proposal

## Why

The Anthropic Messages route skips an interceptor that has no URL for it. Chat completions, embeddings and the Responses
API keep such an interceptor, and the request then fails with `500`, unless the interceptor also declares
`anthropicMessages`, in which case they skip it too. The same missing URL gives two outcomes, depending on an entry for
another API.

## What Changes

- On every route, Core skips an interceptor that does not declare the interface Core calls it on: `endpoint` or
  `interfaces.openaiChatCompletions` for chat completions and embeddings, `responsesEndpoint` or
  `interfaces.openaiResponses` for the Responses API, pass-through `interfaces.anthropicMessages` for Anthropic
  Messages. An interceptor whose translator is not registered still declares its interface, and its pass answers `503`.
- Core logs each skipped interceptor at INFO, with the deployment and the interface, on every route.
- Update `deployment-interfaces-config` and `docs/dynamic-settings/interceptors.md`.
- Out of scope: translator-mode entries, which the Anthropic route skips and chat completions sends to their translator,
  as today; a configuration check for skipped interceptors.

## Impact

- Follow-up to the [PR #2431](https://github.com/epam/ai-dial-core/pull/2431) discussion of interceptors the Anthropic
  route skips. It makes the skip rule the same on every route; it does not make Core fail requests instead.
- Existing configurations: an interceptor with `endpoint` and no Responses entry no longer fails the Responses
  requests of the deployments it is attached to; they reach the deployment without it. The release note says so.
- Supersedes: 2026-12-02-anthropic-messages-interceptors D4
- Supersedes: 2026-12-02-fix-anthropic-interceptor-routing D4
