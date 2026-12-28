# Claude Code spend limits on `/anthropic/*`

DIAL enforces day, week and month cost limits per user (`costLimit` on a role). When Claude Code
talks to DIAL through `/anthropic/*`, DIAL reports those limits in the shapes Claude Code reads, so it can
show its built-in notices at 75% and 95% and the dollar amounts in `/usage`.

Two things are reported:

1. Limit headers on `POST /anthropic/v1/messages`, on success and when a limit is reached.
2. `GET /anthropic/api/oauth/usage`.

Both are built from one function that picks the cap to report, so the two answers always agree. Codex CLI gets the
same cap on the Responses API; see [Codex spend limits](codex-spend-limits.md).

## Gateway-mode setup

Point Claude Code at DIAL and authenticate with a DIAL API key:

```bash
export CLAUDE_CODE_USE_GATEWAY=1
export ANTHROPIC_BASE_URL=https://<dial-core-host>/anthropic
export ANTHROPIC_AUTH_TOKEN=<dial-api-key>
```

`/anthropic/api/oauth/usage` uses the same authentication as `/anthropic/v1/messages`.

`CLAUDE_CODE_USE_GATEWAY=1` is required: without it Claude Code ignores the limit headers and never calls the
usage endpoint, so it shows no notices and no amounts.

When Claude Code is started through the `dial` launcher, the launcher sets the base URL and the credential, and
`CLAUDE_CODE_USE_GATEWAY` comes from its configuration. Add this key to the machine configuration the launcher
reads (`C:\ProgramData\dial\config.json` on Windows, `/Library/Application Support/dial/config.json` on macOS):

```json
"claude-code.env.CLAUDE_CODE_USE_GATEWAY": "1"
```

Deploy it together with, or after, a Core version that includes this feature.

## Which cap is reported

A user can have several cost caps (day, week, month). Exactly one is reported:

- while all are allowed: the fullest one (highest used/total);
- once any cap is exceeded (used >= total): among the exceeded caps, the one that resets last.

Unlimited windows (total is 0 or at least 2^53) are skipped. A user with no cap gets no headers, and the
usage endpoint returns `{"limits":[]}`. The per-minute cost limit is never reported as a cap.

A call to an [unpriced model](dynamic-settings/models.md#modelsmodel_namepricing) (no `pricing`, or every rate `0`)
gets no caps, in every `spendingLimits.mode` and in translated mode too: no `anthropic-ratelimit-unified-*` headers,
and no 429 for a reached cap. Its token and request limits still apply. The usage endpoint is not about one model and
reports the caps as before.

A model served in translated mode (`"mode": "translator"` on its `anthropicMessages` interface) gets the same
headers. Its limits are checked and charged by the call the translator makes back to Core, so the outer
request only reads the spend caps. It rejects with the spend-cap 429 below once a cap is already reached,
and if the spend record can't be read it sends no headers instead of failing closed. Token and request limits
for such a model are enforced only by the inner call. When the inner call rejects (a token, request or
per-minute cost limit, or a cap crossed after the outer read), the client gets whatever error the translator
returns, without `anthropic-ratelimit-unified-*` headers.

A call through an [alias](dynamic-settings/aliases.md) reports the caps of the deployment that serves it, as a direct
call of that deployment does. This is also true for an alias that a router in
[decision mode](dynamic-settings/routers.md#decision-mode) chooses. The alias makes no limit check of its own: it reads
no spend caps and checks no token, request or cost limit. The target checks them, and the alias passes the target's
answer on with its `anthropic-ratelimit-*` headers as they are, on every status, so the spend-cap 429 below reaches
the client unchanged. A JWT user in `enforce` mode who calls a model through an alias sees the budget. In decision
mode, a 429 of the chosen alias's target makes Core try the router's next candidate, or ask the router again, while it
has decisions left; the client gets the last answer.

## Budgets (`enforce` mode)

When `spendingLimits.mode` is `enforce`, a user signed in with a JWT is limited by budgets on calls to models,
instead of by the role `costLimit` (see the `spendingLimits` row in the README). The headers, the 429s and the
usage endpoint on `/anthropic/*` then describe a budget.

- **Which budget.** DIAL looks at the budgets of the user's cost object: the project in the token's project claim
  (`identityProviders.<idp>.costObjectPath`), or `spendingLimits.defaultCostObject` when the token has none. Set
  `costObjectPath` to the claim that holds the project, for example `project` for the identity provider the `dial`
  launcher uses. The `aud` or `azp` of the sample settings would make the OAuth client id the cost object.
- **The payer is reported.** An answer reports the budget that pays the call: the one indicated with
  `X-DIAL-BUDGET`, the user's default budget, or the one the priority walk picked (see
  [Which budget pays a call](dynamic-settings/policies.md#which-budget-pays-a-call)), never a blend. The usage
  endpoint resolves no payer, so it reports a budget only when the user has exactly one unexpired budget in that cost
  object, whatever models it covers, and returns `{"limits":[]}` otherwise. `GET /v1/user/usage` still lists every
  budget in `budgets[]`, with the user's cost object in `costObject` and the models each budget covers in `object`.
- **Windows.** The budget's `day` and `month` amounts are its caps; a budget has no week window. The cap to report
  and the header values follow the rules above, and an amount of 2^53 or more is not reported.
- **Used up.** When the budget that would pay (the indicated one, the default, or every budget the walk considers) has
  no room in every window it sets, the request is rejected before
  it goes upstream with the `billing_error` 429 below. It names the used-up window and the reset of the budget that
  can pay again first, the first by priority on a tie. This holds with one budget or several, and wins over a token
  or request limit.
  A used-up cap is answered the same way: a standalone cap is checked before any budget, and an attached cap
  makes its budget used up, so it names the window and reset of the cap. A cap is not reported in the headers of a
  successful answer.
- **No budget for the model.** The client's own request gets 402 with `error.type` `billing_error`, whose `message`
  names the model and the cost object
  (`No DIAL spend limit is assigned for <model> in project <cost object>. Ask your DIAL admin to assign one.`),
  with `x-should-retry: false`, no `retry-after` and no `anthropic-ratelimit-unified-*` header, also streaming and
  through an alias. Only an admin adding a budget can make the call pass, so Claude Code shows
  `API Error: 402 <message>` at once instead of retrying it; a 429 would read as `Server is temporarily limiting
  requests (not your usage limit)` in Claude Code running against a gateway. A call made with a per-request key, an
  application's, gets the 429 with the DIAL error body, `code` `no_budget` and the same message.
- **Counter unreadable.** A token or request limit that rejects decides the answer. Otherwise the request gets the
  `fetch_error` 429 below when a budget below 2^53 covers the model, and the 500 with `x-should-retry: true` when
  none does. The usage endpoint answers its 500.
- **Translated models** only read the budget. With one budget they get its headers, even when it covers other models
  only, and the `billing_error` 429 once it is used up. In every other case the request is forwarded without spend
  headers, and the translator's call back to DIAL is checked and charged.
- **Applications** are not checked against the role `costLimit` or the budget; their own calls to models are checked
  against the budget of the user who called them. A Messages call to an application reports no spend caps, while the
  usage endpoint reports the budget. API key callers keep the role `costLimit` on every call.
- **Charging.** In `shadow` and `enforce`, a call to a model is charged to the budget that pays for it, as on every
  other model route.
- **`shadow` mode** keeps reporting and enforcing the role `costLimit`. Budgets are checked and charged but never
  reject, and an unreadable budget counter fails the call with 500.

## Headers on `POST /anthropic/v1/messages`

The upstream's own `anthropic-ratelimit-*` response headers are always removed. For a capped user a 200 response
carries the following, describing the state before this request's cost is added. Streaming responses carry them
in the response headers, before the body.

| Header | Value |
|---|---|
| `anthropic-ratelimit-unified-status` | `allowed`, or `allowed_warning` once past 75% |
| `anthropic-ratelimit-unified-representative-claim` | always `overage` |
| `anthropic-ratelimit-unified-overage-status` | same as `-status` |
| `anthropic-ratelimit-unified-overage-utilization` | used/total, floored to two decimals, at most `0.99` while allowed (e.g. `0.82`) |
| `anthropic-ratelimit-unified-overage-surpassed-threshold` | `0.75` or `0.95` once reached; absent below 75% |
| `anthropic-ratelimit-unified-reset`, `anthropic-ratelimit-unified-overage-reset` | when the reported cap resets, Unix seconds |

Errors returned by the upstream carry no spend headers. `count_tokens` is unchanged.

## 429 responses

### Spend cap reached

Rejected before the request goes upstream:

```
HTTP/1.1 429
retry-after: <seconds until reset>
x-should-retry: false
anthropic-ratelimit-unified-status: rejected
anthropic-ratelimit-unified-reset: <unix seconds>
anthropic-ratelimit-unified-overage-reset: <unix seconds>
anthropic-ratelimit-unified-overage-utilization: 1
anthropic-ratelimit-unified-overage-surpassed-threshold: 1
anthropic-ratelimit-unified-overage-period: daily|weekly|monthly
anthropic-ratelimit-unified-overage-disabled-reason: org_spend_cap_reached

{"type":"error","error":{"type":"billing_error","message":"DIAL spend limit reached (daily; resets 2026-10-24 00:00 UTC)"}}
```

### Spend counter unreadable

If the spend record can't be read for a caller with a cost limit, and no token or request limit rejects the request
(one that does decides the answer as usual), the request fails closed: 429 with `x-should-retry: false` and
`anthropic-ratelimit-unified-overage-disabled-reason: fetch_error`, and no other `anthropic-ratelimit-*` header.
The body is a `billing_error` with the message `DIAL could not read your spend limit; request rejected`.
A cost limit here means any cost window below 2^53, including the per-minute one and a cap of 0, which is enforced but
never reported. A window at or above 2^53 is unlimited for both reporting and this check.

Any other failure of the limit check (reading the token or request record, for example), and an unreadable spend record of
a caller without a cost limit, gives 500 with `x-should-retry: true` and the body
`{"type":"error","error":{"type":"api_error","message":"DIAL could not check your limits; please retry"}}`. Clients retry it.

### Other limits

Per-deployment token and request limits and the per-minute cost limit also reject on this route. None of them
carry `anthropic-ratelimit-unified-*` headers. The body is
`{"type":"error","error":{"type":"rate_limit_error","message":...}}`.

| What fired | Headers | Message |
|---|---|---|
| minute cost, minute tokens, hourly requests (sliding windows) | `retry-after`, `x-should-retry: true` | `DIAL per-minute spend limit reached; retry in N s` / `DIAL per-minute token limit for <model> reached; retry in N s` / `DIAL hourly request limit for <model> reached; retry in N s` |
| day/week/month tokens, daily requests (calendar windows) | `retry-after`, `x-should-retry: false` | `DIAL daily token limit for <model> reached (resets 2026-10-24 00:00 UTC)` |

When several windows fire, the longest `retry-after` decides; a sliding window never says less than 1 second. A reached
spend cap takes precedence over every other limit: the spend record is read first, and a caller over both a token limit
and a spend cap gets the `billing_error`. Such a request is rejected before the token and request records are touched,
so on this route it does not count toward the request limits. Otherwise the limits are checked in the order token,
request, then the per-minute or zero cost limit, and the first one that rejects decides the answer. Every other route
keeps its Azure-format errors and its order (token, request, cost).

A cost cap configured as `0` is treated as unlimited for reporting (no headers, not in `limits`) while DIAL still enforces it,
so such a user gets a `rate_limit_error` 429 naming the spend window rather than `billing_error`.

## `GET /anthropic/api/oauth/usage`

Returns the caller's own caps with `cache-control: no-store`.

```json
{"extra_usage": {"is_enabled": true, "monthly_limit": 1000, "used_credits": 820, "utilization": 82, "currency": "USD"},
 "limits": [{"kind": "spend", "group": "daily", "percent": 82, "resets_at": "2026-10-24T00:00:00.000Z", "severity": "warning", "is_active": true}]}
```

- `extra_usage` describes the reported cap. `monthly_limit` and `used_credits` are cents, whatever the period.
  `utilization` is a whole percent, above 100 once over.
- `limits` has one row per capped window. `group` is `daily`, `weekly` or `monthly`; `severity` is `normal`,
  `warning` (75% and above) or `critical` (95% and above); `is_active` is true only on the reported cap.
- No cap: `{"limits":[]}`. A failure returns 500 with `x-should-retry: true` and the body
  `{"type":"error","error":{"type":"api_error","message":"Failed to get spend limits"}}`.

## Consistency rule

`resets_at` of the `is_active` row is the same instant, to the second, as `anthropic-ratelimit-unified-overage-reset`,
and `extra_usage.utilization` divided by 100 equals the header utilization. Percentages and fractions are floored,
so a displayed value never claims a threshold the ratio has not reached; cents round half up.
