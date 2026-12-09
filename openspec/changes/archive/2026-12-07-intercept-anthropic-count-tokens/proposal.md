# Proposal

## Why

`POST /anthropic/v1/messages/count_tokens` sends the whole prompt to the deployment's origin, yet runs no
interceptors. A guard that must stop or scrub content before it reaches the provider is bypassed on every token count,
and Claude Code counts often. A guard that rewrites the request also leaves the count out of step with what
`/anthropic/v1/messages` sends.

## What Changes

- `POST /anthropic/v1/messages/count_tokens` runs the same interceptors as `POST /anthropic/v1/messages`: the called
  deployment's global, application-type and own interceptors that serve `anthropicMessages`, in chain order, and a
  router's chosen deployment's.
- Core sends the count body to the interceptor's Anthropic URL plus `/anthropic/v1/messages/count_tokens`, or to its
  `overridePaths.postAnthropicMessagesCountTokens`, with a per-request key holding the chain, the same way as on
  `/anthropic/v1/messages`. Plugin interceptors receive it too.
- The interceptor calls Core back on `POST /anthropic/v1/messages/count_tokens` with that key. Core goes on along the
  chain by the body's `model`, as on `/anthropic/v1/messages`, and after the last interceptor to the deployment.
- On a count, Core leaves out of `anthropicMessages.defaults`, the interceptor's and the deployment's, the message
  fields Anthropic's token count does not take, such as `max_tokens` and `temperature`. Every other default is added
  as before.
- **BREAKING** for an interceptor that serves `anthropicMessages` but answers only `/anthropic/v1/messages`: it now
  gets count requests too, and the client gets whatever it answers to them.
- What stays the same: `count_tokens` charges no limits and writes one analytics row, for the deployment. That row's
  `execution_path` now lists the interceptors. Interceptor passes write no row.

Out of scope:
- `GET /anthropic/v1/models`, `GET /anthropic/v1/models/{id}` and `GET /anthropic/api/oauth/usage`: Core answers them
  itself and calls no origin.
- A setting to keep one interceptor off `count_tokens`.
- Tokenize and truncate on chat completions, which bypass interceptors the same way.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

OpenSpec cannot drop a scenario from a modified requirement. So the two requirements that held a "not intercepted"
scenario are removed and added back under new names:
- `deployment-interfaces-config`: "Interceptors on the Anthropic Messages route" becomes "Interceptors on Anthropic
  messages and token counting". Modified: "Route rules for a plugin interceptor", which names it.
- `app-to-model-accounting`: modified "Interceptor call back on the Anthropic Messages route", "Key of another
  chain on the Anthropic Messages route" and "Deployment closed to per-request keys", which now cover `count_tokens`.
- `deployment-origin`: "Interceptor plugin on every intercepted route" becomes "Interceptor plugin on every route that
  runs interceptors". Modified: "Chain continued from an interceptor plugin".

## Impact

- No issue. This came out of a review of the Anthropic Messages interceptors (#2431). It closes the two gaps on
  `count_tokens`: content reaching the provider without the guard, and counts that drift from the real request. It
  leaves out the routes Core answers itself.
- Supersedes: 2026-12-02-anthropic-messages-interceptors D5.
- Release: #2431 is in no release yet, so the break reaches no released config.
- Code: `server` module only, the Anthropic Messages controllers.
- Config: no new field. `overridePaths.postAnthropicMessagesCountTokens` under an interceptor's `anthropicMessages`
  entry is accepted today but never used. It now sets the path of the interceptor's count request.
- Records: no new kind. A count request through `n` interceptors writes `n` more per-request keys.
- Docs: `docs/dynamic-settings/interceptors.md` and `models.md`; the count_tokens entry of `docs/open_api_core.yaml`.
- Code PR: #2458, reviewed once this change is approved.
