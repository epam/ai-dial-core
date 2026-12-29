# Proposal

## Why

PR #2431's review found that behind a router, an Anthropic chain restarts on the candidate's call back when a global
interceptor ran in front of the router and the candidate has interceptors of its own, so each one runs twice.

## What Changes

- Mark each interceptor key with the interface Core calls the interceptor on, in the key's existing, so far unset,
  `initialDeploymentApi` field.
- On `POST /anthropic/v1/messages`, continue a key's chain when that field is `anthropicMessages` and the body `model`
  names the chain's deployment, instead of comparing the key's list with the deployment's list.
- Update `app-to-model-accounting` and `docs/dynamic-settings/interceptors.md`.
- Out of scope: chat completions and the Responses API, which continue a key's chain by position already; the client
  headers Core copies to every interceptor hop (`X-DIAL-APPLICATION-*`, `Authorization`), a separate change.

## Impact

- Follow-up to the [PR #2431 review](https://github.com/epam/ai-dial-core/pull/2431#discussion_r4782261979), covering
  its chain-continuation finding. The skip of interceptors without an Anthropic URL stays (D4 of
  2026-12-02-fix-anthropic-interceptor-routing); the other two findings need no change.
- Supersedes: 2026-12-02-fix-anthropic-interceptor-routing D1
