# Proposal

## Why

Three facts Core already holds while it serves a call never reach the analytics row, so a consumer that prices or
attributes calls from the row cannot tell them:

- the cache-write tokens per cache TTL, which Core uses to price an Anthropic call (`cacheWrite` with a `ttl`
  condition) but logs only as one total;
- the API key that started the chain, which Core knows (`keys/platform/<name>`) but logs only through its project and
  cost object;
- whether the deployment that served a decided request was the router's first pick or a fallback after earlier
  candidates failed, which only the router's own row shows, in `decision.attempts`.

## What Changes

- The row of a `Model` pass gets `token_usage.prompt_tokens_details.cache_write_tokens_by_ttl`, an object of TTL to
  tokens (`{"1h": 300, "5m": 200}`), when the call's usage reports a split by TTL. The split is the one pricing uses:
  the same buckets, longest TTL first, each cut to what is left of `cache_write_tokens`.
- Every row of a chain started with an API key that has an id gets `api_key.id`, the key's id
  (`keys/platform/<name>`), after `cost_object`. A file key that declares no `id` has none to write. A background Responses job's row carries the id of the key that started the job.
- The row of a deployment that served a decided request gets `selection` with `router` (the router's name) and
  `attempt` (1 when the router's first candidate served, n when n-1 candidates were skipped or failed before it),
  where a router row would carry `decision`. A background job's row carries it too.
- The key that started a chain is passed down to the per-request keys whatever `spendingLimits.mode` is, not only
  while spending limits are on.

Out of scope:
- An id of a key that stays the same when the key is deleted and created again under the same name. It needs a new
  config field, a decision on keys from config files and possibly a new budget subject: a separate change.
- The cache-write split for chat completions served by an adapter that reports no split: only Anthropic Messages
  usage, native or in `custom_fields.upstream_usage`, has TTL buckets today.
- Which upstream of a deployment served a call and why (tier, weight, cache affinity, pinning): the row names the
  upstream already (`response.upstream_id`); the reason is not recorded.
- A router in `proxy` mode: Core does not see the router's choice, so its rows get no `selection`.
- `cache_write_tokens_by_ttl` in a client's `statistics.usage_per_model`: the split goes to the analytics row only.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `app-to-model-accounting`: adds "Cache writes per TTL in the analytics row".
- `analytics-log`: adds "API key in the analytics row".
- `router-deployment`: adds "Router pick in the serving row".

## Impact

- No issue. A consumer that prices calls by cache TTL, attributes them to API keys, or tells a router's fallback from
  its first pick needs these fields. This change covers what Core holds for the three; the key id that survives a
  delete and re-create is left out (above).
- Code: `server` module only (usage parsing, the analytics row and its writer, the per-request key, the background
  job record).
- Records: new optional fields in the analytics row, in the background job record and in the per-request key.
- Dependency: a consumer that maps row fields to columns shows the new fields only after it maps them. That work is
  outside this PR.
