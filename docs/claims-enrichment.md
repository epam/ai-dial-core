# Claims enrichment

An identity provider can take extra claims, such as groups kept in a database, from an **enrichment service** that the
deployment runs. Core still checks the token as it does without enrichment: a JWT provider's token against its JWKS
keys, and an opaque-token provider's token (a provider with `userInfoEndpoint`, such as Google) by having its userinfo
endpoint accept it. After the token is accepted, Core asks the enrichment service for more claims and adds
them to the token's claims. Roles (`rolePath`), rules and org-unit role assignments then read the merged claims.

Without a `claimsEnrichment` block, an identity provider works as before.

## Configuration

In the static settings, inside one identity provider:

```json
"identityProviders": {
  "azure": {
    "jwksUrl": "https://login.microsoftonline.com/<tenant>/discovery/v2.0/keys",
    "issuerPattern": "^https://login\\.microsoftonline\\.com/.+$",
    "audience": "<core client id>",
    "rolePath": "groups",
    "claimsEnrichment": {
      "type": "http",
      "endpoint": "https://enrichment.internal/claims",
      "allowedClaims": ["groups"],
      "timeoutMs": 2000,
      "cacheTtlMs": 60000,
      "onFailure": "continue"
    }
  }
}
```

| Setting         | Default      | Meaning                                                                                                     |
|-----------------|--------------|-------------------------------------------------------------------------------------------------------------|
| `type`          | -            | Required. `http`, or `googleWorkspaceGroups` (see [Google Workspace groups](#google-workspace-groups)).      |
| `endpoint`      | -            | `http` only: required. The URL Core sends `GET` to. For `googleWorkspaceGroups`, see below.                 |
| `allowedClaims` | `["groups"]` | `http` only. The top-level fields of the answer Core takes. Every other field is dropped.                    |
| `timeoutMs`     | `2000`       | The longest Core waits for the whole answer. After that, the call has failed.                               |
| `cacheTtlMs`    | `60000`      | How long Core keeps a user's answer.                                                                        |
| `onFailure`     | `continue`   | What a failed call does: `continue` with the token's claims only, or `reject` the request with `401`.        |

Core does not start when the block has another `type`, an `http` block has no `endpoint`, the `endpoint` is not an
`http(s)` URL with a valid host and port, `allowedClaims` is not an array of claim names, `timeoutMs` or `cacheTtlMs` is not a
positive number, `onFailure` is other than `continue` or `reject`, a `googleWorkspaceGroups` block has a blank `claim`
or one of the names never taken from enrichment, or the provider's `rolePath` names a function (`fn:...`): a provider
has one enricher, and `fn:getGoogleWorkspaceGroups` already stands for one. A provider with `userInfoEndpoint` also does
not start when its `rolePath` has a function other than `fn:getGoogleWorkspaceGroups` as the whole `rolePath`, such as a
misspelt one.

## The request

```
GET {endpoint}
Authorization: Bearer <the caller's token>
```

Only `GET`, with no body and no query. The token is the one the caller sent to Core: a JWT, or the token of an
opaque-token provider. Core has already accepted it. The service may check it again, and answers `401` when it does not
accept it. The scheme is always `Bearer`, whatever scheme the caller's `Authorization` header used.

## The answer

| Status            | What Core does                                                                                   |
|-------------------|--------------------------------------------------------------------------------------------------|
| `200`, JSON object | Takes the allowed claims and merges them (see below).                                           |
| `204`, or `200 {}` | Adds nothing.                                                                                   |
| `401`             | Rejects the caller's request with `401`, whatever `onFailure` is. The body is not read.          |
| anything else     | A failure: see `onFailure`.                                                                      |

The body is a flat JSON object; Core does not look at `Content-Type`. Each value is a string or an array of strings:

```json
{
  "groups": ["OU_FINANCE", "OU_FINANCE_APPROVERS"]
}
```

These are also failures: a body that is not a JSON object, a body larger than 64 KiB, a connection error, and no
complete answer within `timeoutMs`. On a failure with `onFailure: continue`, Core logs a warning and the request goes
on with the token's claims only, so the user has only the roles the token gives.

With several opaque-token providers (each with `userInfoEndpoint`), Core asks all of them, as it does without
enrichment. A provider whose userinfo endpoint accepts the token and whose enrichment rejects the caller (`401`, or a
failure with `onFailure: reject`) rejects the request even when another provider accepts the same token. To be sure of
that, Core waits for every provider's answer instead of the first success when any of them has `claimsEnrichment`.

## Merge

- Only fields named in `allowedClaims` are taken.
- These fields are never taken, even when `allowedClaims` lists them: `sub`, `iss`, `aud`, `exp`, `iat`, `nbf`, `azp`,
  `scp`, `scope`, and the first segment of the provider's `userIdPath`, `userEmailPath`, `userDisplayName`,
  `costObjectPath` and `loggingKey`. The service adds access. It cannot decide who the user is, which application is
  calling, or who pays.
- A value that is neither a string nor an array of strings is dropped.
- A claim the token does not have is added as the service answers it.
- A claim the token has:
  - the token has an array, or the service answers an array: the result is the union, the token's values first,
    without duplicates. When the claim is the provider's `rolePath` and `rolesDelimiter` is set, a token string is
    split by the delimiter first, so `"admin,G1"` gives the roles `admin` and `G1`;
  - both are strings: the token's string is kept;
  - the token's value is of another type: it is kept.

Example: the token has `"groups": ["G1", "OU_A"]` and the service answers `{"groups": ["OU_A", "OU_B"]}`. The caller's
`groups` are `["G1", "OU_A", "OU_B"]`, and with `rolePath: "groups"` those are also the roles.

`GET /v1/user/info` shows the merged claims in `userClaims`.

## Caching

- A successful answer is kept per user id (the provider's `userIdPath`) for `cacheTtlMs`. A new token of the same user
  within that time does not call the service again.
- Concurrent requests of one user share one call.
- A failed call is not kept: the next request calls again.
- Each Core instance keeps its own answers. With N instances, the service gets up to N calls per user per `cacheTtlMs`.
- A caller without a user id is enriched on every request.
- For an opaque-token provider, Core also keeps the claims per token for one to two minutes, as it keeps the
  userinfo endpoint's answers today. This holds after a failed call with `onFailure: continue` too: that token keeps
  the token's claims only for those minutes, even when the service is back. A new token calls again.

A change in the service's data reaches Core within `cacheTtlMs` (plus those one to two minutes for opaque tokens).

## Google Workspace groups

For Google, whose tokens are opaque, Core gets the base claims from Google's userinfo endpoint and the user's groups
from Google Cloud Identity:

```json
"google": {
  "userInfoEndpoint": "https://openidconnect.googleapis.com/v1/userinfo",
  "rolePath": "groups",
  "claimsEnrichment": {
    "type": "googleWorkspaceGroups",
    "onFailure": "reject"
  }
}
```

Core sends `GET {endpoint}/v1/groups/-/memberships:searchDirectGroups?query=member_key_id=='<email>'` with the
caller's token, `<email>` being the `email` claim of the userinfo answer. The `groupKey.id` of each membership goes to
the claim named by `claim` and is merged as above, so `rolePath`, rules and org-unit role assignments can use it. A
caller without `email` is a failed call, with no request sent.

| Setting      | Default                                       | Meaning                                                  |
|--------------|-----------------------------------------------|----------------------------------------------------------|
| `endpoint`   | `https://content-cloudidentity.googleapis.com` | The Cloud Identity base URL, for example through a proxy. |
| `claim`      | `groups`                                      | The claim the group ids go to. A reserved name is refused. |
| `timeoutMs`, `cacheTtlMs`, `onFailure` | as for `http`        |                                                          |

`allowedClaims` does not apply. Only the first page of groups is read; when Cloud Identity has more, Core logs a
warning. An answer may be up to 1 MiB, not 64 KiB: a full
page of 200 groups with their descriptions is larger than 64 KiB.

For a provider with `userInfoEndpoint`, `rolePath: "fn:getGoogleWorkspaceGroups"` stands for `rolePath: "groups"`
with `{"type": "googleWorkspaceGroups", "claim": "groups", "onFailure": "reject", "timeoutMs": 10000}`: the roles are
the group ids, the groups are also in the caller's claims (`userClaims` of `GET /v1/user/info`), and a failed groups
call fails the request with `401`. A JWT provider reads this `rolePath` as a claim path and makes no Cloud Identity
call.
