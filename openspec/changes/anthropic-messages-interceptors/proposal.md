# Proposal

## Why

Interceptors run on chat completions, embeddings and the Responses API, but not on `POST /anthropic/v1/messages`.
Anthropic Messages traffic (Claude Code, for example) to a deployment served pass-through passes every guardrail by.
To a translated deployment it meets the chat interceptors only on the translator's call back to chat completions,
in chat completions shape. Some checks need the Anthropic request and answer themselves: Claude Code's server-side
safety review reads its verdicts from `safeguard_results` in the Anthropic Messages answer, and a deployment served
through a translator has nothing that writes them.

## What Changes

- `POST /anthropic/v1/messages` runs the called deployment's interceptors, global, application-type and its own, in
  the order they run on chat completions, but only those that declare an `interfaces.anthropicMessages` entry. The
  rest are skipped on this route, as all of them are today.
- Core sends the client's Anthropic body to the interceptor's `anthropicMessages` URL plus the ingress path, with a
  per-request key carrying the chain, as it does on the other routes.
- The interceptor calls Core back on `POST /anthropic/v1/messages` with that key. Core goes on to the next interceptor
  of the chain, and after the last one to the deployment the client called, whatever `model` the body names.
- A router's chosen deployment hands its Anthropic interceptors the request, as on chat completions.
- Chat completions, embeddings and the Responses API skip an interceptor that declares `interfaces.anthropicMessages`
  but has no URL for their interface, so attaching an Anthropic-only interceptor does not break them. Every other
  interceptor runs on them as today.

Out of scope:
- `POST /anthropic/v1/messages/count_tokens`: it generates nothing, and is not intercepted.
- Converting between APIs for an interceptor: one that declares no `anthropicMessages` entry is never sent an
  Anthropic request, translated or not.
- Interceptors served by a plugin: they are rejected for every interface today.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deployment-interfaces-config`: adds the requirements "Interceptors on the Anthropic Messages route" and
  "Anthropic interceptors on the other routes".
- `app-to-model-accounting`: modifies the requirement "Interceptor state in the key" for the callback on
  `POST /anthropic/v1/messages`.

## Impact

- No issue. A safety check for Claude Code on deployments behind the Anthropic-to-chat-completions translator
  motivated it: the check has to write `safeguard_results` into the Anthropic answer. This change covers the hook; the
  check itself is a separate service.
- Code: `server` module only: the Anthropic Messages controller, a new interceptor controller for the route, and the
  interceptor chain every route reads (`DeploymentService`).
- Config: no new field. `interfaces.anthropicMessages` on an interceptor already parses; it now routes requests.
- Records: none new. The interceptor pass writes no analytics row, as on the other routes.
- Docs: `docs/dynamic-settings/interceptors.md`.
