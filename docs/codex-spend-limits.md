# Codex spend limits on `/openai/v1/responses`

DIAL enforces day, week and month cost limits per user (`costLimit` on a role). When Codex CLI talks to DIAL
through the Responses API, DIAL reports those limits in the `x-codex-*` headers and the `usage_limit_reached` error
that Codex reads. Codex then shows its built-in limit notices:

- a warning after an answer, such as "Heads up, you have less than 25% of your daily limit left";
- an indicator above the input, such as "⚠ monthly limit: 10% left";
- once a cap is reached, "You've hit your usage limit. Try again at <time>.", and it does not retry.

Both `POST /openai/v1/responses` and `POST /openai/responses` do this. Other OpenAI routes are unchanged: Codex no
longer calls Chat Completions. The same caps are reported to Claude Code on `/anthropic/*`; see
[Claude Code spend limits](anthropic-spend-limits.md).

## Codex setup

Point a Codex model provider at DIAL's OpenAI base URL, with the Responses wire API and a DIAL API key:

```toml
model_provider = "dial"

[model_providers.dial]
name = "DIAL"
base_url = "https://<dial-core-host>/openai/v1"
env_key = "DIAL_API_KEY"
wire_api = "responses"
```

Codex sends the key as `Authorization: Bearer <key>`, which DIAL accepts. No other setting is needed: Codex reads the
headers from any provider.

Codex's `/status` screen and its status-line limit items stay empty ("Limits: data not available yet"). Since Codex
0.154.0 they read only ChatGPT's own usage endpoint, which Codex calls only for a ChatGPT sign-in
([openai/codex#45052](https://github.com/openai/codex/issues/45052)). The warning and the indicator do work. The
Codex desktop app receives the headers but shows nothing.

## Which caps are reported

A user can have several cost caps (day, week, month). Codex shows two windows, primary and secondary:

- **Primary** is the cap closest to blocking the user. While all caps are allowed, it is the fullest one (highest
  used/total). Once any cap is exceeded, it is the exceeded cap that resets last. Claude Code on `/anthropic`
  reports the same cap.
- **Secondary** is the fullest of the remaining caps. Ties go to the longer period. It is absent when the user has
  only one cap.

Unlimited windows (total is 0 or at least 2^53) are skipped. A user with no cap gets no headers. The per-minute cost
limit is never reported.

A call to an [unpriced model](dynamic-settings/models.md#modelsmodel_namepricing) (no `pricing`, or every rate `0`)
gets no caps, in every `spendingLimits.mode` and in translated mode too: no `x-codex-*` headers, and no 429 for a
reached cap. Its token and request limits still apply.

## Budgets (`enforce` mode)

When `spendingLimits.mode` is `enforce`, a user signed in with a JWT is limited by budgets on calls to models,
instead of by the role `costLimit` (see the `spendingLimits` row in the README). The `x-codex-*` headers and the
429s then describe a budget.

- **Which budget.** DIAL looks at the budgets of the user's cost object: the project in the token's project claim
  (`identityProviders.<idp>.costObjectPath`), or `spendingLimits.defaultCostObject` when the token has none. Set
  `costObjectPath` to the claim that holds the project, for example `project` for the identity provider the `dial`
  launcher uses. The `aud` or `azp` of the sample settings would make the OAuth client id the cost object.
- **The payer is reported.** An answer reports the budget that pays the call: the one indicated with
  `X-DIAL-BUDGET`, the user's default budget, or the one the priority walk picked (see
  [Which budget pays a call](dynamic-settings/policies.md#which-budget-pays-a-call)), never a blend.
  `GET /v1/user/usage` still lists every budget in `budgets[]`, with the user's cost object in `costObject` and the
  models each budget covers in `object`.
- **Windows.** The budget's `day` and `month` amounts are its caps; a budget has no week window. Primary and
  secondary follow the rules above, and an amount of 2^53 or more is not reported.
- **Used up.** When the budget that would pay (the indicated one, the default, or every budget the walk considers) has
  no room in every window it sets, the request is rejected before
  it goes upstream with the `usage_limit_reached` 429 below, with `display_message` `You've exceeded your daily cost
  limit` or `You've exceeded your monthly cost limit`. It names the used-up window and the reset of the budget that
  can pay again first, the first by priority on a tie. This holds with one budget or several, and wins over a token
  or request limit.
  A used-up cap is answered the same way: a standalone cap is checked before any budget, and an attached cap
  makes its budget used up, so it names the window and reset of the cap. A cap is not reported in the headers of a
  successful answer.
- **No budget for the model.** 400 with the message as `text/plain`:
  `No DIAL spend limit is assigned for <model> in project <cost object>. Ask your DIAL admin to assign one.` It
  comes with `x-should-retry: false`, and no `retry-after` or `x-codex-*` header, also when the request asked for a
  stream, and also through an alias or a router. Codex CLI prints the message of a 400 after one request, and hides
  the message of a 429. Only an admin adding a budget can make the call pass.
  - A background request (`"background": true`) through an alias gets the 429 below: its target pass runs over HTTP
    to Core's own address, where the alias pass cannot mark it.
  - A call made with a per-request key (an application's, an interceptor's, a translator's) gets a 429 with the DIAL
    error body, `code` `no_budget` and the same message instead. Inside Core the refusal stays a 429 until the pass that answers the
    client, so an alias candidate and a router still fall back on it.
  - When an interceptor runs in front of the model, global interceptors included, the refusal is made on the
    interceptor's call, so Codex gets what the interceptor answers: the 429 if it passes the answer on.
- **Counter unreadable.** A token or request limit that rejects decides the answer. Otherwise the request gets the
  "could not read your spend limit" 429 below when a budget below 2^53 covers the model, and the usual 500 when
  none does.
- **Translated deployments** only read the budget. With one budget they get its headers, even when it covers other
  models only, and the `usage_limit_reached` 429 once it is used up. In every other case the request is forwarded
  without `x-codex-*` headers, and the translator's call back to DIAL is checked and charged.
- **Applications** are not checked against the role `costLimit` or the budget, and a call to one carries no
  `x-codex-*` header. An application's own call to a model is checked against the budget of the user who called the
  application. API key callers keep the role `costLimit` on every call.
- **Charging.** In `shadow` and `enforce`, a call to a model is charged to the budget that pays for it, as on every
  other model route.
- **`shadow` mode** keeps reporting and enforcing the role `costLimit`. Budgets are checked and charged but never
  reject, and an unreadable budget counter fails the call with 500.

## Headers on a 200 answer

The upstream's own `x-codex-*` response headers are always removed, whatever the status. For a capped user, a 200
answer carries the following, describing the state before this request's cost is added. A streaming answer carries
them in the response headers, before the body.

| Header | Value |
|---|---|
| `x-codex-primary-used-percent` | used/total of the primary cap as a whole percent, rounded down (e.g. `82`) |
| `x-codex-primary-window-minutes` | `1440`, `10080` or `43200`: day, week or month |
| `x-codex-primary-reset-at` | when the primary cap resets, Unix seconds |
| `x-codex-secondary-used-percent`, `-window-minutes`, `-reset-at` | the same for the secondary cap |

Errors returned by the upstream carry no `x-codex-*` headers.

## 429 responses

### Spend cap reached

The request is rejected before it goes upstream. The body keeps DIAL's `code`, `message` and `display_message` (the
user-facing text DIAL clients show, as before this change) and adds the fields Codex reads:

```
HTTP/1.1 429
retry-after: <seconds until reset>
x-codex-primary-used-percent: 100
x-codex-primary-window-minutes: 1440|10080|43200
x-codex-primary-reset-at: <unix seconds>

{"error":{"type":"usage_limit_reached","code":"429","message":"DIAL daily spend limit reached (resets 2026-10-24 00:00 UTC)","display_message":"You've exceeded your daily cost limit","resets_at":<unix seconds>,"limit_window_minutes":1440}}
```

A reached spend cap takes precedence over every other limit. A caller over both a token limit and a spend cap gets
this answer.

### Spend counter unreadable

If the spend record can't be read for a caller with a cost limit, and no token or request limit rejects the request,
the request fails closed. The answer is a 429 with no `retry-after` and no `x-codex-*` header, and the body
`{"error":{"code":"429","message":"DIAL could not read your spend limit; request rejected"}}`. Codex retries it a few
times and then reports a retry-limit error. A cost limit here means any cost window below 2^53, including the
per-minute one and a cap of 0.

This happens only when the cost record itself is unreadable. Any other failure of the limit check, including a full
Redis outage (the token and request records fail too), and an unreadable record of a caller without a cost limit,
give the usual 500.

### Other limits

Per-deployment token and request limits, the per-minute cost limit and a cost cap of `0` answer as on every other
route: 429 with `retry-after` and the DIAL error body (`{"error":{"code":"429","message":...}}`), with no `type` and no
`x-codex-*` header. Codex retries them.

## Translated deployments

A deployment whose `openaiResponses` interface uses `"mode": "translator"` gets the same headers. Its limits are
checked and charged by the call the translator makes back to Core, so the outer request only reads the spend caps.
It rejects with the spend-cap 429 once a cap is already reached. If the spend record can't be read, it sends no
headers instead of failing closed.

## Aliases

A call through an [alias](dynamic-settings/aliases.md) reports the caps of the deployment that serves it, as a direct
call of that deployment does. This is also true for an alias that a router in
[decision mode](dynamic-settings/routers.md#decision-mode) chooses. The alias makes no limit check of its own: it reads
no spend caps and checks no token, request or cost limit. The target checks them, and the alias passes the target's
answer on with its `x-codex-*` headers as they are, whatever the status, so the `usage_limit_reached` 429 reaches
Codex unchanged. A JWT user in `enforce` mode who calls a model through an alias sees the budget. In decision mode, a
429 of the chosen alias's target makes Core try the router's next candidate, or ask the router again, while it has
decisions left; Codex gets the last answer.

## Interceptors and applications

When Codex calls a model that has an interceptor in front, Core does not limit-check Codex's own request. It hands
that request to the interceptor and adds no `x-codex-*` header to the answer. The interceptor's call to the model
through `/openai/v1/responses` is checked against the Codex user's caps, and Core answers that call with the headers
and the 429 above. The same applies to an application calling a model. Codex sees them only if the interceptor or
application passes the inner answer's headers and error body back. The interceptor or application therefore sees the
user's spend percentage and reset time.
