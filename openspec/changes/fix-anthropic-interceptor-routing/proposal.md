# Proposal

## Why

PR #2431's review found that cross-API keys can resume the wrong interceptor chain, escaped application names
can restart it, and a translator declaration can send an interceptor hop to a translator instead of its service.

## What Changes

- Resume an Anthropic chain only when the target and ordered interceptor list match this route's chain.
- Store decoded Anthropic chain targets and select only pass-through Anthropic interceptor entries with a URL.
- Update `app-to-model-accounting`, `deployment-interfaces-config`, tests and interceptor documentation.
- Out of scope: review findings #1/#3, chat callback changes, configuration rejection, and a new stored-key field.

## Impact

- Follow-up to [PR #2431](https://github.com/epam/ai-dial-core/pull/2431), covering findings #2/#4/#5 only.
- Supersedes: 2026-12-02-anthropic-messages-interceptors D1
- Supersedes: 2026-12-02-anthropic-messages-interceptors D3
- The other-API skip policy and the key schema stay unchanged; no migration is needed.
