# Proposal

## Why

PR #2431's review found that cross-API keys can resume the wrong interceptor chain, escaped application names
can restart it, and a translator declaration can send an interceptor hop to a translator instead of its service.
It also found that the Anthropic interceptor hop forwards the client's `Authorization` header, where Claude Code can
send its DIAL API key, although the interceptor needs only the per-request key.

## What Changes

- Resume an Anthropic chain only when the target and ordered interceptor list match this route's chain.
- Store decoded Anthropic chain targets and select only pass-through Anthropic interceptor entries with a URL.
- Forward the client's `Authorization` to an Anthropic interceptor only when it sets `forwardAuthToken`.
- State in the spec that the other routes also skip an interceptor serving chat completions and Anthropic Messages on
  a route it has no URL for, such as the Responses API.
- Docs: the double run on translated deployments, how an Anthropic interceptor calls a chat model, interceptors on an
  interceptor's own calls, and `overrideName`/`defaults` on the Anthropic route. The OpenAPI 402 text of Messages names
  the interceptor case.
- Update `app-to-model-accounting`, `deployment-interfaces-config`, tests and interceptor documentation.
- Out of scope: chat callback changes, configuration rejection, a new stored-key field, and `Authorization` on the chat
  completions and Responses interceptor hops, which forward it today (a separate change).

## Impact

- Follow-up to [PR #2431](https://github.com/epam/ai-dial-core/pull/2431), covering findings #2/#4/#5/#8/#9, #6 on the
  Anthropic route, and docs for #3/#7. Finding #1 is kept as the behaviour (D4).
- Supersedes: 2026-12-02-anthropic-messages-interceptors D1
- Supersedes: 2026-12-02-anthropic-messages-interceptors D3
- The key schema stays unchanged; no migration is needed.
