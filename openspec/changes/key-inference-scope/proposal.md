# Proposal

## Why

Today an API key can do everything its roles allow. That includes reading and writing files, resources, shares and
publications, not just calling models. A leaked key for a script or a CI job therefore exposes data, not only
money. M2.5 adds scopes to a key, and the first one is `inference`: a key with it can call deployments and read its own
spend views, and nothing else. New keys get this scope by default, so a key is restricted unless an admin
deliberately chooses otherwise.

## What Changes

- A key record gets an optional `scopes` field, a list of strings. The only allowed value is `inference`. An
  unknown value or an empty list gets `400` with `error.code` `invalid_scopes`, both on the key `PUT` and on a `Key`
  manifest in `/v1/admin/apply` and `/v1/admin/validate`. In a manifest the entry fails.
- No `scopes` field means the key is unrestricted, as every key is today. Stored keys and file keys keep working
  unchanged.
- A key create (`PUT` with no stored blob, or a manifest for a new key) that leaves out `scopes` stores
  `["inference"]`. An update that leaves out `scopes` keeps the stored value, the way an omitted secret is kept. An
  explicit `"scopes": null` stores no scopes, which makes the key unrestricted. The file migration copies a file
  key as it is, so its `scopes` stays absent unless the file sets it.
- Only DIAL admins can write keys today, so only an admin can create an unrestricted key. A non-admin gets the
  existing `403` on any key write.
- **The gate.** A root call is a request a client sends with a key that is not a per-request key. When the key has
  `scopes` and the route is outside the `inference` set, Core answers `403` with `error.code`
  `credential_inference_only`. This happens after authentication and before any handler, budget check or limit
  runs, in every `spendingLimits.mode`. Calls made with a per-request key are never gated: an application or toolset
  that a scoped key invoked still reads files through its per-request key, as it does today.
- **The `inference` set** is a fixed list of routes:
  - deployment calls: chat completions, completions, embeddings, Responses (create, get, delete, cancel), Anthropic
    Messages and count_tokens, and the decision APIs;
  - deployment features: tokenize, truncate_prompt, rate and configuration;
  - application routes, application MCP, and requests that no built-in route matches (they go to the config routes);
  - the deployment, model, application, router and Anthropic model listings;
  - the caller's own views: `GET /v1/user/budgets`, `/v1/user/budgets/default`, `/v1/user/limits`,
    `/v1/user/usage`, `/v1/deployments/{id}/limits`, `/v1/deployments/{id}/usage` and `/anthropic/api/oauth/usage`.

  Every other route is outside the set: files, resources, shares, invitations, publications, toolsets, consents,
  user info, the config and admin APIs, and all `/v1/ops/...` operations.
- A key read returns `scopes` when the key has them. The per-request key a scoped key mints in Redis does not carry
  `scopes`, so per-request records keep the format older Core versions read.
- A stored key whose `scopes` does not hold `inference` (an empty list, or only values this Core does not know, as
  after a rollback from a later Core) passes the gate on no route. An unknown scope therefore never gives broader
  access. A file config with an empty or unknown `scopes` value is rejected, the same way a file key with a malformed
  id is.
- `docs/error_codes.md` gets `invalid_scopes` (400) and `credential_inference_only` (403) with the route list.
- **BREAKING (rollback):** an older Core cannot read a key blob that has the unknown `scopes` field, so on rollback
  that key becomes an invalid entity and stops authenticating. Every key created after the upgrade has `scopes` by
  default. The same is true of a file config that sets `scopes`.
- **BREAKING (rolling upgrade):** while old and new pods run side by side, a key created on a new pod authenticates
  only on new pods.

Out of scope: PATs, which must name `scopes` at minting (#2551). The key API in Virtual User buckets, and with it the
refusal of an unrestricted key from a non-admin VU owner (#2548). Scope values other than `inference` (the v2
vocabulary). Changing the scopes of existing keys: they stay unrestricted (#2553 does not change them either). Any
change to role checks: which deployments a key may call is still decided by its roles.

## Capabilities

### New Capabilities

- `credential-scopes`: the `scopes` field on a key, its allowed values and write rules, the gate on root calls, and
  the routes the `inference` scope admits.

### Modified Capabilities

None. The key write path in `config-store` gains new refusals, and those are specified in `credential-scopes` with
the field they validate.

## Impact

- Issue epam/ai-dial-core#2547, part of epic #2543 (Spending Limits M2.5, §7 "The `inference` scope", §4 step 1,
  technical requirement 10). Covered: every "What to build" point and every acceptance criterion. Decided here
  where the issue leaves it open: the scopes on an update that leaves the field out, and `"scopes": null` as the
  admin's way to create an unrestricted key (design D2). Routes the issue does not name but that this change admits:
  the other Anthropic, Responses and decision routes, deployment features, application routes and MCP, and the
  per-deployment and Anthropic usage views (design D4). Left out: the PAT minting rule (#2551) and non-admin writers
  (#2548).
- Related changes: #2545 (mandatory credential expiry) and #2546 (hash-only key secrets) also edit `Key` and the
  key `PUT`. None depends on another, and whichever merges later rebases. #2551 (PATs) depends on this change: it
  reuses `scopes` and the gate. #2548 (a credential is authorized as its Virtual User) must keep the rule that only an
  admin can create an unrestricted key once VU owners can write keys.
- Supersedes: none.
- Code: `config` (`Key`) and `server` (`Proxy`, `ControllerSelector`, `ApiKeyData`, `KeyValidator`,
  `ConfigResourceController`, `ConfigApplyService`, `ConfigValidationService`, `FileConfigStore`).
  Docs: `docs/error_codes.md`, `docs/dynamic-settings/keys.md` and the OpenAPI document (the `Key` schema).
- Operations: the two **BREAKING** points above. Mitigations are in design.md (Risks, Migration Plan).
